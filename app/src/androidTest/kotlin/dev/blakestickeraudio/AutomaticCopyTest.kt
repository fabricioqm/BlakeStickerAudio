package dev.blakestickeraudio

import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.blakestickeraudio.data.AutomaticCopy
import dev.blakestickeraudio.ui.importer.Picked
import dev.blakestickeraudio.ui.importer.StickerBatch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What the app keeps by itself outside, for when it is uninstalled. */
@RunWith(AndroidJUnit4::class)
class AutomaticCopyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph = context.graph
    private val library = graph.library
    private val copy = graph.automaticCopy
    private val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val stickers = ArrayList<String>()
    private val packs = ArrayList<String>()

    /** With the user's own things in the app, its copy would be theirs. */
    @Before fun onlyInAnEmptyApp() = runBlocking {
        assumeTrue(graph.backup.isEmpty())
        graph.settings.update { it.copy(automaticCopy = true, copyId = -1, copyContents = "", lastCopy = 0) }
    }

    @After fun delete() = runBlocking {
        forget()
        files().forEach { context.contentResolver.delete(it.first, null, null) }
    }

    private suspend fun forget() {
        val projects = stickers.mapNotNull { library.sticker(it)?.projectId }
        packs.forEach { library.deletePack(it) }
        library.delete(stickers)
        projects.forEach { graph.projects.delete(it) }
    }

    private suspend fun sticker(color: Int): String {
        val file = File(context.cacheDir, "copy-$color.png")
        file.outputStream().use { Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return StickerBatch(graph, context).create(listOf(Picked(Uri.fromFile(file))), null).stickers.single().also { stickers += it; file.delete() }
    }

    private fun files(): List<Pair<Uri, String>> = context.contentResolver.query(
        downloads, arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME), "${MediaStore.Downloads.RELATIVE_PATH} = ?", arrayOf("${AutomaticCopy.FOLDER}/"), null,
    )!!.use { cursor -> List(cursor.count) { cursor.moveToPosition(it); ContentUris.withAppendedId(downloads, cursor.getLong(0)) to cursor.getString(1) } }

    @Test fun itFollowsWhatIsMadeAndBringsItBack() = runBlocking {
        assertFalse(copy.isDue(), "there is nothing to keep yet")
        val first = sticker(Color.RED)
        val pack = library.createPack("Mis stickers", "Prueba", listOf(first)).also { packs += it }
        assertTrue(copy.isDue())
        copy.update()
        val before = files().single()
        assertTrue(before.second.startsWith("Copia automática ") && before.second.endsWith(".bsacopia"), before.second)
        assertTrue(assertNotNull(copy.size()) > 1_000)

        assertFalse(copy.isDue(), "nothing has changed")
        copy.update()
        assertEquals(before, files().single())

        // Names have seconds: another copy within the same one would be another file all the same.
        val second = sticker(Color.BLUE)
        library.addToPack(pack, listOf(second))
        assertTrue(copy.isDue())
        copy.update()
        val after = files().single()
        assertTrue(after.first != before.first, "the previous copy is replaced, not added to")

        // An app that has lost everything must not write over the only thing that is left.
        val version = library.pack(pack)!!.pack.version
        forget()
        assertFalse(copy.isDue())
        copy.update()
        assertEquals(after, files().single())

        val restored = context.contentResolver.openInputStream(after.first)!!.use { graph.backup.restore(it) }
        assertEquals(listOf(2, 1, 2, 0), restored.run { listOf(stickers, packs, projects, damaged) })
        val again = assertNotNull(library.pack(pack))
        assertEquals(listOf(first, second), again.stickers.map { it.id })
        // WhatsApp could have read versions newer than the one in the copy, and it only looks at whether the number is another.
        assertTrue(again.pack.version > version + 100)
        for (id in listOf(first, second)) assertTrue(graph.projects.exists(library.sticker(id)!!.projectId!!))
    }

    @Test fun itIsOnlyMadeIfTheUserWants() = runBlocking {
        sticker(Color.GREEN)
        graph.settings.update { it.copy(automaticCopy = false) }
        try {
            copy.update()
            assertEquals(emptyList(), files())
        } finally {
            graph.settings.update { it.copy(automaticCopy = true) }
        }
        copy.update()
        // The user has deleted it: it is made again even if nothing is new.
        context.contentResolver.delete(files().single().first, null, null)
        assertTrue(copy.isDue())
    }
}
