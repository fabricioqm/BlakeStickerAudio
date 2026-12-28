package dev.blakestickeraudio.media

import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What does not move in an animation must not tremble, and what moves must not leave a trail. */
class SteadyFramesTest {
    private val side = 320
    private val texture = Random(7).let { random -> IntArray(side * side / 64) { 60 + random.nextInt(130) } }
    private fun gray(value: Int) = value.coerceIn(0, 255) * 0x10101 or (0xFF shl 24)

    /** A textured wall, whose grain changes in every frame like that of a GIF. */
    private fun wall(x: Int, y: Int, grain: Random) = texture[y / 8 * (side / 8) + x / 8] + grain.nextInt(5) - 2

    private fun settled(pictures: List<IntArray>, answers: List<FloatArray?>): List<FloatArray> {
        val steady = SteadyAnswers(side)
        pictures.zip(answers) { picture, answer -> steady.add(picture, answer) }
        steady.settle(loops = true)
        return List(steady.size, steady::answer)
    }

    private fun jumps(answers: List<FloatArray>) = answers.indices.maxOf { k ->
        val next = answers[(k + 1) % answers.size]
        answers[k].indices.count { abs(answers[k][it] - next[it]) > 0.2f }
    }

    @Test fun aSubjectThatDoesNotMoveKeepsItsOutline() {
        val grain = Random(1)
        val pictures = List(8) { IntArray(side * side) { gray(wall(it % side, it / side, grain)) } }
        // A shoulder that the model sees in some frames and not in others, and one frame where it sees nothing at all.
        val answers = List(8) { k ->
            if (k == 5) null else FloatArray(side * side) { i -> if (i % side in 100..199 || (k % 2 == 0 && i % side in 200..239 && i / side > 200)) 1f else 0f }
        }
        val before = jumps(answers.map { it ?: FloatArray(side * side) })
        val after = settled(pictures, answers)
        assertTrue(before > 4_000)
        assertEquals(0, jumps(after), "the outline still trembles")
        assertTrue(after.all { it[100 * side + 150] > 0.7f && it[100 * side + 20] < 0.05f }, "what is certain stays as it was")
    }

    @Test fun aSubjectThatMovesTakesItsOutlineWithIt() {
        val own = Random(3).let { random -> IntArray(100) { 10 + random.nextInt(230) } }
        val grain = Random(2)
        fun left(k: Int) = 60 + 10 * k
        fun inside(i: Int, k: Int) = i % side in left(k) until left(k) + 80 && i / side in 100 until 180
        val pictures = List(12) { k -> IntArray(side * side) { i -> if (inside(i, k)) gray(own[(i / side - 100) / 8 * 10 + (i % side - left(k)) / 8]) else gray(wall(i % side, i / side, grain)) } }
        // In a third of the frames the model misses half of it.
        val answers = List(12) { k -> FloatArray(side * side) { i -> if (inside(i, k) && !(k % 3 == 1 && i / side >= 140)) 1f else 0f } }
        val after = settled(pictures, answers)
        for (k in 1 until 11) {
            val missed = (0 until side * side).count { inside(it, k) && after[k][it] < 0.5f }
            val extra = (0 until side * side).count { !inside(it, k) && after[k][it] > 0.5f }
            assertTrue(missed < if (k % 3 == 1) 1600 else 640, "frame $k: $missed of the 6400 points of the subject are missing")
            assertTrue(extra < 640, "frame $k: $extra points of the background are left")
        }
    }

    /** A white sweater over the snow: everything looks the same, so it cannot be taken from the frame before. */
    @Test fun whatLooksTheSameLeavesNoTrail() {
        val grain = Random(4)
        fun left(k: Int) = 40 + 14 * k
        fun inside(i: Int, k: Int) = i % side in left(k) until left(k) + 110 && i / side in 90 until 230
        fun edge(i: Int, k: Int) = inside(i, k) && (i % side - left(k) !in 6..103 || i / side !in 96..223)
        val pictures = List(10) { k -> IntArray(side * side) { i -> gray((if (edge(i, k)) 150 else 235) + grain.nextInt(5)) } }
        val answers = List(10) { k -> FloatArray(side * side) { i -> if (inside(i, k)) 1f else 0f } }
        val after = settled(pictures, answers)
        for (k in 1 until 9) {
            val trail = (0 until side * side).count { !inside(it, k) && after[k][it] > 0.5f }
            // It advances 14 points each time: a trail would have 1960. The edge itself is fitted afterwards to the picture.
            assertTrue(trail < 600, "frame $k leaves a trail of $trail points")
        }
    }

    @Test fun grainIsHeldAndChangesAreNot() {
        val random = Random(5)
        val first = IntArray(64 * 64) { gray(120 + random.nextInt(5)) }
        val grain = IntArray(64 * 64) { gray(120 + random.nextInt(5)) }
        Grain.settle(first, grain, 64)
        assertContentEquals(first, grain)

        // Something small that appears is seen whole, and only its block changes.
        val dot = IntArray(64 * 64) { i -> if (i % 64 in 20..22 && i / 64 in 20..22) gray(200) else gray(120 + random.nextInt(5)) }
        val seen = dot.copyOf()
        Grain.settle(first, seen, 64)
        assertEquals(dot[21 * 64 + 21], seen[21 * 64 + 21])
        assertEquals(dot[17 * 64 + 17], seen[17 * 64 + 17])
        assertEquals(first[40 * 64 + 40], seen[40 * 64 + 40])

        // Something that gets lighter very slowly never stays behind.
        var shown = IntArray(64 * 64) { gray(50) }
        for (tone in 50..150) {
            val next = IntArray(64 * 64) { gray(tone) }
            Grain.settle(shown, next, 64)
            assertTrue(abs((next[0] and 0xFF) - tone) <= 2, "at $tone it shows ${next[0] and 0xFF}")
            shown = next
        }
    }

    @Test fun masksThatHardlyChangeStayTheSame() {
        val random = Random(6)
        fun mask(edge: Int) = Mask(64, 64, ByteArray(64 * 64) { i -> (if (i % 64 < edge) 200 + random.nextInt(20) else 0).toByte() })
        val first = mask(30)
        val same = mask(30)
        Grain.settle(first, same)
        assertContentEquals(first.alpha, same.alpha)
        val moved = mask(33)
        val expected = moved.alpha.copyOf()
        Grain.settle(first, moved)
        assertEquals(expected[32], moved.alpha[32], "where the outline moved, the new one is used")
        assertEquals(first.alpha[3], moved.alpha[3])
    }
}
