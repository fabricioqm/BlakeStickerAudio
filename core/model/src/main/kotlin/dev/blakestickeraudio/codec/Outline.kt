package dev.blakestickeraudio.codec

import kotlin.math.sqrt

/** Computes the classic sticker border: the shape of an image grown by a given radius, with smooth edges. */
class Outline(private val width: Int, private val height: Int) {
    private val squared = FloatArray(width * height)
    private val longest = maxOf(width, height)
    private val line = FloatArray(longest)
    private val result = FloatArray(longest)
    private val sites = IntArray(longest)
    private val bounds = FloatArray(longest + 1)

    /**
     * Fills [out] with the opacity (0-255) of the grown shape. Uses an exact distance transform (Felzenszwalb and
     * Huttenlocher), so the cost does not depend on the radius.
     *
     * @param alpha opacity of each pixel of the image
     */
    fun grow(alpha: ByteArray, radius: Float, out: ByteArray, threshold: Int = 110) {
        for (i in squared.indices) squared[i] = if ((alpha[i].toInt() and 0xFF) >= threshold) 0f else FAR
        for (x in 0 until width) {
            for (y in 0 until height) line[y] = squared[y * width + x]
            transform(height)
            for (y in 0 until height) squared[y * width + x] = result[y]
        }
        // Distances beyond the radius do not matter, which avoids most square roots.
        val reach = (radius + 1f) * (radius + 1f)
        for (y in 0 until height) {
            val start = y * width
            squared.copyInto(line, 0, start, start + width)
            transform(width)
            for (x in 0 until width) {
                val d2 = result[x]
                out[start + x] = when {
                    d2 >= reach -> 0
                    d2 == 0f -> -1 // 255
                    else -> ((radius + 0.5f - sqrt(d2)).coerceIn(0f, 1f) * 255f).toInt().toByte()
                }
            }
        }
    }

    /** One-dimensional squared distance transform of [line] into [result]. */
    private fun transform(n: Int) {
        var k = 0
        sites[0] = 0
        bounds[0] = -FAR
        bounds[1] = FAR
        for (q in 1 until n) {
            var s: Float
            while (true) {
                val p = sites[k]
                s = ((line[q] + q.toFloat() * q) - (line[p] + p.toFloat() * p)) / (2f * (q - p))
                if (s > bounds[k] || k == 0) break
                k--
            }
            if (s <= bounds[k]) {
                // Only possible for the first site: q replaces it.
                sites[0] = q
                bounds[1] = FAR
                continue
            }
            k++
            sites[k] = q
            bounds[k] = s
            bounds[k + 1] = FAR
        }
        k = 0
        for (q in 0 until n) {
            while (bounds[k + 1] < q) k++
            val d = (q - sites[k]).toFloat()
            result[q] = d * d + line[sites[k]]
        }
    }

    private companion object {
        const val FAR = 1e9f
    }
}
