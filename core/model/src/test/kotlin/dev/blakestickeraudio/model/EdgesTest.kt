package dev.blakestickeraudio.model

import dev.blakestickeraudio.codec.EdgeFade
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Fading and border of pictures. */
class EdgesTest {
    private val side = 100
    private fun picture(solid: (Int, Int) -> Boolean) = ByteArray(side * side) { if (solid(it % side, it / side)) -1 else 0 }
    private fun fade(alpha: ByteArray, amount: Float, towards: FadeSide = FadeSide.ALL) = EdgeFade.mask(alpha, side, side, FadeSpec(amount, towards))
    private fun ByteArray.at(x: Int, y: Int) = this[y * side + x].toInt() and 0xFF

    @Test fun withoutFadeNothingChanges() = assertTrue(fade(picture { x, _ -> x < 50 }, 0f).all { it.toInt() == -1 })

    @Test fun aWholePictureFadesFromItsFourEdges() {
        val mask = fade(picture { _, _ -> true }, 0.5f)
        for ((x, y) in listOf(0 to 50, 99 to 50, 50 to 0, 50 to 99)) assertTrue(mask.at(x, y) < 5, "$x,$y: ${mask.at(x, y)}")
        assertEquals(255, mask.at(50, 50))
        val line = (0..50).map { mask.at(it, 50) }
        assertEquals(line.sorted(), line, "it grows inwards without steps back")
        assertTrue(line.zipWithNext().all { (a, b) -> b - a < 20 }, "and without jumps: $line")
    }

    @Test fun theCenterStaysHoweverMuchItFades() {
        for (amount in listOf(0.2f, 0.6f, 1f)) {
            assertTrue(fade(picture { _, _ -> true }, amount).at(50, 50) > 245, "$amount")
            assertTrue(fade(picture { x, y -> hypot(x - 50.0, y - 50.0) < 30 }, amount).at(50, 50) > 245, "$amount, cut out")
        }
    }

    @Test fun aCutOutFadesFollowingItsShape() {
        val mask = fade(picture { x, y -> hypot(x - 50.0, y - 50.0) < 40 }, 0.6f)
        val around = listOf(mask.at(50, 22), mask.at(50, 78), mask.at(22, 50), mask.at(78, 50), mask.at(30, 30), mask.at(70, 70))
        assertTrue(around.max() - around.min() < 12, "same distance to the outline, same opacity: $around")
        assertEquals(255, mask.at(50, 50))
    }

    @Test fun smallHolesAreNotEdges() {
        val mask = fade(picture { x, y -> !(x in 50..53 && y in 50..53) }, 0.8f)
        assertTrue(mask.at(47, 47) > 240, "${mask.at(47, 47)}")
    }

    @Test fun oneSideFadesAloneAndMeasuredOnWhatIsSeen() {
        val lower = picture { _, y -> y >= 40 }
        val top = fade(lower, 0.5f, FadeSide.TOP)
        assertTrue(top.at(0, 40) < 5 && top.at(99, 40) < 5)
        assertEquals(255, top.at(0, 75))
        assertTrue(top.at(0, 55) in 100..155, "half way: ${top.at(0, 55)}")
        assertEquals(255, fade(lower, 0.5f, FadeSide.BOTTOM).at(50, 45))
        assertTrue(fade(lower, 0.5f, FadeSide.BOTTOM).at(50, 99) < 5)
        assertTrue(fade(lower, 1f, FadeSide.LEFT).at(1, 80) < 5 && fade(lower, 1f, FadeSide.RIGHT).at(98, 80) < 5)
    }

    @Test fun theBorderFitsAroundPicturesThatFillTheCanvas() {
        fun clip(id: String, transform: Transform) = VisualClip(id = id, sourceId = "s", windowOutUs = 1, outUs = 1, transform = transform)
        val moved = Transform(cx = 0.3f, scale = 0.6f)
        val project = StickerProject("p", "Prueba", ProjectMode.STATIC, 0, 0, clips = listOf(clip("a", Transform()), clip("b", moved)))

        val thin = project.withOutline(OutlineSpec(enabled = true, width = 10f))
        val free = (1 - thin.clips[0].transform.scale) * 512 / 2
        assertTrue(free >= 10f, "free space on each side: $free")
        assertEquals(moved, thin.clips[1].transform, "what the user placed is not touched")

        val thick = thin.withOutline(thin.outline.copy(width = 30f))
        assertTrue((1 - thick.clips[0].transform.scale) * 512 / 2 >= 30f)
        assertEquals(project.clips, thick.withOutline(thick.outline.copy(enabled = false)).clips, "without the border it returns to its size")
    }

    @Test fun projectsFromBeforeOpenWithoutFade() {
        val old = """{"id":"p","name":"x","mode":"STATIC","createdAt":1,"updatedAt":1,"clips":[{"id":"c","sourceId":"s","windowOutUs":5,"outUs":5}]}"""
        val project = ProjectJson.decodeFromString(StickerProject.serializer(), old)
        assertEquals(FadeSpec(), project.clips.single().fade)
        assertEquals(null, project.packId)
    }
}
