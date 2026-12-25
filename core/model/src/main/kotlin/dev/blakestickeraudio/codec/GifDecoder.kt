package dev.blakestickeraudio.codec

/**
 * Decodes every frame of a GIF, fully composed, at its original size. Android can play GIFs but does not give access to
 * their frames, which the editor needs in order to trim, remove and reorder them.
 */
class GifDecoder(private val data: ByteArray) {

    var width = 0
        private set
    var height = 0
        private set

    private var pos = 0

    /** Whether the pixels are read, or only the structure. */
    private var drawing = true

    /**
     * Goes through the file without drawing it, which is quick whatever its size: a small file can hold thousands of
     * enormous frames.
     *
     * @param onFrame receives the duration of each frame. Return false to stop
     */
    fun measure(onFrame: (durationMs: Int) -> Boolean) {
        drawing = false
        try {
            decode { _, ms -> onFrame(ms) }
        } finally {
            drawing = true
        }
    }

    /**
     * Calls [onFrame] with the ARGB pixels and duration of each frame. The array is reused: copy it to keep it.
     * A truncated file delivers the frames that could be read. Return false from [onFrame] to stop.
     */
    fun decode(onFrame: (pixels: IntArray, durationMs: Int) -> Boolean) {
        require(data.size > 13 && String(data, 0, 3, Charsets.US_ASCII) == "GIF") { "Not a GIF" }
        pos = 6
        width = u16()
        height = u16()
        require(width > 0 && height > 0 && width.toLong() * height <= MAX_PIXELS) { "Invalid GIF size" }
        val packed = u8()
        pos += 2 // Background color and aspect ratio: browsers ignore both.
        val globalTable = if (packed and 0x80 != 0) colorTable(2 shl (packed and 7)) else null

        val canvas = IntArray(if (drawing) width * height else 0)
        var saved: IntArray? = null
        var delayMs = DEFAULT_DELAY_MS
        var transparent = -1
        var disposal = 0
        try {
            while (pos < data.size) {
                when (u8()) {
                    0x21 -> {
                        if (u8() == 0xF9) {
                            pos++ // Block size, always 4.
                            val flags = u8()
                            disposal = (flags shr 2) and 7
                            val delay = u16()
                            // Same rule as browsers: 0 and 1 mean "unspecified".
                            delayMs = if (delay <= 1) DEFAULT_DELAY_MS else delay * 10
                            val index = u8()
                            transparent = if (flags and 1 != 0) index else -1
                            pos++ // Terminator.
                        } else {
                            skipBlocks()
                        }
                    }

                    0x2C -> {
                        val fx = u16()
                        val fy = u16()
                        val fw = u16()
                        val fh = u16()
                        val flags = u8()
                        val table = if (flags and 0x80 != 0) colorTable(2 shl (flags and 7)) else globalTable
                        if (disposal == 3 && drawing) saved = canvas.copyOf()
                        if (drawing && table != null && fw > 0 && fh > 0 && fw.toLong() * fh <= MAX_PIXELS) {
                            val indices = lzw(fw * fh)
                            draw(canvas, indices, fx, fy, fw, fh, flags and 0x40 != 0, table, transparent)
                        } else {
                            pos++
                            skipBlocks()
                        }
                        if (!onFrame(canvas, delayMs)) return
                        if (drawing) when (disposal) {
                            2 -> clear(canvas, fx, fy, fw, fh)
                            3 -> saved?.copyInto(canvas)
                        }
                        delayMs = DEFAULT_DELAY_MS
                        transparent = -1
                        disposal = 0
                    }

                    0x3B -> return
                    else -> Unit // Stray bytes between blocks are tolerated.
                }
            }
        } catch (_: IndexOutOfBoundsException) {
            // Truncated file: keep what was delivered.
        }
    }

    private fun draw(
        canvas: IntArray, indices: ByteArray, fx: Int, fy: Int, fw: Int, fh: Int,
        interlaced: Boolean, table: IntArray, transparent: Int,
    ) {
        var row = 0
        var pass = 0
        for (line in 0 until fh) {
            val y = if (interlaced) row else line
            if (interlaced) {
                row += INTERLACE_STEP[pass]
                while (row >= fh && pass < 3) {
                    pass++
                    row = INTERLACE_START[pass]
                }
            }
            val cy = fy + y
            if (cy >= height) continue
            val source = line * fw
            val target = cy * width
            for (x in 0 until minOf(fw, width - fx)) {
                val index = indices[source + x].toInt() and 0xFF
                if (index != transparent && index < table.size) canvas[target + fx + x] = table[index]
            }
        }
    }

    private fun clear(canvas: IntArray, fx: Int, fy: Int, fw: Int, fh: Int) {
        for (y in fy until minOf(fy + fh, height)) {
            val start = y * width
            if (fx < width) canvas.fill(0, start + fx, start + minOf(fx + fw, width))
        }
    }

    private fun lzw(pixelCount: Int): ByteArray {
        val out = ByteArray(pixelCount)
        val minSize = u8()
        if (minSize > 11) {
            skipBlocks()
            return out
        }
        val prefix = ShortArray(4096)
        val suffix = ByteArray(4096)
        val stack = ByteArray(4097)
        val clear = 1 shl minSize
        val end = clear + 1
        for (i in 0 until clear) suffix[i] = i.toByte()
        var codeSize = minSize + 1
        var next = clear + 2
        var old = -1
        var first = 0
        var bits = 0
        var bitCount = 0
        var block = 0
        var written = 0
        while (written < pixelCount) {
            while (bitCount < codeSize) {
                if (block == 0) {
                    block = u8()
                    if (block == 0) return out // Ended early: the rest stays at index 0.
                }
                bits = bits or (u8() shl bitCount)
                bitCount += 8
                block--
            }
            var code = bits and ((1 shl codeSize) - 1)
            bits = bits ushr codeSize
            bitCount -= codeSize
            if (code == clear) {
                codeSize = minSize + 1
                next = clear + 2
                old = -1
                continue
            }
            if (code == end) break
            if (old == -1) {
                if (code >= clear) break // Corrupt data.
                out[written++] = suffix[code]
                old = code
                first = code
                continue
            }
            val incoming = code
            var top = 0
            if (code >= next) {
                if (code > next) break // Corrupt data.
                stack[top++] = first.toByte()
                code = old
            }
            while (code >= clear) {
                stack[top++] = suffix[code]
                code = prefix[code].toInt() and 0xFFFF
            }
            first = suffix[code].toInt() and 0xFF
            stack[top++] = first.toByte()
            if (next < 4096) {
                prefix[next] = old.toShort()
                suffix[next] = first.toByte()
                next++
                if (next and (next - 1) == 0 && next < 4096) codeSize++
            }
            old = incoming
            while (top > 0 && written < pixelCount) out[written++] = stack[--top]
        }
        pos += block
        skipBlocks()
        return out
    }

    private fun colorTable(size: Int) = IntArray(size) {
        (0xFF shl 24) or (u8() shl 16) or (u8() shl 8) or u8()
    }

    private fun skipBlocks() {
        while (true) {
            val size = u8()
            if (size == 0) return
            pos += size
        }
    }

    private fun u8(): Int = data[pos++].toInt() and 0xFF
    private fun u16(): Int = u8() or (u8() shl 8)

    companion object {
        private const val DEFAULT_DELAY_MS = 100

        /** Largest frame: each one takes 4 bytes per pixel, several times over. */
        const val MAX_PIXELS = 3840L * 2160
        private val INTERLACE_START = intArrayOf(0, 4, 2, 1)
        private val INTERLACE_STEP = intArrayOf(8, 8, 4, 2)
    }
}
