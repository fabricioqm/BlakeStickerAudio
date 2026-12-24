package dev.blakestickeraudio

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.blakestickeraudio.media.AudioEncoder
import dev.blakestickeraudio.media.FrameStore
import dev.blakestickeraudio.media.ProjectExporter
import dev.blakestickeraudio.model.CutoutOptions
import dev.blakestickeraudio.model.ExportSettings
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.lacksMasks
import dev.blakestickeraudio.ui.editor.EditorViewModel
import dev.blakestickeraudio.ui.importer.Picked
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Choosing the part of a long video in the editor, on a video whose brightness tells which second is being shown. */
@RunWith(AndroidJUnit4::class)
class VideoRangeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val graph = context.graph
    private val store = ViewModelStore()
    private val folder = File(context.cacheDir, "range-test").apply { mkdirs() }
    private val projects = ArrayList<String>()

    @After fun delete() {
        instrumentation.runOnMainSync(store::clear)
        runBlocking { projects.forEach { graph.projects.delete(it) } }
        folder.deleteRecursively()
    }

    private fun grey(second: Int) = 20 + second * 9

    /** Decoders change the brightness a little, less than what separates two seconds. */
    private fun secondOf(grey: Int) = ((grey - 20) / 9f).roundToInt()

    private fun create(files: List<File>): StickerProject =
        runBlocking { graph.factory.create(ProjectMode.ANIMATED, files.map { Picked(Uri.fromFile(it)) }).project }.also { projects += it.id }

    /** A video with sound, made with the app itself. */
    private fun video(): File {
        val pictures = List(SECONDS) { i ->
            File(folder, "$i.png").also { file ->
                val picture = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(grey(i), grey(i), grey(i))) }
                file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        val sound = File(folder, "tone.opus").apply { writeBytes(AudioEncoder.stickerSound(ShortArray(48_000 * 8) { (sin(2 * PI * 440 * it / 48_000) * 9000).toInt().toShort() })) }
        val slides = create(pictures + sound).let { p -> p.copy(clips = p.clips.map { it.copy(outUs = 1_000_000, windowOutUs = 1_000_000) }) }
        val workspace = graph.projects.workspace(slides.id)
        return File(folder, "VID-20261224-WA0001.mp4").also { file ->
            runBlocking {
                workspace.prepare(slides)
                ProjectExporter(context, workspace).video(slides, ExportSettings(videoSize = 240, videoFps = 10), file) {}
            }
        }
    }

    private fun onMain(work: () -> Unit) = instrumentation.runOnMainSync(work)

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val limit = System.currentTimeMillis() + 30_000
        while (!condition()) {
            check(System.currentTimeMillis() < limit) { "No terminó a tiempo: $what" }
            Thread.sleep(20)
        }
    }

    private fun EditorViewModel.shows(second: Int): Boolean {
        val picture = frame?.asAndroidBitmap() ?: return false
        return abs(Color.red(picture.getPixel(picture.width / 2, picture.height / 2)) - grey(second)) < 4
    }

    private fun open(project: StickerProject): EditorViewModel {
        lateinit var editor: EditorViewModel
        onMain { editor = EditorViewModel(graph, context, project.id).also { store.put(project.id, it) } }
        waitUntil("abrir") { editor.project != null && editor.busy == null && editor.prepared > 0 }
        return editor
    }

    @Test fun anyPartOfALongVideoCanBeUsed() {
        val project = create(listOf(video()))
        val id = project.clips.single().id
        assertEquals(0L to 10_000_000L, project.clips.single().run { inUs to outUs }, "at first, what a sticker admits")
        assertTrue(project.clips.single().windowOutUs < 15_000_000, "without preparing the rest")
        assertEquals(10_000_000, project.audio.single().outUs)

        val editor = open(project)
        fun clip() = editor.project!!.clips.single()
        // The pictures of the bar are those of their instant, inside and outside what is prepared.
        editor.thumbnailsOf(clip(), project.sources.first { it.id == clip().sourceId }).use { pictures ->
            for (second in listOf(1, 7, 12, 14, 20, 23)) {
                val picture = assertNotNull(pictures.at(second * 1_000_000L + 500_000, exact = true))
                assertEquals(second, secondOf(Color.red(picture.getPixel(picture.width / 2, picture.height / 2))))
            }
        }
        // The end goes far from what is prepared, and its last frame is already seen while dragging.
        onMain { editor.chooseRange(id, start = false, 18_500_000) }
        waitUntil("ver el segundo 18") { editor.shows(18) }
        onMain { editor.chooseRange(id, start = true, 17_250_000) }
        waitUntil("ver el segundo 17") { editor.shows(17) }
        onMain { editor.rangeChosen() }
        waitUntil("preparar") { editor.busy == null && graph.projects.workspace(project.id).framesFile(editor.project!!.sources.single(), clip()).exists() }
        assertEquals(17_250_000L to 18_500_000L, clip().run { inUs to outUs })
        assertEquals(17_250_000L to 18_500_000L, editor.project!!.audio.single().run { inUs to outUs }, "the sound goes with it")
        assertEquals(1_250_000, editor.totalUs)

        // Moving the playhead through the chosen part shows it, now from what was prepared.
        onMain { editor.seekInClip(id, 18_300_000) }
        waitUntil("ver el segundo 18 preparado") { editor.shows(18) }
        assertTrue(abs(editor.sourceTimeOf(id)!! - 18_300_000) < 10)

        // The whole drag is a single step to undo.
        onMain { editor.undo() }
        assertEquals(0L to 10_000_000L, clip().run { inUs to outUs })
        assertEquals(10_000_000, editor.project!!.audio.single().outUs)
        assertEquals(0, editor.undoCount)
    }

    @Test fun theBackgroundIsRemovedOnlyWhereItIsNeeded() {
        val project = create(listOf(video()))
        val id = project.clips.single().id
        val editor = open(project)
        fun clip() = editor.project!!.clips.single()
        fun masks() = assertNotNull(FrameStore.open(graph.projects.workspace(project.id).maskFile(clip().frameMasksFile!!)))
        onMain {
            editor.chooseRange(id, start = false, 1_000_000)
            editor.rangeChosen()
        }
        val options = CutoutOptions(strength = 0.9f, softness = 6f)
        onMain { editor.removeBackground(id, options) }
        waitUntil("quitar el fondo") { editor.busy == null && clip().frameMasksFile != null }
        assertEquals(options, clip().cutout)
        val first = masks().use { it.count }
        assertTrue(first in 8..16, "only the chosen second and a little more: $first")

        // A longer part gets the missing frames and keeps the ones there were.
        onMain {
            editor.chooseRange(id, start = false, 2_500_000)
            editor.rangeChosen()
        }
        waitUntil("completar") { editor.busy == null && !clip().lacksMasks }
        masks().use { store ->
            val gaps = store.timesUs.toList().zipWithNext { a, b -> b - a }
            assertTrue(gaps.all { it in 1..210_000 }, "without holes or repetitions: ${store.timesUs.toList()}")
            assertTrue(store.count > first && store.timesUs.last() >= 2_400_000)
        }
        onMain { editor.undo() }
        assertEquals(1_000_000, clip().outUs)
        assertFalse(clip().lacksMasks)
        assertEquals(first, masks().use { it.count })
        assertEquals(1_000_000, Timeline.totalUs(editor.project!!))
    }

    private companion object {
        const val SECONDS = 24
    }
}
