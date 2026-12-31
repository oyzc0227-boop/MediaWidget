package com.apd.mediawidget

import android.content.Context
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Turns the generated animated WebP into a small set of still frames suitable for
 * RemoteCompose. The RemoteCompose player keeps every embedded bitmap in memory
 * (20 MB per player), so frames are downscaled and sampled instead of
 * shipping all 30 fps frames at full 1200x600 resolution.
 *
 * The fallback path targets up to 20 fps. At the current RemoteCompose frame
 * size that only holds for clips of roughly one second; longer clips keep the
 * frame size and lower the frame rate because the 20 MB player limit makes
 * 20 fps at full res impossible.
 */
internal class RemoteComposeVideoPlan private constructor(
    val file: File,
    val bytes: ByteArray,
    val frames: List<AnimatedWebpFrames.FrameInfo>,
    val selected: IntArray,
    val targetWidth: Int,
    val targetHeight: Int,
    val playbackFps: Float,
) {
    companion object {
        private const val TARGET_AREA = 180_000
        private const val MEMORY_BUDGET = 14L * 1024 * 1024
        private const val MAX_FPS = 20f
        private const val MIN_FPS = 5f
        /**
         * 20 frames is enough for ~1 second at 20 fps. 2 seconds would need 40
         * frames, which cannot fit at the current frame resolution (and would
         * also make the PNG document larger).
         */
        private const val MAX_FRAMES = 20

        fun create(context: Context, widgetId: Int): RemoteComposeVideoPlan? {
            val file = WidgetStateStore.file(context, widgetId) ?: return null
            if (!file.exists()) return null
            val durationMs = WidgetStateStore.durationMs(context, widgetId)
            if (durationMs <= 0) return null

            val parsed = AnimatedWebpFrames.parse(file) ?: return null
            val sourceFrames = parsed.frames
            if (sourceFrames.size < 2) return null

            val first = sourceFrames[0]
            val sourceW = first.width
            val sourceH = first.height
            if (sourceW <= 0 || sourceH <= 0) return null
            for (frame in sourceFrames) {
                // This project always writes full-canvas opaque frames; anything else
                // is safer to leave to the legacy widget path.
                if (frame.width != sourceW || frame.height != sourceH ||
                    frame.offsetX != 0 || frame.offsetY != 0
                ) {
                    return null
                }
            }

            val scale = min(1.0, sqrt(TARGET_AREA.toDouble() / (sourceW.toDouble() * sourceH)))
            val targetW = (sourceW * scale).roundToInt().coerceAtLeast(2)
            val targetH = (sourceH * scale).roundToInt().coerceAtLeast(2)
            val frameBytes = targetW.toLong() * targetH * 4L
            val memoryFrames = (MEMORY_BUDGET / frameBytes).toInt().coerceAtLeast(2)
            val maxFrames = min(memoryFrames, MAX_FRAMES)

            val durationSec = durationMs / 1000f
            val targetFps = min(MAX_FPS, maxFrames / durationSec)
            if (targetFps < MIN_FPS) return null

            var frameCount = (durationSec * targetFps).toInt().coerceAtLeast(2)
            frameCount = min(frameCount, maxFrames)
            frameCount = min(frameCount, sourceFrames.size)
            if (frameCount < 2) return null

            val selected = IntArray(frameCount) { i ->
                (i.toLong() * sourceFrames.size / frameCount).toInt()
            }
            val actualFps = frameCount / durationSec
            if (actualFps < MIN_FPS) return null

            return RemoteComposeVideoPlan(
                file = file,
                bytes = parsed.bytes,
                frames = sourceFrames,
                selected = selected,
                targetWidth = targetW,
                targetHeight = targetH,
                playbackFps = actualFps,
            )
        }
    }
}
