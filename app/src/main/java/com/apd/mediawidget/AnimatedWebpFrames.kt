package com.apd.mediawidget

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Reads the still frames out of the animated WebP produced by [AnimatedWebpWriter].
 *
 * The format is a simple RIFF container: each ANMF payload starts with a 16-byte
 * frame header followed by ordinary WebP chunks (VP8/VP8L and optionally ALPH).
 * We only need the frames, not a full WebP decoder, so this parser stays tiny.
 */
internal object AnimatedWebpFrames {

    class FrameInfo(
        val payloadStart: Int,
        val payloadEnd: Int,
        val offsetX: Int,
        val offsetY: Int,
        val width: Int,
        val height: Int,
        val durationMs: Int,
    )

    class Parsed(val bytes: ByteArray, val frames: List<FrameInfo>)

    fun parse(file: File): Parsed? {
        val bytes = try {
            file.readBytes()
        } catch (e: Exception) {
            return null
        }
        if (bytes.size < 12) return null
        if (tag(bytes, 0) != "RIFF" || tag(bytes, 8) != "WEBP") return null

        val frames = ArrayList<FrameInfo>()
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkTag = tag(bytes, pos) ?: break
            val sizeLong = readU32(bytes, pos + 4)
            if (sizeLong > Int.MAX_VALUE - 16) return null
            val size = sizeLong.toInt()
            val start = pos + 8
            val end = start + size
            if (end > bytes.size) return null
            if (chunkTag == "ANMF") {
                if (size < 16) return null
                frames += FrameInfo(
                    payloadStart = start + 16,
                    payloadEnd = end,
                    offsetX = readU24(bytes, start),
                    offsetY = readU24(bytes, start + 3),
                    width = readU24(bytes, start + 6) + 1,
                    height = readU24(bytes, start + 9) + 1,
                    durationMs = readU24(bytes, start + 12),
                )
            }
            pos = end + (size and 1)
        }
        if (frames.isEmpty()) return null
        return Parsed(bytes, frames)
    }

    /** Rebuilds one ANMF frame as a standalone still WebP. */
    fun extractFrame(parsed: Parsed, frame: FrameInfo): ByteArray? {
        val bytes = parsed.bytes
        val chunks = ByteArrayOutputStream()
        var hasAlpha = false
        var pos = frame.payloadStart
        while (pos + 8 <= frame.payloadEnd) {
            val chunkTag = tag(bytes, pos) ?: return null
            val sizeLong = readU32(bytes, pos + 4)
            if (sizeLong > Int.MAX_VALUE) return null
            val size = sizeLong.toInt()
            val end = pos + 8 + size
            if (end > frame.payloadEnd) return null
            if (chunkTag == "ALPH") hasAlpha = true
            val paddedEnd = end + (size and 1)
            if (paddedEnd > frame.payloadEnd) return null
            chunks.write(bytes, pos, paddedEnd - pos)
            pos = paddedEnd
        }
        if (pos != frame.payloadEnd || chunks.size() == 0) return null

        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0, 0, 0, 0)) // RIFF size placeholder
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        if (hasAlpha) {
            // Static WebP with alpha needs a VP8X chunk in front of ALPH/VP8.
            out.write("VP8X".toByteArray(Charsets.US_ASCII))
            writeU32(out, 10)
            out.write(0x10) // alpha present
            out.write(byteArrayOf(0, 0, 0))
            writeU24(out, frame.width - 1)
            writeU24(out, frame.height - 1)
        }
        chunks.writeTo(out)
        val result = out.toByteArray()
        val riffSize = result.size - 8
        result[4] = (riffSize and 0xFF).toByte()
        result[5] = ((riffSize ushr 8) and 0xFF).toByte()
        result[6] = ((riffSize ushr 16) and 0xFF).toByte()
        result[7] = ((riffSize ushr 24) and 0xFF).toByte()
        return result
    }

    private fun tag(bytes: ByteArray, pos: Int): String? {
        if (pos < 0 || pos + 4 > bytes.size) return null
        return String(bytes, pos, 4, Charsets.ISO_8859_1)
    }

    private fun readU32(bytes: ByteArray, pos: Int): Long {
        if (pos < 0 || pos + 4 > bytes.size) return Long.MAX_VALUE
        return (bytes[pos].toLong() and 0xFF) or
                ((bytes[pos + 1].toLong() and 0xFF) shl 8) or
                ((bytes[pos + 2].toLong() and 0xFF) shl 16) or
                ((bytes[pos + 3].toLong() and 0xFF) shl 24)
    }

    private fun readU24(bytes: ByteArray, pos: Int): Int {
        if (pos < 0 || pos + 3 > bytes.size) return 0
        return (bytes[pos].toInt() and 0xFF) or
                ((bytes[pos + 1].toInt() and 0xFF) shl 8) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 16)
    }

    private fun writeU24(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
