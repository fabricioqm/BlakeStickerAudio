package dev.blakestickeraudio

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.blakestickeraudio.media.AudioEncoder
import dev.blakestickeraudio.media.StillImages
import dev.blakestickeraudio.model.AudioClip
import dev.blakestickeraudio.model.AudioOrigin
import dev.blakestickeraudio.model.ImageLayer
import dev.blakestickeraudio.model.MediaSource
import dev.blakestickeraudio.model.ProjectJson
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.model.SourceKind
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.VisualClip
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Projects and packs made to harm: anyone can send one, so none may leave its folder, fill the phone or break the app. */
@RunWith(AndroidJUnit4::class)
class HostileFilesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = context.graph
    private val projects = ArrayList<String>()
    private val packs = ArrayList<String>()

    @After fun delete() = runBlocking {
        projects.forEach { graph.projects.delete(it) }
        for (id in packs) {
            val stickers = graph.library.pack(id)?.stickers.orEmpty().map { it.id }
            graph.library.deletePack(id)
            graph.library.delete(stickers)
        }
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun webp(side: Int) = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).let { picture ->
        picture.eraseColor(Color.RED)
        ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.WEBP_LOSSY, 50, it) }.toByteArray()
    }

    private val tone = AudioEncoder.stickerSound(ShortArray(48_000) { (it % 100 * 90).toShort() })
    private val base = StickerProject("x", "Regalo", ProjectMode.ANIMATED, 1, 1)
    private fun project(p: StickerProject, vararg files: Pair<String, ByteArray>) =
        zip("project.json" to ProjectJson.encodeToString(StickerProject.serializer(), p).toByteArray(), *files)

    private fun open(file: ByteArray): StickerProject = runBlocking {
        assertNotNull(graph.projects.load(graph.projects.importFrom(ByteArrayInputStream(file)).also { projects += it }))
    }

    private fun importPack(file: ByteArray) = runBlocking {
        assertNotNull(graph.library.pack(graph.library.importPack(ByteArrayInputStream(file), "Yo").also { packs += it }))
    }

    private fun manifest(vararg stickers: String) = "manifest.json" to """{"name":"Regalo","publisher":"X","stickers":[${stickers.joinToString()}]}""".toByteArray()

    @Test fun projectsCannotWriteOutsideTheirFolder() {
        val escaped = File(context.cacheDir, "escaped.pcm").apply { delete() }
        val source = MediaSource("../../escaped", SourceKind.AUDIO, "a.opus", "a", durationUs = 1_000_000, hasAudio = true)
        // A normal sound goes first, so that the folder the other one tries to leave exists.
        val sources = listOf(source.copy(id = "normal"), source)
        val file = project(base.copy(sources = sources, audio = sources.map { AudioClip("clip${it.id.length}", it.id, AudioOrigin.IMPORTED, outUs = 1_000_000) }), "sources/a.opus" to tone)
        try {
            assertFailsWith<IOException> { open(file).let { runBlocking { graph.projects.workspace(it.id).prepare(it) } } }
            assertFalse(escaped.exists(), "a file was written outside the project")
        } finally {
            escaped.delete()
        }
    }

    @Test fun masksCannotBeReadFromOtherPlaces() {
        val source = MediaSource("s", SourceKind.IMAGE, "s.webp", "s")
        val layer = ImageLayer("l", "s", maskFile = "../../../databases/blakestickeraudio.db")
        assertFailsWith<IOException> { open(project(base.copy(sources = listOf(source), layers = listOf(layer)), "sources/s.webp" to webp(64))) }
    }

    @Test fun absurdValuesDoNotBreakTheEditor() {
        val source = MediaSource("s", SourceKind.IMAGE, "s.webp", "s")
        val clip = VisualClip("c", "s", windowOutUs = Long.MAX_VALUE, outUs = Long.MAX_VALUE, speed = 0f)
        val opened = open(project(base.copy(sources = listOf(source), clips = listOf(clip), fps = Int.MAX_VALUE), "sources/s.webp" to webp(64)))
        assertTrue(opened.clips.single().run { speed > 0 && outUs <= StickerProject.MAX_DURATION_US }, "${opened.clips}")
        assertTrue(Timeline.frameTimes(Timeline.totalUs(opened), opened.fps).size <= 60 * 60)
    }

    @Test fun aProjectWithoutTrapsOpensAsItWas() {
        val source = MediaSource("s", SourceKind.IMAGE, "s.webp", "foto.webp", width = 64, height = 64)
        val clip = VisualClip("c", "s", windowOutUs = 3_000_000, outUs = 3_000_000)
        val sound = MediaSource("a", SourceKind.AUDIO, "a.opus", "a", durationUs = 1_000_000, hasAudio = true)
        val original = base.copy(sources = listOf(source, sound), clips = listOf(clip), audio = listOf(AudioClip("t", "a", AudioOrigin.IMPORTED, outUs = 900_000)))
        val opened = open(project(original, "sources/s.webp" to webp(64), "sources/a.opus" to tone))
        assertEquals(original, opened.copy(id = original.id, updatedAt = original.updatedAt))
        runBlocking { graph.projects.workspace(opened.id).prepare(opened) }
    }

    @Test fun hiddenDataDoesNotExpandWithoutLimit() {
        val picture = webp(512)
        val bomb = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("basura.bin"))
                val zeros = ByteArray(1 shl 20)
                repeat(600) { zip.write(zeros) }
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("1.webp"))
                zip.write(picture)
                zip.closeEntry()
            }
        }.toByteArray()
        assertTrue(bomb.size < 2_000_000)
        assertFailsWith<IOException> { importPack(bomb) }
    }

    @Test fun onePictureIsNotRepeatedThousandsOfTimes() {
        val pack = importPack(zip(manifest(*Array(400) { """{"name":"$it","image":"1.webp"}""" }), "1.webp" to webp(512)))
        assertEquals(1, pack.stickers.size)
    }

    @Test fun picturesThatAreNotStickersAreLeftOut() {
        val pack = importPack(zip(manifest("""{"name":"enorme","image":"1.webp"}""", """{"name":"normal","image":"2.webp","video":"2.mp4"}"""), "1.webp" to webp(4096), "2.webp" to webp(512), "2.mp4" to tone))
        assertEquals(listOf("normal"), pack.stickers.map { it.name })
        assertFalse(pack.stickers.single().hasVideo, "the video was not a video")
    }

    @Test fun picturesOfAProjectAreReplacedByCleanCopies() {
        val source = MediaSource("s", SourceKind.IMAGE, "s.webp", "foto.webp", width = 64, height = 64)
        val clip = VisualClip("c", "s", windowOutUs = 3_000_000, outUs = 3_000_000)
        val hidden = webp(64) + "HIDDEN".toByteArray()
        val opened = open(project(base.copy(sources = listOf(source), clips = listOf(clip)), "sources/s.webp" to hidden, "thumb.webp" to "PK\u0003\u0004 not a picture".toByteArray()))
        val file = graph.projects.workspace(opened.id).sourceFile(opened.sources.single())
        assertFalse("HIDDEN" in String(file.readBytes(), Charsets.ISO_8859_1), "the file was kept as it came")
        assertEquals(64, StillImages.load(file, 100).width)
        assertFalse(graph.projects.thumbnail(opened.id).exists())
        // What is not a picture makes the whole project be refused.
        assertFailsWith<IOException> { open(project(base.copy(sources = listOf(source), clips = listOf(clip)), "sources/s.webp" to "PK\u0003\u0004 not a picture".toByteArray())) }
    }

    @Test fun stickersCannotBeOpenedForWriting() {
        val pack = importPack(zip("1.webp" to webp(512), "2.webp" to webp(512), "3.webp" to webp(512)))
        val asset = Uri.parse("content://${context.packageName}.stickers/stickers_asset/${pack.pack.id}-s1/${pack.stickers.first().id}.webp")
        assertNotNull(context.contentResolver.openAssetFileDescriptor(asset, "r")).close()
        for (mode in listOf("w", "rw", "wt")) assertFailsWith<FileNotFoundException> { context.contentResolver.openAssetFileDescriptor(asset, mode)?.close() }
    }
}
