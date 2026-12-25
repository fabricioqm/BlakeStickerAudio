package dev.blakestickeraudio.model

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TimelineTest {
    private fun clip(id: String = "c", inUs: Long = 0, outUs: Long = 1_000_000) =
        VisualClip(id = id, sourceId = "s", windowOutUs = outUs, inUs = inUs, outUs = outUs)

    private fun project(vararg clips: VisualClip) = StickerProject(
        id = "p", name = "P", mode = ProjectMode.ANIMATED, createdAt = 0, updatedAt = 0,
        sources = listOf(MediaSource("s", SourceKind.VIDEO, "s.mp4", "s")), clips = clips.toList(),
    )

    @Test fun `cuts and speed change the length`() {
        val cut = clip().copy(cuts = listOf(TimeRange(200_000, 400_000)))
        assertEquals(800_000, Timeline.lengthUs(cut))
        assertEquals(400_000, Timeline.lengthUs(cut.copy(speed = 2f)))
    }

    @Test fun `playback jumps over removed frames`() {
        val cut = clip().copy(cuts = listOf(TimeRange(200_000, 400_000)))
        assertEquals(199_999, Timeline.sourceTimeAt(cut, 199_999))
        assertEquals(400_000, Timeline.sourceTimeAt(cut, 200_000))
        assertEquals(999_999, Timeline.sourceTimeAt(cut, 5_000_000))
    }

    @Test fun `reversed clips start at the end`() {
        val reversed = clip().copy(reversed = true)
        assertEquals(999_999, Timeline.sourceTimeAt(reversed, 0))
        assertEquals(0, Timeline.sourceTimeAt(reversed, 999_999))
    }

    @Test fun `touching cuts merge and can be restored`() {
        var cuts = Timeline.addCut(emptyList(), TimeRange(100, 200))
        cuts = Timeline.addCut(cuts, TimeRange(300, 400))
        cuts = Timeline.addCut(cuts, TimeRange(200, 300))
        assertEquals(listOf(TimeRange(100, 400)), cuts)
        assertEquals(listOf(TimeRange(100, 200), TimeRange(300, 400)), Timeline.removeCut(cuts, TimeRange(200, 300)))
        assertEquals(listOf(TimeRange(200, 400)), Timeline.removeCut(cuts, TimeRange(100, 200)))
        assertTrue(Timeline.isCut(cuts, 100))
        assertFalse(Timeline.isCut(cuts, 400))
    }

    @Test fun `a cut at the edges of the clip`() {
        assertEquals(500_000, Timeline.contentUs(clip().copy(cuts = listOf(TimeRange(0, 500_000)))))
        assertEquals(500_000, Timeline.contentUs(clip().copy(cuts = listOf(TimeRange(500_000, 2_000_000)))))
        assertEquals(0, Timeline.contentUs(clip().copy(cuts = listOf(TimeRange(0, 1_000_000)))))
    }

    @Test fun `the track moves from clip to clip and loops`() {
        val p = project(clip("a"), clip("b", outUs = 500_000))
        assertEquals("a", Timeline.locate(p, 999_999)?.clip?.id)
        assertEquals("b", Timeline.locate(p, 1_000_000)?.clip?.id)
        assertEquals("a", Timeline.locate(p, 1_500_000)?.clip?.id)
        assertEquals(1_000_000, Timeline.clipStartUs(p, "b"))
    }

    @Test fun `ping pong comes back without repeating a jump`() {
        val p = project(clip("a")).copy(loop = LoopMode.PING_PONG)
        assertEquals(2_000_000, Timeline.cycleUs(p))
        assertEquals(999_999, Timeline.locate(p, 1_000_000)?.sourceUs)
        assertEquals(0, Timeline.locate(p, 1_999_999)?.sourceUs)
        assertEquals(0, Timeline.locate(p, 2_000_000)?.sourceUs)
    }

    @Test fun `the animation repeats to cover a longer sound`() {
        val audio = AudioClip("x", "s", AudioOrigin.IMPORTED, outUs = 3_000_000, startUs = 500_000)
        val p = project(clip()).copy(audio = listOf(audio))
        assertEquals(3_500_000, Timeline.totalUs(p))
        assertEquals(1_000_000, Timeline.cycleUs(p))
        assertEquals(1_000_000, Timeline.totalUs(p.copy(loopToAudio = false)))
        assertEquals(1_000_000, Timeline.totalUs(p.copy(audio = listOf(audio.copy(muted = true)))))
    }

    @Test fun `export frame times`() {
        assertEquals(15, Timeline.frameTimes(1_000_000, 15).size)
        assertEquals(1, Timeline.frameTimes(1_000, 15).size)
        assertEquals(150, Timeline.frameTimes(10_000_000, 15).size)
    }

    @Test fun `motions rest at the start of every cycle`() {
        for (motion in Motion.entries) {
            val start = MotionFrame.at(motion, 0, 1_234_567)
            val next = MotionFrame.at(motion, 1_234_567, 1_234_567)
            assertEquals(start.dx, next.dx, 0.01f)
            assertEquals(start.scale, next.scale, 0.01f)
            assertEquals(1f, start.alpha)
            assertEquals(0f, start.dy, 0.01f)
        }
    }

    @Test fun `projects survive being saved`() {
        val p = project(clip()).copy(
            layers = listOf(
                TextLayer("t", "¡Hola! 😺"), ShapeLayer("s", ShapeKind.HEART), ImageLayer("i", "s"),
                DrawingLayer("d", listOf(StrokePath(listOf(1f, 2f), -1, 4f))),
            ),
            audio = listOf(AudioClip("x", "s", AudioOrigin.RECORDED, outUs = 5)),
            editor = EditorState(playheadUs = 77, selectedId = "t"),
        )
        val text = ProjectJson.encodeToString(StickerProject.serializer(), p)
        assertEquals(p, ProjectJson.decodeFromString(StickerProject.serializer(), text))
    }
}

class SteadyProgressTest {
    @Test fun `stages go on from the previous one and never go back`() {
        val seen = ArrayList<Float>()
        val progress = SteadyProgress { seen += it }
        val first = progress.stage(0.5f)
        first(0.5f)
        first(1f)
        first(0.2f)
        val second = progress.stage(1f)
        second(0f)
        second(SteadyProgress.UNKNOWN)
        second(0.5f)
        second(7f)
        assertEquals(listOf(0.25f, 0.5f, 0.5f, 0.5f, -1f, 0.75f, 1f), seen)
    }

    @Test fun `a lower frame rate reuses the frames already drawn`() {
        assertEquals(listOf(0, 2, 4, 6), Timeline.framesAt(8, 30, 15))
        assertEquals(listOf(0, 3, 5, 8), Timeline.framesAt(10, 30, 12))
        assertEquals(listOf(0), Timeline.framesAt(1, 30, 6))
        for (rate in listOf(15, 12, 10, 8, 6)) {
            val times = Timeline.frameTimes(10_000_000, 24)
            val kept = Timeline.framesAt(times.size, 24, rate)
            assertEquals(rate * 10, kept.size)
            assertEquals(kept.distinct().sorted(), kept)
            // Never further from its instant than half a frame.
            kept.forEachIndexed { index, frame -> assertTrue(kotlin.math.abs(times[frame] - index * 1_000_000L / rate) <= 1_000_000L / 24 / 2 + 1) }
        }
    }
}

class WhatsAppRulesTest {
    @Test fun `packs are split by type and size`() {
        val parts = WhatsAppRules.split((1..36).toList()) { it > 32 }
        assertEquals(listOf(29, 3, 4), parts.map { it.stickers.size })
        assertEquals(listOf("s1", "s2", "a1"), parts.map { it.key })
        assertTrue(parts.all { it.isReady })
        assertEquals((1..36).toList(), parts.flatMap { it.stickers })
        assertEquals(1, WhatsAppRules.split(listOf(1, 2)) { false }.single().missing)
    }

    @Test fun `sound support depends on the version`() {
        assertTrue(WhatsAppRules.supportsSounds("2.26.48.10"))
        assertTrue(WhatsAppRules.supportsSounds("2.26.49"))
        assertTrue(WhatsAppRules.supportsSounds("2.27.1.4"))
        assertFalse(WhatsAppRules.supportsSounds("2.26.48.9"))
        assertFalse(WhatsAppRules.supportsSounds("2.25.99.99"))
    }

    @Test fun `invalid stickers are reported`() {
        val good = WhatsAppRules.StickerFacts(true, 512, 512, 400_000, 9_000, 66, 40_000, 9_000)
        assertEquals(emptyList(), WhatsAppRules.check(good))
        assertEquals(
            listOf(WhatsAppRules.Problem.TOO_HEAVY, WhatsAppRules.Problem.TOO_LONG, WhatsAppRules.Problem.SOUND_TOO_LONG),
            WhatsAppRules.check(good.copy(sizeBytes = 600_000, durationMs = 10_001, soundMs = 10_001)),
        )
        assertEquals(
            listOf(WhatsAppRules.Problem.TOO_HEAVY),
            WhatsAppRules.check(WhatsAppRules.StickerFacts(false, 512, 512, 102_401)),
        )
    }
}
