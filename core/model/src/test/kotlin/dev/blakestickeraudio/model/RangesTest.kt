package dev.blakestickeraudio.model

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Choosing which part of a video or sound is used. */
class RangesTest {
    private fun video(durationUs: Long, id: String = "v") = MediaSource(id, SourceKind.VIDEO, "$id.mp4", "$id.mp4", durationUs = durationUs, hasAudio = true)
    private fun clip(source: MediaSource, from: Long, to: Long, id: String = "c") =
        source.partToPrepare(from, to).let { VisualClip(id, source.id, it.startUs, it.endUs, from, to) }
    private fun soundOf(clip: VisualClip, startUs: Long = 0, id: String = "a") =
        AudioClip(id, clip.sourceId, AudioOrigin.EXTRACTED, clip.inUs, clip.outUs, startUs, speed = clip.speed)
    private fun project(source: MediaSource, clips: List<VisualClip>, audio: List<AudioClip>) =
        StickerProject("p", "Prueba", ProjectMode.ANIMATED, 0, 0, sources = listOf(source), clips = clips, audio = audio)

    @Test fun anyPartOfTheVideoCanBeChosenToTheMillisecond() {
        val source = video(12_000_000)
        val chosen = clip(source, 0, 10_000_000).startingAt(3_127_000, source).endingAt(4_009_000, source)
        assertEquals(3_127_000L to 4_009_000L, chosen.inUs to chosen.outUs)
        assertEquals(TimeRange(0, 12_000_000), TimeRange(chosen.windowInUs, chosen.windowOutUs), "short videos are ready whole")
        // The ends stop at the other one and at the limits of the video.
        assertEquals(4_009_000L - StickerProject.MIN_CLIP_US, chosen.startingAt(9_000_000, source).inUs)
        assertEquals(3_127_000L + StickerProject.MIN_CLIP_US, chosen.endingAt(0, source).outUs)
        assertEquals(0, chosen.startingAt(-5, source).inUs)
        assertEquals(12_000_000, chosen.endingAt(99_000_000, source).outUs)
    }

    @Test fun aLongVideoIsPreparedOnlyWhereItIsUsed() {
        val source = video(600_000_000)
        val start = clip(source, 0, 10_000_000)
        assertEquals(TimeRange(0, 13_000_000), TimeRange(start.windowInUs, start.windowOutUs))
        assertEquals(start.windowOutUs, start.endingAt(12_500_000, source).windowOutUs, "inside what is ready nothing is prepared again")
        val far = start.endingAt(100_000_000, source)
        assertEquals(StickerProject.MAX_DURATION_US, far.outUs - far.inUs, "the other end follows when it would be too long")
        val near = far.startingAt(98_000_000, source)
        assertTrue(near.inUs == 98_000_000L && near.windowInUs <= near.inUs && near.windowOutUs >= near.outUs)
    }

    @Test fun removedFramesNeverLeaveAnEmptyClip() {
        val source = video(5_000_000)
        val cut = clip(source, 0, 5_000_000).copy(cuts = listOf(TimeRange(0, 2_000_000)))
        assertEquals(cut, cut.endingAt(1_500_000, source))
        assertEquals(2_500_000, cut.endingAt(2_500_000, source).outUs)
    }

    @Test fun theBackgroundIsMissingOnlyInWhatWasNotAnalyzed() {
        val source = video(600_000_000)
        val plain = clip(source, 20_000_000, 22_000_000)
        assertFalse(plain.lacksMasks)
        val removed = plain.copy(frameMasksFile = "m", masksInUs = 19_700_000, masksOutUs = 22_300_000)
        assertFalse(removed.startingAt(19_800_000, source).lacksMasks)
        assertTrue(removed.startingAt(19_000_000, source).lacksMasks)
        // Projects from before did not say which part: it was everything that was ready then.
        val old = plain.copy(frameMasksFile = "m")
        assertFalse(old.lacksMasks)
        assertTrue(old.endingAt(40_000_000, source).lacksMasks)
    }

    @Test fun theSoundOfAVideoFollowsIt() {
        val source = video(12_000_000)
        val clip = clip(source, 0, 10_000_000)
        val before = project(source, listOf(clip), listOf(soundOf(clip)))
        fun edited(change: (VisualClip) -> VisualClip) = before.copy(clips = before.clips.map(change)).withSoundsFollowing(before)

        val trimmed = edited { it.startingAt(3_000_000, source).endingAt(4_500_000, source) }
        assertEquals(3_000_000L to 4_500_000L, trimmed.audio.single().run { inUs to outUs })
        assertEquals(Timeline.cycleUs(trimmed), Timeline.totalUs(trimmed))
        assertEquals(2f, edited { it.copy(speed = 2f) }.audio.single().speed)
        assertEquals(before.audio, edited { it.copy(opacity = 0.5f) }.audio)
        assertTrue(before.copy(clips = emptyList()).withSoundsFollowing(before).audio.isEmpty())
    }

    @Test fun eachSoundFollowsItsOwnClip() {
        val source = video(12_000_000)
        val first = clip(source, 0, 2_000_000, "1")
        val second = clip(source, 0, 2_000_000, "2")
        val song = AudioClip("song", "other", AudioOrigin.IMPORTED, outUs = 3_000_000)
        val before = project(source, listOf(first, second), listOf(soundOf(first, 0, "a"), soundOf(second, 2_000_000, "b"), song))
        val after = before.copy(clips = listOf(first.endingAt(500_000, source), second)).withSoundsFollowing(before)
        assertEquals(listOf(0L to 500_000L, 500_000L to 2_000_000L, 0L to 3_000_000L), after.audio.map { it.startUs to it.outUs })
        val swapped = before.copy(clips = listOf(second, first.endingAt(500_000, source))).withSoundsFollowing(before)
        assertEquals(listOf(2_000_000L, 0L), swapped.audio.take(2).map { it.startUs })
        // A copy that brings its own sound does not disturb the others.
        val copy = second.copy(id = "3")
        val doubled = before.copy(clips = before.clips + copy, audio = before.audio + soundOf(copy, 4_000_000, "c")).withSoundsFollowing(before)
        assertEquals(before.audio, doubled.audio.dropLast(1))
    }

    @Test fun anInstantOfTheSourceIsFoundInTheClip() {
        val source = video(12_000_000)
        val base = clip(source, 2_000_000, 6_000_000)
        val cut = base.copy(cuts = listOf(TimeRange(3_000_000, 4_000_000)))
        for (clip in listOf(base, cut, base.copy(reversed = true), cut.copy(reversed = true), cut.copy(speed = 2f), base.copy(speed = 0.5f, reversed = true))) {
            for (time in listOf(2_000_000L, 2_700_000, 4_200_000, 5_999_999)) {
                assertTrue(abs(Timeline.sourceTimeAt(clip, Timeline.localTimeAt(clip, time)) - time) <= 2, "$time in $clip")
            }
        }
        assertEquals(4_000_000, Timeline.sourceTimeAt(cut, Timeline.localTimeAt(cut, 3_500_000)), "a removed frame gives the next one")
        assertEquals(0, Timeline.localTimeAt(base, 0))
        assertEquals(3_999_999, Timeline.localTimeAt(base, 11_000_000))
    }

    @Test fun projectsFromBeforeStillOpen() {
        val old = """{"id":"p","name":"x","mode":"ANIMATED","createdAt":1,"updatedAt":1,"editor":{"pixelsPerSecond":96.0},
            "clips":[{"id":"c","sourceId":"s","windowOutUs":5,"outUs":5,"frameMasksFile":"m"}]}"""
        val clip = ProjectJson.decodeFromString(StickerProject.serializer(), old).clips.single()
        assertNull(clip.masksInUs)
        assertEquals(0.7f, clip.cutout.strength)
    }

    // ---- What the bar shows ----------------------------------------------------------------------------------------

    @Test fun enlargingKeepsTheHandleUnderTheFinger() {
        val duration = 12_335_000L
        val whole = RangeWindow.whole(duration)
        val span = RangeWindow.zoomSpan(duration)
        for (time in listOf(0L, 40_000, 3_000_000, 8_554_000, 12_300_000, duration)) {
            val fraction = whole.fractionOf(time)
            for (step in 0..10) {
                val window = RangeWindow.around(time, fraction, RangeWindow.spanBetween(whole.spanUs, span, step / 10f), duration)
                assertEquals(fraction, window.fractionOf(time), 0.0005f)
                assertTrue(window.startUs >= 0 && window.endUs <= duration + 1)
            }
        }
    }

    @Test fun theSameMovementIsFinerWhenEnlarged() {
        val duration = 130_000_000L
        val whole = RangeWindow.whole(duration)
        val zoomed = RangeWindow.around(92_000_000, whole.fractionOf(92_000_000), RangeWindow.zoomSpan(duration), duration)
        val at = zoomed.fractionOf(92_000_000)
        assertEquals(1_300L, (whole.timeAt(at + 0.01f) - 92_000_000) / 1000)
        assertEquals(20L, (zoomed.timeAt(at + 0.01f) - 92_000_000 + 500) / 1000)
        assertEquals(500_000.0, RangeWindow.zoomSpan(1_000_000), "a short video is still enlarged")
    }

    @Test fun onlyPushingAgainstAnEndMovesTheBar() {
        val window = RangeWindow(5e6, 2e6)
        assertEquals(0.0, window.panned(-9e6, 12_000_000).startUs)
        assertEquals(10e6, window.panned(90e6, 12_000_000).startUs)
        assertTrue(RangeWindow.edgeSpeed(0.01f, grabbedAt = 0.5f) < 0 && RangeWindow.edgeSpeed(0.99f, grabbedAt = 0.5f) > 0)
        // Resting where it was grabbed never moves it, not even at the very ends.
        for (at in listOf(0f, 0.02f, 0.5f, 0.95f, 1f)) assertEquals(0f, RangeWindow.edgeSpeed(at, grabbedAt = at))
    }

    @Test fun rulerMarksAreRoundTimesInsideTheWindow() {
        fun labels(window: RangeWindow, duration: Long) = rulerMarks(window, duration, 5).filter { it.labelled }.map { it.timeUs / 1000 }
        assertEquals(listOf(0L, 30_000, 60_000, 90_000, 120_000), labels(RangeWindow.whole(130_000_000), 130_000_000))
        assertEquals(listOf(8_000L, 8_500, 9_000, 9_500), labels(RangeWindow(7.6e6, 2e6), 12_335_000))
        assertTrue(rulerMarks(RangeWindow.whole(20_000_000_000), 20_000_000_000, 5).size < 40)
    }

    @Test fun picturesAreAskedFromTheMiddleOutwards() {
        val window = RangeWindow(1e6, 2e6)
        val known = mutableSetOf<Int>()
        val order = generateSequence { RangeWindow.nextDetail(window, 250_000.0, known)?.also { known += it } }.toList()
        assertEquals((4..11).toList(), order.sorted())
        assertEquals(order, order.sortedBy { abs(it - 7.5) })
    }
}
