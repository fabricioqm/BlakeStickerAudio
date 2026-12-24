package dev.blakestickeraudio.media

import dev.blakestickeraudio.model.CutoutOptions
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The controls of the background removal, with a made-up answer of the model. */
class CutoutTest {
    private val side = Masks.EDIT_SIDE / 4

    /** Two squares, the left one larger; around each of them there is a doubtful band, and in a corner a speck. */
    private fun certainty(x: Int, y: Int) = when {
        x in 40..139 && y in 60..199 -> 1f
        x in 180..229 && y in 100..149 -> 1f
        x in 30..149 && y in 50..209 -> 0.35f
        x in 4..6 && y in 4..6 -> 1f
        else -> 0f
    }

    private val cutout = Cutout(side, side, FloatArray(side * side) { certainty(it % side, it / side) }, null)
    private fun Mask.at(x: Int, y: Int) = alpha[y * width + x].toInt() and 0xFF
    private fun Mask.area() = alpha.count { it.toInt() and 0xFF > 127 }

    @Test fun strengthDecidesWhatHappensWithTheDoubtfulAreas() {
        val areas = listOf(0f, 0.25f, 0.5f, 0.75f, 1f).map { cutout.mask(CutoutOptions(strength = it)) }
        assertTrue(areas.zipWithNext().all { (soft, strong) -> soft.area() >= strong.area() }, areas.map { it.area() }.toString())
        assertEquals(255, areas.first().at(34, 100), "with little strength it stays")
        assertEquals(0, areas.last().at(34, 100), "with a lot it goes")
        for (mask in areas) {
            assertEquals(255, mask.at(90, 130), "what is certain always stays")
            assertEquals(0, mask.at(160, 20), "what is background always goes")
        }
    }

    @Test fun onlyMainKeepsOneSubject() {
        val all = cutout.mask()
        assertEquals(255 to 255, all.at(90, 130) to all.at(200, 120))
        val main = cutout.mask(CutoutOptions(onlyMain = true))
        assertEquals(255 to 0, main.at(90, 130) to main.at(200, 120))
    }

    @Test fun specksDisappear() = assertEquals(0, cutout.mask().at(5, 5))

    @Test fun edgeMovesTheOutlineAndSoftnessFadesIt() {
        fun width(options: CutoutOptions) = cutout.mask(options).let { mask -> (0 until 160).count { mask.at(it, 130) > 127 } }
        // The controls are measured in pixels of a mask of 1024, four times larger than this one.
        assertEquals(100, width(CutoutOptions()))
        assertEquals(96, width(CutoutOptions(edge = -8f)))
        assertEquals(104, width(CutoutOptions(edge = 8f)))
        val faded = cutout.mask(CutoutOptions(softness = 40f))
        val outline = (30..60).map { faded.at(it, 130) }
        assertEquals(outline.sorted(), outline)
        assertTrue(outline.count { it in 1..254 } in 7..12, "about ten pixels: $outline")
        assertTrue((0 until 40).all { faded.at(it, 130) == 0 }, "the background never shows")
        assertEquals(255, faded.at(90, 130))
    }

    @Test fun transparencyOfThePictureIsKept() {
        val opacity = ByteArray(side * side) { if (it % side < 90) 128.toByte() else -1 }
        val mask = Cutout(side, side, FloatArray(side * side) { certainty(it % side, it / side) }, opacity).mask()
        assertEquals(128 to 255, mask.at(80, 130) to mask.at(100, 130))
    }

    /** Subject and background as bright as each other, and an answer with much less detail than the picture. */
    @Test fun outlineFollowsTheColors() {
        val small = side / 8
        val pixels = IntArray(side * side) { if (it % side < 131) 0xFFB43C3C.toInt() else 0xFF3C783C.toInt() }
        val answer = FloatArray(small * small) { (1 - (it % small - 14) / 5f).coerceIn(0f, 1f) }
        val mask = Cutout.from(answer, small, pixels, side, side, radius = 16, epsilon = 2e-4, widest = 0.9f).mask()
        val edge = (0 until side).first { mask.at(it, 128) < 128 }
        assertTrue(abs(edge - 131) <= 1, "outline at $edge")
        assertTrue(mask.at(127, 128) > 230 && mask.at(134, 128) < 40, "${mask.at(127, 128)} ${mask.at(134, 128)}")
    }
}
