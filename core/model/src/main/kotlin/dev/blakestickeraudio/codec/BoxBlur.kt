package dev.blakestickeraudio.codec

import kotlin.math.min

/** Average of the square around each pixel, in the same time whatever its size. */
object BoxBlur {
    /** @param r how far the square reaches from its center */
    fun apply(source: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val horizontal = FloatArray(source.size)
        for (y in 0 until h) {
            val row = y * w
            // Double precision: the error of adding and removing floats would show up in smooth areas.
            var sum = 0.0
            var count = 0
            for (x in 0 until min(r, w)) { sum += source[row + x]; count++ }
            for (x in 0 until w) {
                if (x + r < w) { sum += source[row + x + r]; count++ }
                if (x - r - 1 >= 0) { sum -= source[row + x - r - 1]; count-- }
                horizontal[row + x] = (sum / count).toFloat()
            }
        }
        val out = FloatArray(source.size)
        val sums = DoubleArray(w)
        var count = 0
        for (y in 0 until min(r, h)) { for (x in 0 until w) sums[x] += horizontal[y * w + x]; count++ }
        for (y in 0 until h) {
            if (y + r < h) { for (x in 0 until w) sums[x] += horizontal[(y + r) * w + x]; count++ }
            if (y - r - 1 >= 0) { for (x in 0 until w) sums[x] -= horizontal[(y - r - 1) * w + x]; count-- }
            for (x in 0 until w) out[y * w + x] = (sums[x] / count).toFloat()
        }
        return out
    }
}
