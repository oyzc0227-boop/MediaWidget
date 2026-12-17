package com.apd.mediawidget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * 顺序硬解：从起点附近的关键帧开始，用 MediaCodec 连续解码，按 30fps 采样。
 *
 * 为什么不用 MediaMetadataRetriever.getFrameAtTime：
 *   它每次调用都要重新 seek 到最近关键帧再向前解到目标时刻，逐帧调用是 O(n²)，
 *   越到片段后半段越慢（实测可到 2 秒/帧）。
 *   这里只 seek 一次，然后顺序消费解码输出，整体 O(n)，通常快一个数量级以上。
 *
 * 输出走 ByteBuffer 模式（不挂 Surface），用 Image 的 YUV420 平面自己转 ARGB，
 * 并按最长边 1280 做降采样，避免 4K 源逐像素转换太慢。
 * 调用方负责传入一个 FrameSink 消费每一帧（帧位图会被复用，必须立即消费）。
 */
final class SequentialVideoDecoder {

    /**
     * 转换时的最长边上限。
     * 最终画布只有 1200x600，再高的中间分辨率没有意义，只会拖慢逐像素转换。
     */
    private static final int MAX_CONVERT_DIM = 1280;

    interface FrameSink {
        void onFrame(Bitmap frame, int rotationDegrees) throws IOException;
    }

    private SequentialVideoDecoder() {
    }

    /**
     * @return 实际输出（采样后）的帧数
     */
    static int decode(Context context, Uri source, long startUs, int targetFrames,
                      int fps, FrameSink sink, FrameExtractor.Progress progress)
            throws IOException {

        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(context, source, null);

            int trackIndex = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    trackIndex = i;
                    format = f;
                    break;
                }
            }
            if (trackIndex < 0 || format == null) {
                throw new IOException("no video track");
            }
            extractor.selectTrack(trackIndex);

            int rotation = readRotation(context, source);
            String mime = format.getString(MediaFormat.KEY_MIME);

            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            final long intervalUs = Math.max(1L, 1_000_000L / fps);
            long nextTargetUs = startUs;
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);

            YuvConverter converter = new YuvConverter();
            Bitmap frameBuf = null;
            int emitted = 0;
            int colorStandard = MediaFormat.COLOR_STANDARD_BT601_NTSC;

            boolean inputDone = false;
            boolean outputDone = false;
            int stall = 0;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            while (!outputDone && emitted < targetFrames) {
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(10_000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                        int size = inBuf == null ? -1 : extractor.readSampleData(inBuf, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            long pts = extractor.getSampleTime();
                            codec.queueInputBuffer(inIdx, 0, size, pts, 0);
                            extractor.advance();
                        }
                    }
                }

                int outIdx = codec.dequeueOutputBuffer(info, 10_000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    try {
                        if (of.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
                            colorStandard = of.getInteger(MediaFormat.KEY_COLOR_STANDARD);
                        }
                    } catch (Throwable ignored) {
                        // 老设备没这个字段，保持默认 BT.601
                    }
                    continue;
                }
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (inputDone && ++stall > 300) {
                        // 解码器迟迟不给 EOS，避免死等
                        break;
                    }
                    continue;
                }
                if (outIdx < 0) {
                    continue;
                }
                stall = 0;

                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                long pts = info.presentationTimeUs;

                if (!eos && pts >= nextTargetUs) {
                    Image image = null;
                    try {
                        image = codec.getOutputImage(outIdx);
                    } catch (Throwable ignored) {
                        // 见下方 null 判断
                    }
                    if (image == null) {
                        codec.releaseOutputBuffer(outIdx, false);
                        throw new IOException("decoder output is not readable YUV (no Image)");
                    }
                    frameBuf = converter.convert(image, frameBuf, colorStandard);
                    // 视频帧率可能低于目标帧率，必要时重复同一帧补齐时间轴
                    while (pts >= nextTargetUs && emitted < targetFrames) {
                        sink.onFrame(frameBuf, rotation);
                        emitted++;
                        nextTargetUs += intervalUs;
                        if (progress != null) {
                            progress.onProgress(emitted, targetFrames);
                        }
                    }
                }

                codec.releaseOutputBuffer(outIdx, false);
                if (eos) {
                    outputDone = true;
                }
            }
            return emitted;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
            }
            try {
                extractor.release();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 视频旋转角度；MediaCodec 输出的是未旋转的原始画面，需要自己转。 */
    private static int readRotation(Context context, Uri source) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(context, source);
            String s = r.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            return s == null ? 0 : Integer.parseInt(s);
        } catch (Throwable t) {
            return 0;
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * YUV420（Planar / SemiPlanar 都能通过 Image 平面访问）转 ARGB。
     *
     * 性能要点（原实现逐像素调 ByteBuffer.get，是主要耗时来源）：
     *   1. 每帧把 Y/U/V 平面用批量 get 拷进复用的 byte[]，避免逐像素虚拟调用
     *   2. 预计算每列 / 每行的源偏移表，内层循环只做数组加法和乘法系数运算
     *   3. 位图与坐标表在尺寸不变时全程复用
     */
    private static final class YuvConverter {
        private int[] argb;
        private byte[] yArr = new byte[0];
        private byte[] uArr = new byte[0];
        private byte[] vArr = new byte[0];
        private int[] colY = new int[0];
        private int[] colU = new int[0];
        private int[] colV = new int[0];
        private int[] rowY = new int[0];
        private int[] rowU = new int[0];
        private int[] rowV = new int[0];

        Bitmap convert(Image image, Bitmap reuse, int colorStandard) throws IOException {
            Rect crop = image.getCropRect();
            int cw = crop.width();
            int ch = crop.height();
            if (cw <= 0 || ch <= 0) {
                crop = new Rect(0, 0, image.getWidth(), image.getHeight());
                cw = crop.width();
                ch = crop.height();
            }

            float k = Math.min(1f, (float) MAX_CONVERT_DIM / Math.max(cw, ch));
            int w = Math.max(1, Math.round(cw * k));
            int h = Math.max(1, Math.round(ch * k));

            if (reuse == null || reuse.getWidth() != w || reuse.getHeight() != h) {
                if (reuse != null) {
                    reuse.recycle();
                }
                reuse = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                reuse.setHasAlpha(false);
            }
            if (argb == null || argb.length != w * h) {
                argb = new int[w * h];
            }

            Image.Plane[] planes = image.getPlanes();
            ByteBuffer yb = planes[0].getBuffer();
            ByteBuffer ub = planes[1].getBuffer();
            ByteBuffer vb = planes[2].getBuffer();
            int yRowStride = planes[0].getRowStride();
            int yPix = planes[0].getPixelStride();
            int uRowStride = planes[1].getRowStride();
            int uPix = planes[1].getPixelStride();
            int vRowStride = planes[2].getRowStride();
            int vPix = planes[2].getPixelStride();

            // ---- 批量拷贝平面数据 ----
            // 注意：crop 的 left/top 可能非 0（H.264 常见），下标是按原始平面算的，
            // 所以需要的字节数要以 crop 的最大坐标为准，不能只用 crop 的宽高。
            int maxSx = Math.max(0, crop.right - 1);
            int maxSy = Math.max(0, crop.bottom - 1);
            int yNeed = maxSy * yRowStride + maxSx * yPix + 1;
            yArr = readPlane(yb, yArr, yNeed);
            int maxUvX = maxSx >> 1;
            int maxUvY = maxSy >> 1;
            uArr = readPlane(ub, uArr, maxUvY * uRowStride + maxUvX * uPix + 1);
            vArr = readPlane(vb, vArr, maxUvY * vRowStride + maxUvX * vPix + 1);

            // ---- 预计算列 / 行偏移 ----
            if (colY.length != w) {
                colY = new int[w];
                colU = new int[w];
                colV = new int[w];
            }
            for (int x = 0; x < w; x++) {
                int sx = crop.left + (int) ((long) x * cw / w);
                if (sx >= crop.right) {
                    sx = crop.right - 1;
                }
                colY[x] = sx * yPix;
                colU[x] = (sx >> 1) * uPix;
                colV[x] = (sx >> 1) * vPix;
            }
            if (rowY.length != h) {
                rowY = new int[h];
                rowU = new int[h];
                rowV = new int[h];
            }
            for (int y = 0; y < h; y++) {
                int sy = crop.top + (int) ((long) y * ch / h);
                if (sy >= crop.bottom) {
                    sy = crop.bottom - 1;
                }
                rowY[y] = sy * yRowStride;
                rowU[y] = (sy >> 1) * uRowStride;
                rowV[y] = (sy >> 1) * vRowStride;
            }

            // ---- 逐像素转换 ----
            boolean hd = colorStandard == MediaFormat.COLOR_STANDARD_BT709;
            // BT.601 与 BT.709 的部分系数不同
            final int cRV = hd ? 459 : 409;
            final int cGU = hd ? 55 : 100;
            final int cGV = hd ? 136 : 208;
            final int cBU = hd ? 541 : 516;

            final byte[] ya = yArr;
            final byte[] ua = uArr;
            final byte[] va = vArr;
            final int[] cy = colY;
            final int[] cu = colU;
            final int[] cv = colV;
            final int[] ry = rowY;
            final int[] ru = rowU;
            final int[] rvArr = rowV;
            final int[] out = argb;

            int idx = 0;
            for (int y = 0; y < h; y++) {
                final int yOff = ry[y];
                final int uOff = ru[y];
                final int vOff = rvArr[y];
                for (int x = 0; x < w; x++) {
                    int yy = (ya[yOff + cy[x]] & 0xFF) - 16;
                    if (yy < 0) {
                        yy = 0;
                    }
                    int u = (ua[uOff + cu[x]] & 0xFF) - 128;
                    int v = (va[vOff + cv[x]] & 0xFF) - 128;

                    int yc = 298 * yy + 128;
                    int r = (yc + cRV * v) >> 8;
                    int g = (yc - cGU * u - cGV * v) >> 8;
                    int b = (yc + cBU * u) >> 8;

                    if (r < 0) {
                        r = 0;
                    } else if (r > 255) {
                        r = 255;
                    }
                    if (g < 0) {
                        g = 0;
                    } else if (g > 255) {
                        g = 255;
                    }
                    if (b < 0) {
                        b = 0;
                    } else if (b > 255) {
                        b = 255;
                    }
                    out[idx++] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
            }

            reuse.setPixels(out, 0, w, 0, 0, w, h);
            return reuse;
        }

        /**
         * 把平面数据批量读进复用数组。
         *
         * 平面数据从 buffer 的 position() 开始，而行/列偏移都是从数据起点算的，
         * 所以这里从 position() 拷起，数组下标 0 对应数据起点。
         * 数据不足时抛异常，让上层回退到兼容路径，避免越界访问。
         */
        private static byte[] readPlane(ByteBuffer buf, byte[] dst, int need)
                throws IOException {
            int base = buf.position();
            int avail = Math.max(0, buf.limit() - base);
            if (avail < need) {
                throw new IOException("plane too small: need " + need + ", have " + avail);
            }
            if (dst.length < need) {
                dst = new byte[need];
            }
            ByteBuffer dup = buf.duplicate();
            dup.position(base);
            dup.get(dst, 0, need);
            return dst;
        }
    }
}
