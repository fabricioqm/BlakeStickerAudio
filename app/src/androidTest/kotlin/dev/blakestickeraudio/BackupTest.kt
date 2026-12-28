package dev.blakestickeraudio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.blakestickeraudio.codec.Webp
import dev.blakestickeraudio.data.Backup
import dev.blakestickeraudio.data.DocumentKind
import dev.blakestickeraudio.data.documentKind
import dev.blakestickeraudio.ui.importer.Picked
import dev.blakestickeraudio.ui.importer.StickerBatch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What is lost by uninstalling the app comes back from a safety copy, or from the stickers WhatsApp keeps. */
@RunWith(AndroidJUnit4::class)
class BackupTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = context.graph
    private val library = graph.library
    private val packs = ArrayList<String>()
    private val stickers = ArrayList<String>()
    private val projects = ArrayList<String>()
    private val files = ArrayList<File>()

    @After fun delete() {
        runBlocking { forget() }
        files.forEach { it.delete() }
    }

    private suspend fun forget() {
        packs.forEach { library.deletePack(it) }
        library.delete(stickers)
        projects.forEach { graph.projects.delete(it) }
    }

    private fun picture(name: String, color: Int) = File(context.cacheDir, name).also { file ->
        files += file
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawCircle(200f, 200f, 150f, Paint().apply { this.color = color })
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private suspend fun batch(finished: Boolean, vararg from: File): List<String> =
        StickerBatch(graph, context).create(from.map { Picked(Uri.fromFile(it)) }, null, finished).stickers.also { made ->
            stickers += made
            projects += made.mapNotNull { library.sticker(it)?.projectId }
        }

    private suspend fun backup() = ByteArrayOutputStream().also { graph.backup.write(it) }.toByteArray()
    private suspend fun restore(file: ByteArray, onProgress: (Float) -> Unit = {}) = graph.backup.restore(ByteArrayInputStream(file), onProgress)

    @Test fun everythingComesBackAsItWas() = runBlocking {
        val made = batch(false, picture("backup-1.png", Color.RED), picture("backup-2.png", Color.BLUE))
        library.edit(made[0], "Rojo", "😀,🎉")
        val pack = library.createPack("De vuelta", "Prueba", made).also { packs += it }
        library.updatePack(pack) { it.copy(coverId = made[1]) }
        val before = assertNotNull(library.pack(pack))
        val pictures = made.map { library.image(it).readBytes() }
        val file = backup()
        assertEquals(DocumentKind.BACKUP, file.inputStream().documentKind())

        // With everything still there, nothing is repeated or touched.
        val counted = library.stickers.first().size
        assertEquals(0, restore(file).run { stickers + packs + projects })
        assertEquals(counted, library.stickers.first().size)

        forget()
        assertNull(library.pack(pack))
        val seen = ArrayList<Float>()
        val restored = restore(file) { seen += it }
        assertEquals(Backup.Summary(2, 1, 2, restored.already, 0), restored)
        assertEquals(seen.sorted(), seen, "the progress goes back")
        assertEquals(1f, seen.last())

        // The same ones, not copies: WhatsApp knows the packs by their identifier.
        val after = assertNotNull(library.pack(pack))
        assertEquals(before.stickers.map { it.copy(updatedAt = 0) }, after.stickers.map { it.copy(updatedAt = 0) })
        assertEquals(before.pack.run { listOf(name, publisher, coverId, createdAt) }, after.pack.run { listOf(name, publisher, coverId, createdAt) })
        assertTrue(after.pack.version > before.pack.version)
        made.forEachIndexed { index, id -> assertContentEquals(pictures[index], library.image(id).readBytes()) }
        for (id in projects) assertTrue(assertNotNull(graph.projects.load(id)).stickerId in made)
    }

    @Test fun aCopyThatIsCutLeavesNothingHalfway() = runBlocking {
        batch(false, picture("backup-1.png", Color.RED), picture("backup-2.png", Color.BLUE))
        val file = backup()
        forget()
        val before = library.stickers.first().size to graph.projects.projects.first().size
        assertFailsWith<IOException> { restore(file.copyOf(file.size * 2 / 3)) }
        assertEquals(before, library.stickers.first().size to graph.projects.projects.first().size)
        assertTrue(context.cacheDir.list().orEmpty().none { it.startsWith("import-") })
    }

    /** The file may have been changed by anyone. */
    @Test fun aManipulatedCopyIsNotTrusted() = runBlocking<Unit> {
        fun zip(vararg entries: Pair<String, ByteArray>) = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip -> entries.forEach { (name, data) -> zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry() } }
        }.toByteArray()
        fun list(id: String) = "copia.json" to """{"stickers":[{"id":"$id","name":"x"}],"packs":[{"id":"$id","name":"x","publisher":"y","stickers":["$id","otro"]}]}""".toByteArray()

        assertFailsWith<IOException> { restore(zip("otra.txt" to ByteArray(3))) }
        assertFailsWith<IOException> { restore(zip("copia.json" to "{mal".toByteArray())) }
        assertEquals(Backup.Summary(0, 0, 0), restore(zip(list("../../fuera"), "stickers/fuera/malo.webp" to ByteArray(9))))
        // The newest versions of Android do not even open one with this path.
        runCatching { restore(zip(list("../../fuera"), "stickers/../../fuera.webp" to ByteArray(9))) }
            .onSuccess { assertEquals(Backup.Summary(0, 0, 0), it) }.onFailure { assertTrue(it is IOException) }
        packs += "malo1"
        assertEquals(Backup.Summary(0, 1, 0, damaged = 1), restore(zip(list("malo1"), "stickers/malo1.webp" to ByteArray(900) { 7 })))
        assertEquals(emptyList(), library.pack("malo1")!!.stickers)
    }

    /** WhatsApp gives back only the picture. Those of versions before 0.6.0 also have to stop trembling. */
    @Test fun aStickerFromWhatsAppIsOneAgain() = runBlocking {
        fun still(side: Int, color: Int) = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, out)
        }.toByteArray()
        fun frame(at: Int, side: Int, color: Int) = Webp.Frame(at, at, side, side, 60, blend = false, disposeToBackground = false, data = Webp.frameData(still(side, color)))
        val old = File(context.cacheDir, "STK-20261225-WA0001.webp").also { files += it }
        old.writeBytes(Webp.writeAnimation(512, 512, listOf(frame(0, 512, Color.RED), frame(102, 131, Color.BLUE), frame(34, 77, Color.GREEN))))

        graph.settings.update { it.copy(outline = true) }
        val made = try { batch(true, old, picture("STK-2.png", Color.CYAN)) } finally { graph.settings.update { it.copy(outline = false) } }
        val info = assertNotNull(Webp.parse(library.image(made[0]).readBytes()))
        assertEquals(listOf(60, 60, 60), info.frames.map { it.durationMs })
        assertTrue(info.frames.all { it.x == 0 && it.y == 0 && it.width == 512 && it.height == 512 })
        assertEquals(listOf(true, false), made.map { library.sticker(it)!!.animated })
        // Nothing of what is set for new stickers is added to one that was already finished.
        assertTrue(projects.none { graph.projects.load(it)!!.outline.enabled })
    }

    @Test fun theListOfWhatItHoldsGoesFirst() = runBlocking {
        batch(false, picture("backup-1.png", Color.RED))
        val names = ArrayList<String>()
        ZipInputStream(backup().inputStream()).use { zip -> while (true) names += (zip.nextEntry ?: break).name }
        assertEquals("copia.json", names.first())
        assertEquals(names.distinct(), names)
    }
}
