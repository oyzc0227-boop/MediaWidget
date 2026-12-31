package com.apd.mediawidget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 从用户选中的视频里抽帧并生成 1200x600 的动画 WebP。
 *
 * 直接用 content:// URI 读，不复制源视频——生成完只需要动画文件，
 * 源视频的临时读权限用完即可丢弃。
 *
 * 抽帧优先走 {@link SequentialVideoDecoder}（MediaCodec 顺序硬解，O(n)）；
 * 极少数解码器不支持可读 YUV 输出时，退回 MediaMetadataRetriever 逐帧取（O(n²) 但兼容）。
 */
public final class FrameExtractor {

    /** 4x2 widget 的画布尺寸（2:1），与已验证的规格一致 */
    public static final int CANVAS_W = 1200;
    public static final int CANVAS_H = 600;
    /** 2x2 widget 的画布尺寸（1:1）；面积比 4x2 小，文件也更小更快 */
    public static final int SQUARE_W = 600;
    public static final int SQUARE_H = 600;
    /** 内容帧率 */
    public static final int FPS = 30;
    private static final int FRAME_INTERVAL_US = 1_000_000 / FPS;
    /**
     * 编码帧时长。30fps 的目标周期是 33.33ms，但系统渲染每帧会额外等一个刷新周期，
     * 实测 14ms 略偏快，17ms 更接近正确速度（60Hz 空闲态）。
     */
    public static final int FRAME_DURATION_MS = 17;
    /** 可选片段的最短 / 默认 / 最长长度 */
    public static final int MIN_SEGMENT_MS = 500;
    public static final int DEFAULT_SEGMENT_MS = 2000;
    /** 最长片段：20 秒 = 600 帧。写入器已改为流式写盘，不会因帧数多而 OOM */
    public static final int MAX_SEGMENT_MS = 20000;
    private static final int WEBP_QUALITY = 75;
    /** 取景框最小比例（相对画面内能放下的最大框），再小画质会明显糊 */
    public static final float MIN_CROP_SCALE = 0.25f;
    /** 流水线画布数量：3 张足够的预取深度，再多只是白占内存 */
    private static final int PIPELINE_BUFFERS = 3;
    private static final String TAG = "FrameExtractor";

    public interface Progress {
        void onProgress(int done, int total);
    }

    public static final class Result {
        public final File file;
        public final int frames;
        public final int durationMs;
        /** 实际使用的解码方式，便于在界面上确认是否走了硬解。 */
        public final String engine;
        /** 生成耗时（毫秒） */
        public final long elapsedMs;

        Result(File file, int frames, int durationMs, String engine, long elapsedMs) {
            this.file = file;
            this.frames = frames;
            this.durationMs = durationMs;
            this.engine = engine;
            this.elapsedMs = elapsedMs;
        }
    }

    private FrameExtractor() {
    }

    /**
     * @param source     视频 content:// URI 或 file://
     * @param out        输出动画 WebP 文件
     * @param startMs    起始位置（毫秒）
     * @param segmentMs  截取时长（毫秒），超过上限会被裁剪
     */
    public static Result generate(Context context, Uri source, File out,
                                  int startMs, int segmentMs,
                                  int canvasW, int canvasH,
                                  float cropX, float cropY, float cropScale,
                                  Progress progress)
            throws IOException {

        segmentMs = Math.max(MIN_SEGMENT_MS, Math.min(segmentMs, MAX_SEGMENT_MS));
        int totalFrames = Math.max(1, (int) ((long) segmentMs * FPS / 1000));
        final long t0 = android.os.SystemClock.elapsedRealtime();

        // 1) 顺序硬解（快）
        Throwable seqError = null;
        try {
            int produced = generateSequential(context, source, out, startMs,
                    totalFrames, canvasW, canvasH, cropX, cropY, cropScale, progress);
            if (produced > 0) {
                return new Result(out, produced, produced * FRAME_DURATION_MS,
                        context.getString(R.string.engine_hardware),
                        android.os.SystemClock.elapsedRealtime() - t0);
            }
            seqError = new IOException("sequential decoder produced 0 frames");
        } catch (Throwable t) {
            seqError = t;
        }

        // 顺序解码失败，删掉可能写了一半的文件后回退
        //noinspection ResultOfMethodCallIgnored
        out.delete();
        Log.w(TAG, "sequential decode failed, falling back to retriever", seqError);

        // 2) 兼容回退：逐帧 getFrameAtTime（慢但覆盖面广）
        int produced = generateLegacy(context, source, out, startMs,
                totalFrames, canvasW, canvasH, cropX, cropY, cropScale, progress);
        if (produced <= 0) {
            throw new IOException(context.getString(R.string.error_no_frames));
        }
        return new Result(out, produced, produced * FRAME_DURATION_MS,
                context.getString(R.string.engine_frame_by_frame),
                android.os.SystemClock.elapsedRealtime() - t0);
    }

    /**
     * 顺序硬解，一遍解码 + 按 30fps 采样。
     *
     * 解码/转换在调用线程，WebP 压缩与写盘在 {@link EncodePipeline} 的编码线程，
     * 两者用固定数量的画布轮转交接——单线程时这两段是串行的，实测 82ms/帧，
     * 拆开之后总耗时接近较慢的那一段。
     */
    private static int generateSequential(Context context, Uri source, File out,
                                          int startMs, int totalFrames,
                                          int canvasW, int canvasH,
                                          float cropX, float cropY, float cropScale,
                                          Progress progress)
            throws IOException {
        final EncodePipeline pipeline =
                new EncodePipeline(context, out, PIPELINE_BUFFERS, canvasW, canvasH);
        final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        final Matrix matrix = new Matrix();
        boolean done = false;
        try {
            int emitted = SequentialVideoDecoder.decode(context, source,
                    startMs * 1000L, totalFrames, FPS,
                    (frame, rotation) -> {
                        FrameSlot slot = pipeline.acquire();
                        drawCenterCrop(frame, slot.bitmap, slot.canvas, rotation, matrix, paint,
                                cropX, cropY, cropScale);
                        pipeline.submit(slot);
                    }, progress);
            if (emitted <= 0) {
                throw new IOException("sequential decoder produced no frames");
            }
            pipeline.finish();
            done = true;
            return emitted;
        } finally {
            if (!done) {
                pipeline.abortQuietly();
            }
        }
    }

    /** 兼容路径：逐帧 seek + 解码。 */
    private static int generateLegacy(Context context, Uri source, File out,
                                      int startMs, int totalFrames,
                                      int canvasW, int canvasH,
                                      float cropX, float cropY, float cropScale,
                                      Progress progress)
            throws IOException {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        AnimatedWebpWriter writer = null;
        boolean done = false;
        try {
            retriever.setDataSource(context, source);

            writer = new AnimatedWebpWriter(out, canvasW, canvasH, 0);
            Bitmap reUse = null;
            Canvas reUseCanvas = null;
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            Matrix matrix = new Matrix();
            int produced = 0;

            for (int i = 0; i < totalFrames; i++) {
                long timeUs = (startMs * 1000L) + (long) i * FRAME_INTERVAL_US;
                Bitmap frame = retriever.getFrameAtTime(timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST);
                if (frame == null) {
                    frame = retriever.getFrameAtTime(timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                }
                if (frame == null) {
                    continue;
                }

                if (reUse == null) {
                    reUse = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888);
                    reUse.setHasAlpha(false);
                    reUseCanvas = new Canvas(reUse);
                }
                // retriever 返回的帧已经按旋转元数据摆正，rotation 传 0
                drawCenterCrop(frame, reUse, reUseCanvas, 0, matrix, paint,
                        cropX, cropY, cropScale);
                if (frame != reUse) {
                    frame.recycle();
                }

                writer.addFrame(reUse, FRAME_DURATION_MS, WEBP_QUALITY);
                produced++;
                if (progress != null) {
                    progress.onProgress(produced, totalFrames);
                }
            }

            if (reUse != null) {
                reUse.recycle();
            }
            if (produced == 0) {
                throw new IOException(context.getString(R.string.error_no_frames));
            }
            writer.finish();
            done = true;
            return produced;
        } finally {
            if (writer != null && !done) {
                writer.abortQuietly();
            }
            try {
                retriever.release();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 一张可写的画布 + 复用的 Canvas，作为流水线上的交接槽。 */
    private static final class FrameSlot {
        final Bitmap bitmap;
        final Canvas canvas;

        FrameSlot(int width, int height) {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.setHasAlpha(false);
            canvas = new Canvas(bitmap);
        }

        void recycle() {
            bitmap.recycle();
        }
    }

    /**
     * 解码线程 → 编码线程的双线程流水线。
     *
     * 为什么有效：
     *   - YUV→ARGB 转换 + centerCrop 吃 CPU 与硬件解码器；
     *   - WebP 压缩 + 写盘吃编码器。
     *   单线程时这两段严格串行（82ms/帧），并行后总耗时接近较慢的一段。
     *
     * 用 {@link #PIPELINE_BUFFERS} 张画布轮转 + 两个有界队列做背压：
     * 编码端不消费时解码端会阻塞，所以内存不会随帧数增长（
     * 早期把所有帧堆在内存里曾经 OOM）。
     */
    private static final class EncodePipeline {

        private final AnimatedWebpWriter writer;
        private final Context context;
        /** 空闲画布池 */
        private final ArrayBlockingQueue<FrameSlot> free;
        /** 待编码队列；元素是 FrameSlot，队尾是结束标记 */
        private final ArrayBlockingQueue<Object> queue;
        private final Object endToken = new Object();
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final Thread worker;
        private boolean aborted;

        EncodePipeline(Context context, File out, int buffers, int width, int height)
                throws IOException {
            this.context = context;
            writer = new AnimatedWebpWriter(out, width, height, 0);
            free = new ArrayBlockingQueue<>(buffers);
            queue = new ArrayBlockingQueue<>(buffers);
            for (int i = 0; i < buffers; i++) {
                free.add(new FrameSlot(width, height));
            }
            worker = new Thread(this::consume, "mediawidget-webp-encoder");
            worker.setDaemon(true);
            worker.start();
        }

        /** 取一张空闲画布；编码端长时间不归还就失败，避免永久阻塞。 */
        FrameSlot acquire() throws IOException {
            throwIfFailed();
            try {
                FrameSlot slot = free.poll(1, TimeUnit.SECONDS);
                if (slot != null) {
                    return slot;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(
                        context.getString(R.string.error_acquire_canvas_interrupted), e);
            }
            throwIfFailed();
            throw new IOException(context.getString(R.string.error_encoder_canvas_timeout));
        }

        /** 交给编码线程；队列满时阻塞（背压），失败时把画布收回。 */
        void submit(FrameSlot slot) throws IOException {
            throwIfFailed();
            try {
                if (queue.offer(slot, 1, TimeUnit.SECONDS)) {
                    return;
                }
            } catch (InterruptedException e) {
                free.offer(slot);
                Thread.currentThread().interrupt();
                throw new IOException(
                        context.getString(R.string.error_submit_canvas_interrupted), e);
            }
            free.offer(slot);
            throwIfFailed();
            throw new IOException(context.getString(R.string.error_encoder_not_consuming));
        }

        /** 投递结束标记，等编码线程写完并关闭文件。 */
        void finish() throws IOException {
            try {
                if (!queue.offer(endToken, 10, TimeUnit.SECONDS)) {
                    throw new IOException(
                            context.getString(R.string.error_encoder_finish_timeout));
                }
                worker.join(60_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(
                        context.getString(R.string.error_wait_encoder_interrupted), e);
            }
            if (worker.isAlive()) {
                throw new IOException(context.getString(R.string.error_encoder_timeout));
            }
            Throwable t = failure.get();
            if (t != null) {
                throw t instanceof IOException
                        ? (IOException) t
                        : new IOException(context.getString(R.string.error_encode_failed), t);
            }
            recycleRemaining();
        }

        /** 出错收尾：停线程、关文件、把画布全部回收。 */
        void abortQuietly() {
            if (!aborted) {
                aborted = true;
                worker.interrupt();
                try {
                    worker.join(1000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            writer.abortQuietly();
            recycleRemaining();
        }

        private void consume() {
            try {
                while (true) {
                    Object item = queue.take();
                    if (item == endToken) {
                        break;
                    }
                    FrameSlot slot = (FrameSlot) item;
                    writer.addFrame(slot.bitmap, FRAME_DURATION_MS, WEBP_QUALITY);
                    // 队列容量与画布总数相同，归还不会失败
                    free.offer(slot);
                }
                writer.finish();
            } catch (Throwable t) {
                // 记录下来交给主线程抛出，主线程负责删除半成品文件
                failure.compareAndSet(null, t);
            }
        }

        private void throwIfFailed() throws IOException {
            Throwable t = failure.get();
            if (t != null) {
                throw t instanceof IOException
                        ? (IOException) t
                        : new IOException(context.getString(R.string.error_encode_failed), t);
            }
        }

        private void recycleRemaining() {
            FrameSlot slot;
            while ((slot = free.poll()) != null) {
                slot.recycle();
            }
            Object item;
            while ((item = queue.poll()) != null) {
                if (item instanceof FrameSlot) {
                    ((FrameSlot) item).recycle();
                }
            }
        }
    }

    /**
     * 等比放大到铺满画布并居中裁切（centerCrop 语义）。
     *
     * @param target   复用的画布 Canvas（避免每帧分配）
     * @param rotation 需要顺时针旋转的角度（MediaCodec 输出的原始帧用）
     */
    private static void drawCenterCrop(Bitmap src, Bitmap dst, Canvas target,
                                       int rotation, Matrix matrix, Paint paint,
                                       float cropX, float cropY, float cropScale) {
        int sw = src.getWidth();
        int sh = src.getHeight();
        boolean swap = rotation == 90 || rotation == 270;
        float effW = swap ? sh : sw;
        float effH = swap ? sw : sh;

        // 画布比例 = 取景框比例。画面里能放下的最大框，就是按这个比例内接的结果。
        float aspect = dst.getWidth() / (float) dst.getHeight();
        float maxW = Math.min(effW, effH * aspect);
        float maxH = maxW / aspect;

        float scale = Math.min(1f, Math.max(MIN_CROP_SCALE, cropScale));
        float cropW = maxW * scale;
        float cropH = maxH * scale;

        // 取景中心：0~1，0.5 居中；夹到「整块取景框仍完整落在画面内」
        float cx = clampCenter(cropX, cropW, effW);
        float cy = clampCenter(cropY, cropH, effH);

        // 把 cropW 铺满画布宽度，等价于 cover 之后再按取景放大
        float k = dst.getWidth() / cropW;

        matrix.reset();
        matrix.postTranslate(-sw / 2f, -sh / 2f);
        matrix.postRotate(rotation);
        matrix.postScale(k, k);
        matrix.postTranslate(dst.getWidth() / 2f - (cx - 0.5f) * effW * k,
                dst.getHeight() / 2f - (cy - 0.5f) * effH * k);

        target.drawColor(Color.BLACK);
        target.drawBitmap(src, matrix, paint);
    }

    /** 把 0~1 的取景中心夹进「取景框仍完整落在画面内」的范围。 */
    static float clampCenter(float value, float cropSize, float total) {
        if (total <= 0f) {
            return 0.5f;
        }
        float half = cropSize / (2f * total);
        if (half >= 0.5f) {
            return 0.5f;
        }
        return Math.min(1f - half, Math.max(half, value));
    }

    /**
     * 取某个时间点的一帧静图，用于裁切预览。
     *
     * 裁切卡片只需要一张静止画面（就像相册的裁剪界面），单次取帧足够便宜，
     * 也不用再开一个 VideoView/解码器，免得和预览播放抢解码器。
     */
    public static Bitmap grabFrame(Context context, Uri source, long timeUs, int maxDim) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(context, source);
            Bitmap f = r.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (f == null) {
                return null;
            }
            int w = f.getWidth();
            int h = f.getHeight();
            int longest = Math.max(w, h);
            if (maxDim > 0 && longest > maxDim) {
                float k = maxDim / (float) longest;
                Bitmap scaled = Bitmap.createScaledBitmap(f,
                        Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)), true);
                if (scaled != f) {
                    f.recycle();
                }
                return scaled;
            }
            return f;
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 时长 + 摆正后的显示尺寸，用于配置页按比例摆放预览。 */
    public static final class VideoInfo {
        public final int durationMs;
        /** 已按旋转元数据摆正的显示宽高 */
        public final int displayWidth;
        public final int displayHeight;

        VideoInfo(int durationMs, int displayWidth, int displayHeight) {
            this.durationMs = durationMs;
            this.displayWidth = displayWidth;
            this.displayHeight = displayHeight;
        }
    }

    public static VideoInfo probeInfo(Context context, Uri source) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(context, source);
            int duration = 0;
            int w = 0;
            int h = 0;
            int rotation = 0;
            try {
                String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                duration = d == null ? 0 : Integer.parseInt(d);
                String sw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                String sh = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                String sr = r.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                w = sw == null ? 0 : Integer.parseInt(sw);
                h = sh == null ? 0 : Integer.parseInt(sh);
                rotation = sr == null ? 0 : Integer.parseInt(sr);
            } catch (Throwable ignored) {
                // 部分容器缺字段，按 16:9 兜底
            }
            if (w <= 0 || h <= 0) {
                return new VideoInfo(duration, 16, 9);
            }
            if (rotation == 90 || rotation == 270) {
                return new VideoInfo(duration, h, w);
            }
            return new VideoInfo(duration, w, h);
        } catch (Throwable t) {
            return new VideoInfo(0, 16, 9);
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }
}
