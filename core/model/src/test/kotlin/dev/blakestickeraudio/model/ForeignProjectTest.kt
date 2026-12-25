package dev.blakestickeraudio.model

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ForeignProjectTest {
    private val video = MediaSource("v", SourceKind.VIDEO, "v.mp4", "fiesta.mp4", "video/mp4", 1920, 1080, 90_000_000, true, 5_000_000)
    private val photo = MediaSource("f", SourceKind.IMAGE, "f.jpg", "foto.jpg", "image/jpeg", 4000, 3000)
    private val song = MediaSource("a", SourceKind.AUDIO, "a.mp3", "canción.mp3", "audio/mpeg", durationUs = 200_000_000, hasAudio = true)

    /** With the most extreme values that the editor allows. */
    private val project = StickerProject(
        "p", "Fiesta 🎉 de Ana", ProjectMode.ANIMATED, 1, 2, sources = listOf(video, photo, song),
        clips = listOf(
            VisualClip(
                "c1", "v", 7_000_000, 73_000_000, 10_000_000, 70_000_000, speed = 4f, cuts = listOf(TimeRange(11_000_000, 12_000_000), TimeRange(20_000_000, 21_000_000)),
                transform = Transform(-0.5f, 1.5f, 4f, -180f), crop = CropSpec(0f, 0.5f, 0.05f, 1f, CropShape.CIRCLE), adjust = ColorAdjust(-1f, 1f, 1f),
                opacity = 0.05f, frameMasksFile = "m1.bsf", masksInUs = 0, masksOutUs = 90_000_000, cutout = CutoutOptions(1f, -10f, 40f, true), fade = FadeSpec(1f, FadeSide.TOP),
            ),
            VisualClip("c2", "f", windowOutUs = 3_000_000, outUs = 3_000_000, speed = 0.25f, maskFile = "m2.png"),
        ),
        layers = listOf(
            TextLayer("t", "Hola\nAna", size = 200f, strokeWidth = 24f, endUs = 9_000_000),
            ImageLayer("i", "f", maskFile = "m3.png", startUs = 500_000),
            ShapeLayer("s", ShapeKind.STAR, strokeWidth = 30f),
            DrawingLayer("d", listOf(StrokePath(listOf(1f, 2f, 3f, 4f), 7, 70f))),
        ),
        audio = listOf(AudioClip("m", "a", AudioOrigin.IMPORTED, 100_000_000, 160_000_000, 1_000_000, 2f, speed = 0.25f, fadeInUs = 5_000_000, fadeOutUs = 5_000_000)),
        outline = OutlineSpec(true, 40f), fps = 30, export = ExportSettings(quality = 100, videoSize = 1080), editor = EditorState(60_000_000, "t"),
    )

    @Test fun `what the app makes does not change`() = assertEquals(project, project.checked())

    @Test fun `names that lead to other places are rejected`() {
        val clip = project.clips[0]
        val image = project.layers[1] as ImageLayer
        for (bad in listOf("../x.mp4", "a/b.mp4", "a\\b.mp4", "..", "", ".bsf", "x", "a.mp4\u0000.txt", "x".repeat(300) + ".mp4")) {
            val hostile = listOf(
                project.copy(sources = project.sources + photo.copy(id = "z", fileName = bad)),
                project.copy(clips = listOf(clip.copy(frameMasksFile = bad))),
                project.copy(clips = listOf(clip.copy(maskFile = bad))),
                project.copy(layers = listOf(image.copy(maskFile = bad))),
            )
            for (p in hostile) assertFailsWith<IllegalArgumentException>("\"$bad\"") { p.checked() }
        }
        for (bad in listOf("../../x", "a/b", "", "a.b")) {
            assertFailsWith<IllegalArgumentException>("\"$bad\"") { project.copy(sources = listOf(photo.copy(id = bad)), clips = emptyList(), audio = emptyList(), layers = emptyList()).checked() }
        }
    }

    @Test fun `only pictures can be used as such`() {
        val image = project.layers[1] as ImageLayer
        for (source in listOf("v", "a")) assertFailsWith<IllegalArgumentException> { project.copy(layers = listOf(image.copy(sourceId = source))).checked() }
    }

    @Test fun `repeated and endless lists are rejected`() {
        assertFailsWith<IllegalArgumentException> { project.copy(sources = project.sources + photo).checked() }
        assertFailsWith<IllegalArgumentException> { project.copy(layers = project.layers + TextLayer("c1", "x")).checked() }
        assertFailsWith<IllegalArgumentException> { project.copy(layers = List(5_000) { TextLayer("t$it", "x") }).checked() }
        assertFailsWith<IllegalArgumentException> { project.copy(layers = listOf(DrawingLayer("d", listOf(StrokePath(List(1_000_001) { 0f }, 0, 1f))))).checked() }
    }

    @Test fun `absurd values become possible ones`() {
        val huge = Long.MAX_VALUE
        for (value in listOf(huge, Long.MIN_VALUE, -1L, 0L, 90_000_000L)) for (number in listOf(Float.MAX_VALUE, -Float.MAX_VALUE, 0f)) {
            val edges = CropSpec(number, number, -number, 0f)
            val p = project.copy(
                name = "\u202Egpj.exe\n", sources = listOf(video.copy(durationUs = value, width = Int.MIN_VALUE), song.copy(durationUs = value)),
                clips = listOf(
                    VisualClip("c", "v", value, huge, value, huge, number, cuts = listOf(TimeRange(value, huge), TimeRange(huge, value)), transform = Transform(number, number, number, number), crop = edges, opacity = number),
                    VisualClip("gone", "missing", -5, value, huge, value, number),
                ),
                layers = listOf(TextLayer("t", "x".repeat(1_000_000), Transform(scale = number), value, Long.MIN_VALUE, size = number, strokeWidth = number)),
                audio = listOf(AudioClip("s", "a", AudioOrigin.IMPORTED, value, huge, value, number, speed = number, fadeInUs = value, fadeOutUs = value)),
                fps = value.toInt(), export = ExportSettings(quality = -4, videoSize = Int.MAX_VALUE, videoFps = 0), editor = EditorState(value),
            ).checked()
            assertEquals("gpj.exe", p.name)
            for (clip in p.clips) {
                assertTrue(clip.speed in 0.1f..10f && clip.windowInUs in 0..clip.inUs && clip.inUs < clip.outUs && clip.outUs <= clip.windowOutUs, "$clip")
                assertTrue(clip.windowOutUs - clip.windowInUs <= 66_000_000 && clip.outUs - clip.inUs <= StickerProject.MAX_DURATION_US, "$clip")
                assertTrue(clip.crop.width > 0 && clip.crop.height > 0 && clip.opacity in 0f..1f)
            }
            val sound = p.audio.single()
            assertTrue(sound.lengthUs in 0..600_000_000 && sound.startUs in 0..StickerProject.MAX_DURATION_US && sound.volume in 0f..4f, "$sound")
            assertTrue((p.layers.single() as TextLayer).run { text.length <= 2_000 && size in 1f..600f && endUs!! >= startUs })
            assertTrue(Timeline.totalUs(p) in 1..StickerProject.MAX_DURATION_US)
            assertTrue(Timeline.frameTimes(Timeline.totalUs(p), p.fps).size <= 3_600)
            assertTrue(p.export.quality in 1..100 && p.export.videoSize in 240..1080 && p.export.videoFps in 1..60)
        }
    }

    @Test fun `only the chosen part of a long video is prepared`() {
        val clip = VisualClip("c", "v", 0, 90_000_000, 40_000_000, 45_000_000, frameMasksFile = "m.bsf")
        val checked = project.copy(clips = listOf(clip)).checked().clips.single()
        assertEquals(TimeRange(37_000_000, 48_000_000), TimeRange(checked.windowInUs, checked.windowOutUs))
        // Its masks still cover what they did.
        assertEquals(0L to 90_000_000L, checked.masksInUs to checked.masksOutUs)
    }
}
