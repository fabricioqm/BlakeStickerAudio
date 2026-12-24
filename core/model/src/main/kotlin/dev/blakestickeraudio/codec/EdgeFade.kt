package dev.blakestickeraudio.codec

import dev.blakestickeraudio.model.FadeSide
import dev.blakestickeraudio.model.FadeSpec
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Makes a picture vanish little by little towards the edges of its visible part, whatever its shape. */
object EdgeFade {
    private const val SOLID = 110

    /**
     * Opacity, from 0 to 255, that each pixel of a picture must be multiplied by.
     *
     * @param alpha opacity of each pixel of the picture, which can be a reduced version of it
     */
    fun mask(alpha: ByteArray, width: Int, height: Int, fade: FadeSpec): ByteArray {
        val amount = fade.amount.coerceIn(0f, 1f)
        if (amount <= 0f) return ByteArray(alpha.size) { -1 }
        return if (fade.side == FadeSide.ALL) around(alpha, width, height, amount) else towards(alpha, width, height, amount, fade.side)
    }

    private fun ease(progress: Float): Float = progress.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
    private fun byte(opacity: Float): Byte = (opacity * 255f + 0.5f).toInt().toByte()

    /** From every point of the outline inwards. */
    private fun around(alpha: ByteArray, width: Int, height: Int, amount: Float): ByteArray {
        // With a margin of one pixel, the edges of the picture count as outline.
        val w = width + 2
        val h = height + 2
        val outside = outside(alpha, width, height)
        val distances = DistanceTransform(max(w, h))
        val squared = FloatArray(w * h) { if (outside[it]) 0f else DistanceTransform.FAR }
        for (x in 0 until w) {
            for (y in 0 until h) distances.line[y] = squared[y * w + x]
            distances.run(h)
            for (y in 0 until h) squared[y * w + x] = distances.result[y]
        }
        var deepest = 0f
        for (y in 0 until h) {
            squared.copyInto(distances.line, 0, y * w, (y + 1) * w)
            distances.run(w)
            distances.result.copyInto(squared, y * w, 0, w)
            for (x in 0 until w) deepest = max(deepest, distances.result[x])
        }
        val reach = max(1f, sqrt(deepest) * amount)
        val exact = FloatArray(w * h) { ease((sqrt(squared[it]) - 0.5f) / reach) }
        // Where the fades of two edges meet, as in the corners, there would be a crease.
        val radius = (reach / 5).roundToInt()
        val soft = if (radius < 1) exact else BoxBlur.apply(BoxBlur.apply(exact, w, h, radius), w, h, radius)
        // Softening also lowers the center when everything fades, and that is the part that must stay.
        val peak = soft.max().coerceAtLeast(0.01f)
        return ByteArray(width * height) {
            val i = (it / width + 1) * w + it % width + 1
            byte(min(exact[i], soft[i] / peak))
        }
    }

    /** Transparent pixels, with a margin around the picture. Small holes inside it do not count: they are not its outline. */
    private fun outside(alpha: ByteArray, width: Int, height: Int): BooleanArray {
        val w = width + 2
        val h = height + 2
        val outside = BooleanArray(w * h) {
            val x = it % w - 1
            val y = it / w - 1
            x !in 0 until width || y !in 0 until height || (alpha[y * width + x].toInt() and 0xFF) < SOLID
        }
        val seen = BooleanArray(w * h)
        val queue = IntArray(w * h)
        val small = width * height / 150
        for (start in outside.indices) {
            if (!outside[start] || seen[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            seen[start] = true
            while (head < tail) {
                val i = queue[head++]
                val x = i % w
                if (x > 0 && outside[i - 1] && !seen[i - 1]) { seen[i - 1] = true; queue[tail++] = i - 1 }
                if (x < w - 1 && outside[i + 1] && !seen[i + 1]) { seen[i + 1] = true; queue[tail++] = i + 1 }
                if (i >= w && outside[i - w] && !seen[i - w]) { seen[i - w] = true; queue[tail++] = i - w }
                if (i < w * (h - 1) && outside[i + w] && !seen[i + w]) { seen[i + w] = true; queue[tail++] = i + w }
            }
            // The first one is always the margin, which surrounds everything.
            if (start != 0 && tail < small) for (k in 0 until tail) outside[queue[k]] = false
        }
        return outside
    }

    /** From one side of the visible part to the opposite one, in a straight line. */
    private fun towards(alpha: ByteArray, width: Int, height: Int, amount: Float, side: FadeSide): ByteArray {
        val vertical = side == FadeSide.TOP || side == FadeSide.BOTTOM
        var first = Int.MAX_VALUE
        var last = -1
        for (i in alpha.indices) if ((alpha[i].toInt() and 0xFF) >= SOLID) {
            val at = if (vertical) i / width else i % width
            first = min(first, at)
            last = max(last, at)
        }
        if (last < 0) return ByteArray(alpha.size) { -1 }
        val reach = max(1f, (last - first + 1) * amount)
        val fromEnd = side == FadeSide.BOTTOM || side == FadeSide.RIGHT
        return ByteArray(alpha.size) {
            val at = if (vertical) it / width else it % width
            byte(ease(((if (fromEnd) last - at else at - first) + 0.5f) / reach))
        }
    }
}
