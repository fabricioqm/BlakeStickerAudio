package dev.blakestickeraudio.codec

import kotlin.math.sqrt

/** Computes the classic sticker border: the shape of an image grown by a given radius, with smooth edges. */
class Outline(private val width: Int, private val height: Int) {
    private val squared = FloatArray(width * height)
    private val distances = DistanceTransform(maxOf(width, height))

    /**
     * Fills [out] with the opacity (0-255) of the grown shape. The cost does not depend on the radius.
     *
     * @param alpha opacity of each pixel of the image
     */
    fun grow(alpha: ByteArray, radius: Float, out: ByteArray, threshold: Int = 110) {
        val line = distances.line
        val result = distances.result
        for (i in squared.indices) squared[i] = if ((alpha[i].toInt() and 0xFF) >= threshold) 0f else DistanceTransform.FAR
        for (x in 0 until width) {
            for (y in 0 until height) line[y] = squared[y * width + x]
            distances.run(height)
            for (y in 0 until height) squared[y * width + x] = result[y]
        }
        // Distances beyond the radius do not matter, which avoids most square roots.
        val reach = (radius + 1f) * (radius + 1f)
        for (y in 0 until height) {
            val start = y * width
            squared.copyInto(line, 0, start, start + width)
            distances.run(width)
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
}
