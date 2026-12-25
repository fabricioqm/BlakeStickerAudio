package dev.blakestickeraudio.codec

import java.io.ByteArrayOutputStream

/**
 * Minimal WebP container support. Android can encode and decode single WebP images but cannot write animated ones, nor
 * hand out their frames, so this reads and writes the animation container around the images Android produces.
 *
 * Format: https://developers.google.com/speed/webp/docs/riff_container
 */
object Webp {

    /** One frame of an animation. [data] holds its raw image chunks (ALPH, VP8 or VP8L). */
    class Frame(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val durationMs: Int,
        /** Draw over the previous content instead of replacing it. */
        val blend: Boolean,
        /** Clear the frame's area before drawing the next one. */
        val disposeToBackground: Boolean,
        val data: ByteArray,
    )

    class Info(
        val width: Int,
        val height: Int,
        val hasAlpha: Boolean,
        val isAnimated: Boolean,
        val frames: List<Frame>,
    ) {
        val durationMs: Int get() = frames.sumOf { it.durationMs.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private class Chunk(val type: String, val start: Int, val size: Int)

    fun isWebp(bytes: ByteArray): Boolean =
        bytes.size >= 12 && ascii(bytes, 0) == "RIFF" && ascii(bytes, 8) == "WEBP"

    /** Reads the structure of a WebP file, or returns null if it is not a valid one. */
    fun parse(bytes: ByteArray): Info? {
        if (!isWebp(bytes)) return null
        var width = 0
        var height = 0
        var alpha = false
        var animated = false
        val frames = ArrayList<Frame>()
        for (chunk in chunks(bytes, 12, bytes.size)) {
            val p = chunk.start
            when (chunk.type) {
                "VP8X" -> if (chunk.size >= 10) {
                    val flags = bytes[p].toInt()
                    alpha = flags and FLAG_ALPHA != 0
                    animated = flags and FLAG_ANIMATION != 0
                    width = u24(bytes, p + 4) + 1
                    height = u24(bytes, p + 7) + 1
                }

                "VP8 " -> if (width == 0 && chunk.size >= 10) {
                    width = u16(bytes, p + 6) and 0x3FFF
                    height = u16(bytes, p + 8) and 0x3FFF
                }

                "VP8L" -> if (width == 0 && chunk.size >= 5) {
                    val bits = u32(bytes, p + 1)
                    width = (bits and 0x3FFF).toInt() + 1
                    height = ((bits shr 14) and 0x3FFF).toInt() + 1
                    alpha = (bits shr 28) and 1L == 1L
                }

                "ANMF" -> if (chunk.size >= 16) {
                    val flags = bytes[p + 15].toInt()
                    frames += Frame(
                        x = u24(bytes, p) * 2,
                        y = u24(bytes, p + 3) * 2,
                        width = u24(bytes, p + 6) + 1,
                        height = u24(bytes, p + 9) + 1,
                        durationMs = u24(bytes, p + 12),
                        blend = flags and 2 == 0,
                        disposeToBackground = flags and 1 == 1,
                        data = bytes.copyOfRange(p + 16, p + chunk.size),
                    )
                }
            }
        }
        if (width <= 0 || height <= 0) return null
        return Info(width, height, alpha, animated && frames.isNotEmpty(), frames)
    }

    /** Wraps an animation frame as a standalone WebP image that any decoder can open. */
    fun toStillImage(frame: Frame): ByteArray {
        val body = ByteArrayOutputStream()
        if (chunks(frame.data, 0, frame.data.size).any { it.type == "ALPH" }) {
            writeChunk(body, "VP8X", extendedHeader(FLAG_ALPHA, frame.width, frame.height))
        }
        body.write(imageChunks(frame.data, 0))
        return riff(body.toByteArray())
    }

    /** Takes the image chunks out of a still WebP file, ready to be used as [Frame.data]. */
    fun frameData(still: ByteArray): ByteArray {
        require(isWebp(still)) { "Not a WebP image" }
        return imageChunks(still, 12)
    }

    fun writeAnimation(width: Int, height: Int, frames: List<Frame>, loopCount: Int = 0): ByteArray {
        require(frames.isNotEmpty()) { "An animation needs at least one frame" }
        val body = ByteArrayOutputStream()
        writeChunk(body, "VP8X", extendedHeader(FLAG_ALPHA or FLAG_ANIMATION, width, height))
        // Transparent background color, then the number of repetitions (0 = forever).
        writeChunk(body, "ANIM", ByteArray(4) + le(loopCount.toLong(), 2))
        for (frame in frames) {
            require(frame.x % 2 == 0 && frame.y % 2 == 0) { "Frame offsets must be even" }
            require(frame.x + frame.width <= width && frame.y + frame.height <= height) { "Frame outside the canvas" }
            val flags = (if (frame.blend) 0 else 2) or (if (frame.disposeToBackground) 1 else 0)
            val header = le(frame.x / 2L, 3) + le(frame.y / 2L, 3) + le(frame.width - 1L, 3) + le(frame.height - 1L, 3) +
                le(frame.durationMs.toLong(), 3) + byteArrayOf(flags.toByte())
            writeChunk(body, "ANMF", header + frame.data)
        }
        return riff(body.toByteArray())
    }

    private const val FLAG_ANIMATION = 0x02
    private const val FLAG_ALPHA = 0x10

    private fun imageChunks(bytes: ByteArray, from: Int): ByteArray {
        val out = ByteArrayOutputStream()
        for (chunk in chunks(bytes, from, bytes.size)) {
            // Skips metadata (color profile, EXIF, XMP), which is not allowed inside a frame.
            if (chunk.type == "ALPH" || chunk.type == "VP8 " || chunk.type == "VP8L") {
                writeChunk(out, chunk.type, bytes.copyOfRange(chunk.start, chunk.start + chunk.size))
            }
        }
        return out.toByteArray()
    }

    private fun chunks(bytes: ByteArray, from: Int, end: Int): List<Chunk> {
        val result = ArrayList<Chunk>()
        var p = from
        while (p + 8 <= end) {
            val size = u32(bytes, p + 4)
            if (p + 8 + size > end) break
            result += Chunk(ascii(bytes, p), p + 8, size.toInt())
            p += 8 + size.toInt() + (size.toInt() and 1)
        }
        return result
    }

    private fun extendedHeader(flags: Int, width: Int, height: Int): ByteArray =
        byteArrayOf(flags.toByte(), 0, 0, 0) + le(width - 1L, 3) + le(height - 1L, 3)

    private fun riff(body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(body.size + 12)
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        out.write(le(body.size + 4L, 4))
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        out.write(body)
        return out.toByteArray()
    }

    private fun writeChunk(out: ByteArrayOutputStream, type: String, payload: ByteArray) {
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(le(payload.size.toLong(), 4))
        out.write(payload)
        if (payload.size and 1 == 1) out.write(0)
    }

    private fun ascii(b: ByteArray, p: Int) = String(b, p, 4, Charsets.US_ASCII)
    private fun u8(b: ByteArray, p: Int) = b[p].toInt() and 0xFF
    private fun u16(b: ByteArray, p: Int) = u8(b, p) or (u8(b, p + 1) shl 8)
    private fun u24(b: ByteArray, p: Int) = u16(b, p) or (u8(b, p + 2) shl 16)
    private fun u32(b: ByteArray, p: Int) = u24(b, p).toLong() or (u8(b, p + 3).toLong() shl 24)
    private fun le(value: Long, size: Int) = ByteArray(size) { (value shr (8 * it)).toByte() }
}
