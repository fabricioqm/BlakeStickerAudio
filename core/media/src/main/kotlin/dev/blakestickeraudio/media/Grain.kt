package dev.blakestickeraudio.media

import kotlin.math.abs
import kotlin.math.min

/**
 * The grain that a GIF or a video adds to what does not move. It changes in every frame and nobody misses it, but once
 * compressed it makes the whole sticker shimmer and takes the space that the rest needs.
 */
internal object Grain {
    private const val BLOCK = 16

    /** Differences of a channel, out of 255, that can be grain: at one point, on average, and in the tone of a block. */
    private const val POINT = 20
    private const val AVERAGE = 2.5f
    private const val TONE = 1f

    private const val EDGE_BLOCK = 8
    private const val EDGE = 40

    /**
     * Leaves in [frame] the blocks of the [previous] one where only the grain changes. As that one is already settled, what
     * changes little by little is not lost: it is noticed as soon as it adds up.
     *
     * @param side both have [side] x [side] pixels of four bytes
     */
    fun settle(previous: IntArray, frame: IntArray, side: Int) {
        for (top in 0 until side step BLOCK) for (left in 0 until side step BLOCK) {
            val right = min(side, left + BLOCK)
            val bottom = min(side, top + BLOCK)
            if (!isGrain(previous, frame, side, left, top, right, bottom)) continue
            for (y in top until bottom) previous.copyInto(frame, y * side + left, y * side + left, y * side + right)
        }
    }

    /** The same for the outline of a subject, whose edges can be doubtful without moving. */
    fun settle(previous: Mask, mask: Mask) {
        val width = mask.width
        for (top in 0 until mask.height step EDGE_BLOCK) for (left in 0 until width step EDGE_BLOCK) {
            val right = min(width, left + EDGE_BLOCK)
            val rows = top until min(mask.height, top + EDGE_BLOCK)
            val same = rows.all { y ->
                (y * width + left until y * width + right).all { abs((mask.alpha[it].toInt() and 0xFF) - (previous.alpha[it].toInt() and 0xFF)) <= EDGE }
            }
            if (same) for (y in rows) previous.alpha.copyInto(mask.alpha, y * width + left, y * width + left, y * width + right)
        }
    }

    private fun isGrain(a: IntArray, b: IntArray, side: Int, left: Int, top: Int, right: Int, bottom: Int): Boolean {
        var total = 0
        val tone = IntArray(4)
        for (y in top until bottom) for (i in y * side + left until y * side + right) {
            if (a[i] == b[i]) continue
            for (channel in 0..3) {
                val change = (b[i] ushr channel * 8 and 0xFF) - (a[i] ushr channel * 8 and 0xFF)
                if (abs(change) > POINT) return false
                total += abs(change)
                tone[channel] += change
            }
        }
        val points = (right - left) * (bottom - top)
        return total <= AVERAGE * points * 3 && tone.all { abs(it) <= TONE * points }
    }
}
