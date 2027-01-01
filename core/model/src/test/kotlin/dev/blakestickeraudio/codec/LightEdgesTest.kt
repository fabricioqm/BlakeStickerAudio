package dev.blakestickeraudio.codec

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LightEdgesTest {
    private val side = 64

    /** A disc of one color with a soft edge, premultiplied. */
    private fun disc(red: Int, green: Int, blue: Int) = IntArray(side * side) {
        val distance = hypot(it % side - 31.3, it / side - 30.8)
        val alpha = ((24.0 - distance) * 90).coerceIn(0.0, 255.0).toInt()
        alpha shl 24 or (blue * alpha / 255 shl 16) or (green * alpha / 255 shl 8) or (red * alpha / 255)
    }

    @Test fun whatIsSolidOrEmptyDoesNotChange() {
        val before = disc(200, 120, 40)
        val after = before.copyOf().also { LightEdges.apply(it, side) }
        for (y in 0 until side step 2) for (x in 0 until side step 2) {
            val block = listOf(y * side + x, y * side + x + 1, (y + 1) * side + x, (y + 1) * side + x + 1)
            if (block.map { before[it] ushr 24 }.distinct().size == 1) for (i in block) assertEquals(before[i], after[i])
            else assertEquals(1, block.map { after[it] }.distinct().size)
        }
        assertContentEquals(after, after.copyOf().also { LightEdges.apply(it, side) }, "a second time nothing is left to do")
    }

    @Test fun theOutlineKeepsItsPlaceAndItsColor() {
        val before = disc(200, 120, 40)
        val after = before.copyOf().also { LightEdges.apply(it, side) }
        fun covered(pixels: IntArray) = pixels.sumOf { it ushr 24 } / 255.0
        assertTrue(abs(covered(before) - covered(after)) < covered(before) * 0.005)
        for (pixel in after) {
            val alpha = pixel ushr 24
            assertEquals(0, alpha % 17)
            if (alpha < 60) continue
            // A dark or light ring around the subject would show on the chat.
            listOf(200, 120, 40).forEachIndexed { channel, wanted -> assertTrue(abs((pixel ushr channel * 8 and 0xFF) * 255 / alpha - wanted) <= 8) }
        }
    }

    @Test fun colorsNeverExceedTheirTransparency() {
        val random = java.util.Random(4)
        val pixels = IntArray(side * side) {
            val alpha = random.nextInt(256)
            alpha shl 24 or (random.nextInt(alpha + 1) shl 16) or (random.nextInt(alpha + 1) shl 8) or random.nextInt(alpha + 1)
        }
        LightEdges.apply(pixels, side)
        for (pixel in pixels) for (shift in 0..16 step 8) assertTrue((pixel ushr shift and 0xFF) <= pixel ushr 24)
    }
}
