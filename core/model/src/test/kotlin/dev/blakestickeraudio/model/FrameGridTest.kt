package dev.blakestickeraudio.model

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Animations keep their own rhythm when they become a sticker. */
class FrameGridTest {
    private fun animation(frames: Int, stepUs: Long) = MediaSource("g", SourceKind.ANIMATION, "g.gif", "g", durationUs = frames * stepUs)
    private fun clip(source: MediaSource) = VisualClip(id = "c", sourceId = source.id, windowOutUs = source.durationUs, outUs = source.durationUs)
    private fun project(source: MediaSource, clip: VisualClip = clip(source), fps: Int = 15) =
        StickerProject("p", "P", ProjectMode.ANIMATED, 0, 0, sources = listOf(source), clips = listOf(clip), fps = fps)

    private fun grid(project: StickerProject, stepUs: Long, frames: Int) =
        FrameGrid.of(project) { clip -> if (project.source(clip.sourceId)?.kind == SourceKind.ANIMATION) LongArray(frames) { it * stepUs } else null }

    @Test fun `every frame of a GIF is shown for as long as in the GIF`() {
        for ((step, fps) in listOf(50_000L to 15, 50_000L to 20, 100_000L to 15, 70_000L to 15, 40_000L to 25)) {
            val grid = grid(project(animation(7, step), fps = fps), step, 7)
            assertContentEquals(LongArray(7) { it * step }, grid.timesUs, "every $step at $fps")
            assertTrue(grid.followsAnimation)
        }
    }

    @Test fun `a quicker GIF loses frames evenly`() {
        val quick = grid(project(animation(100, 20_000), fps = 33), 20_000, 100)
        assertEquals(setOf(40_000L), quick.timesUs.toList().zipWithNext { a, b -> b - a }.toSet())
        val slower = grid(project(animation(40, 50_000), fps = 8), 50_000, 40)
        assertEquals(setOf(100_000L), slower.timesUs.toList().zipWithNext { a, b -> b - a }.toSet())
    }

    @Test fun `each instant shows the frame that starts in it`() {
        val source = animation(9, 70_000)
        val whole = clip(source)
        val clips = listOf(
            whole, whole.copy(reversed = true), whole.copy(speed = 1.3f), whole.copy(speed = 0.7f, reversed = true),
            whole.copy(inUs = 100_000, outUs = 490_000), whole.copy(cuts = listOf(TimeRange(140_000, 280_000))),
        )
        for (clip in clips) for (loop in LoopMode.entries) {
            val project = project(source, clip, fps = 30).copy(loop = loop)
            val grid = grid(project, 70_000, 9)
            fun frame(timeUs: Long) = Timeline.locate(project, timeUs)!!.sourceUs / 70_000
            assertEquals(0, grid.timesUs.first())
            assertEquals(grid.timesUs.distinct().sorted(), grid.timesUs.toList())
            // Between two of them the picture never changes.
            for (t in 0 until grid.cycleUs step 1_000) assertEquals(frame(t), frame(grid.at(t)), "$clip $loop at $t")
        }
    }

    @Test fun `a frame that is hardly seen does not take the place of the next one`() {
        // Cut 10 ms after the last frame starts: going back, that one lasts 20 ms and the next one 70.
        val clip = clip(animation(9, 70_000)).copy(outUs = 500_000)
        val grid = grid(project(animation(9, 70_000), clip).copy(loop = LoopMode.PING_PONG), 70_000, 9)
        assertTrue(510_000L in grid.timesUs && 490_000L !in grid.timesUs, grid.timesUs.toList().toString())
    }

    @Test fun `what moves on top is drawn often enough`() {
        val source = animation(5, 100_000)
        val text = TextLayer("t", "Hola", motion = Motion.PULSE)
        val grid = grid(project(source).copy(layers = listOf(text)), 100_000, 5)
        assertEquals(setOf(50_000L), grid.timesUs.toList().zipWithNext { a, b -> b - a }.toSet())
        val video = MediaSource("v", SourceKind.VIDEO, "v.mp4", "v", durationUs = 2_000_000)
        val even = grid(project(video), 0, 0)
        assertEquals(30, even.timesUs.size)
        assertFalse(even.followsAnimation)
        assertContentEquals(Timeline.frameTimes(2_000_000, 15), even.timesUs)
    }

    @Test fun `pictures need one frame each, and an empty project one`() {
        val picture = MediaSource("i", SourceKind.IMAGE, "i.png", "i")
        val clips = List(3) { VisualClip(id = "$it", sourceId = "i", windowOutUs = 500_000, outUs = 500_000) }
        assertContentEquals(longArrayOf(0, 500_000, 1_000_000), grid(project(picture).copy(clips = clips), 0, 0).timesUs)
        assertContentEquals(longArrayOf(0), grid(project(picture).copy(clips = emptyList()), 0, 0).timesUs)
    }

    @Test fun `positions go on after each cycle`() {
        val grid = grid(project(animation(4, 100_000)), 100_000, 4)
        assertEquals(listOf(0L, 0L, 1L, 3L, 4L, 5L), listOf(0L, 99_999L, 100_000L, 399_999L, 400_000L, 510_000L).map(grid::positionAt))
        assertEquals(500_000L, grid.at(510_000))
    }

    @Test fun `a lower rate keeps the animation even`() {
        val times = LongArray(40) { it * 50_000L }
        for ((rate, every) in listOf(15 to 2, 12 to 2, 10 to 2, 8 to 3, 6 to 4)) {
            assertEquals((0 until 40 step every).toList(), Timeline.everyFew(times, 2_000_000, rate), "at $rate")
        }
        assertEquals(listOf(0), Timeline.everyFew(longArrayOf(0), 350_000, 15))
    }
}
