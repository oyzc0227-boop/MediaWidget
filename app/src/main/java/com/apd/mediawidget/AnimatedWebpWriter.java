package com.apd.mediawidget;

import android.graphics.Bitmap;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * 纯 Java 的动画 WebP 封装器（不依赖 NDK / libwebp）。
 *
 * Android 只提供静态 WebP 编码（Bitmap.compress），没有动画编码器。
 * 但 WebP 动画本质上就是一个 RIFF 容器：
 *
 *   RIFF
 *    ├─ VP8X   (标记 ANIMATION 标志 + 画布尺寸)
 *    ├─ ANIM   (背景色 + 循环次数)
 *    └─ ANMF×N (每帧: 偏移/尺寸/时长 + 一帧静态 WebP 数据)
 *
 * 所以先用系统原生编码器把每帧压成静态 WebP，再把里面的 VP8/VP8L 数据块
 * 按上面的结构重新拼装即可。
 *
 * 实现上**直接流式写盘**：RIFF 头部的总长度先写 0 占位，全部帧写完后回填。
 * 这样长片段（20 秒 = 600 帧，几十 MB）不会把整份数据堆在内存里，
 * 否则 ByteArrayOutputStream 扩容时的峰值会直接 OOM。
 *
 * 该格式已用 webpmux / anim_dump 在容器内交叉验证过。
 */
public final class AnimatedWebpWriter {

    private static final int FLAG_ANIMATION = 0x02;
    /** ANMF 帧标志：bit1=不做混合（整画布不透明帧的最优选择） */
    private static final int ANMF_NO_BLEND = 0x02;

    private final int width;
    private final int height;
    private final int loopCount;

    private final RandomAccessFile out;
    /** RIFF 头部 size 字段的值："WEBP" + 所有 chunk 的总字节数 */
    private long riffSize = 4;
    private final ByteArrayOutputStream scratch = new ByteArrayOutputStream(1 << 18);
    private final ByteArrayOutputStream chunkBuf = new ByteArrayOutputStream(1 << 18);

    private int frameCount = 0;
    private boolean closed = false;

    /**
     * @param file 输出文件，构造时即被截断并写入占位头
     */
    public AnimatedWebpWriter(File file, int width, int height, int loopCount)
            throws IOException {
        if (width <= 0 || height <= 0 || width > 0xFFFFFF || height > 0xFFFFFF) {
            throw new IllegalArgumentException("bad canvas size");
        }
        this.width = width;
        this.height = height;
        this.loopCount = loopCount;
        this.out = new RandomAccessFile(file, "rw");
        this.out.setLength(0);

        // RIFF + size 占位 + WEBP
        out.write('R');
        out.write('I');
        out.write('F');
        out.write('F');
        writeU32(0);
        out.write('W');
        out.write('E');
        out.write('B');
        out.write('P');
        riffSize = 4;

        writeChunk("VP8X", buildVp8x());
        writeChunk("ANIM", buildAnim());
    }

    /**
     * 追加一帧。bmp 必须是 canvas 尺寸且不透明（alpha 会被合成层忽略）。
     *
     * @param durationMs 该帧显示时长，按项目实测校准值传入（30fps 用 17）
     */
    public void addFrame(Bitmap bmp, int durationMs, int quality) throws IOException {
        if (bmp.getWidth() != width || bmp.getHeight() != height) {
            throw new IllegalArgumentException(
                    "frame size " + bmp.getWidth() + "x" + bmp.getHeight()
                            + " != canvas " + width + "x" + height);
        }

        scratch.reset();
        if (!bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, scratch)) {
            throw new IOException("Bitmap.compress(WEBP_LOSSY) failed");
        }
        byte[] frameWebp = scratch.toByteArray();

        // 从静态 WebP 里抠出图像数据块
        String tag = null;
        byte[] payload = null;
        int i = 12; // 跳过 RIFF + size + WEBP
        while (i + 8 <= frameWebp.length) {
            String t = new String(frameWebp, i, 4, "ISO-8859-1");
            int sz = readU32(frameWebp, i + 4);
            int dataStart = i + 8;
            if (dataStart + sz > frameWebp.length) {
                break;
            }
            if ("VP8 ".equals(t) || "VP8L".equals(t)) {
                tag = t;
                payload = new byte[sz];
                System.arraycopy(frameWebp, dataStart, payload, 0, sz);
                break;
            }
            i = dataStart + sz + (sz & 1);
        }
        if (tag == null) {
            // 带 alpha 的帧会走 VP8X + ALPH + VP8，这里直接拒绝，
            // 由调用方保证画布不透明，避免产出不合规文件
            throw new IOException("no VP8/VP8L chunk in encoded frame"
                    + " (bitmap may contain alpha)");
        }

        byte[] header = new byte[16];
        putU24(header, 0, 0);              // frame x (单位 2px)
        putU24(header, 3, 0);              // frame y
        putU24(header, 6, width - 1);
        putU24(header, 9, height - 1);
        putU24(header, 12, durationMs);
        header[15] = (byte) ANMF_NO_BLEND;

        chunkBuf.reset();
        chunkBuf.write(header);
        writeChunk(chunkBuf, tag, payload);

        writeChunk("ANMF", chunkBuf.toByteArray());
        frameCount++;
    }

    /** 收尾：回填 RIFF 总长度并关闭文件。 */
    public void finish() throws IOException {
        if (frameCount == 0) {
            throw new IOException("no frames added");
        }
        out.seek(4);
        writeU32(riffSize);
        out.close();
        closed = true;
    }

    /** 出错时安全关闭，避免文件句柄泄漏（文件由调用方删除）。 */
    public void abortQuietly() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            out.close();
        } catch (Throwable ignored) {
        }
    }

    // ---- 结构构造 ----

    private byte[] buildVp8x() {
        byte[] p = new byte[10];
        p[0] = (byte) FLAG_ANIMATION;
        // p[1..3] 保留位
        putU24(p, 4, width - 1);
        putU24(p, 7, height - 1);
        return p;
    }

    private byte[] buildAnim() {
        byte[] p = new byte[6];
        // 背景色 BGRA，全白不透明
        p[0] = (byte) 0xFF;
        p[1] = (byte) 0xFF;
        p[2] = (byte) 0xFF;
        p[3] = (byte) 0xFF;
        // 循环次数，0 = 无限
        p[4] = (byte) (loopCount & 0xFF);
        p[5] = (byte) ((loopCount >> 8) & 0xFF);
        return p;
    }

    private void writeChunk(String tag, byte[] payload) throws IOException {
        out.write(tag.charAt(0));
        out.write(tag.charAt(1));
        out.write(tag.charAt(2));
        out.write(tag.charAt(3));
        writeU32(payload.length);
        out.write(payload);
        int pad = payload.length & 1;
        if (pad == 1) {
            out.write(0);   // RIFF 要求偶数对齐
        }
        riffSize += 8 + payload.length + pad;
    }

    private static void writeChunk(ByteArrayOutputStream os, String tag, byte[] payload)
            throws IOException {
        for (int i = 0; i < 4; i++) {
            os.write(tag.charAt(i));
        }
        writeU32(os, payload.length);
        os.write(payload);
        if ((payload.length & 1) == 1) {
            os.write(0);
        }
    }

    private void writeU32(long v) throws IOException {
        out.write((int) (v & 0xFF));
        out.write((int) ((v >>> 8) & 0xFF));
        out.write((int) ((v >>> 16) & 0xFF));
        out.write((int) ((v >>> 24) & 0xFF));
    }

    private static void writeU32(ByteArrayOutputStream os, int v) throws IOException {
        os.write(v & 0xFF);
        os.write((v >>> 8) & 0xFF);
        os.write((v >>> 16) & 0xFF);
        os.write((v >>> 24) & 0xFF);
    }

    private static int readU32(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static void putU24(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
        b[off + 2] = (byte) ((v >>> 16) & 0xFF);
    }
}
