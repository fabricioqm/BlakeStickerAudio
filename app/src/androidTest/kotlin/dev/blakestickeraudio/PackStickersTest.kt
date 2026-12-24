package dev.blakestickeraudio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.blakestickeraudio.data.Sticker
import dev.blakestickeraudio.model.AutomaticName
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.ui.export.ExportViewModel
import dev.blakestickeraudio.ui.importer.Picked
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** From a photo to a sticker inside a pack, named after it. */
@RunWith(AndroidJUnit4::class)
class PackStickersTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val graph = context.graph
    private val library = graph.library
    private val store = ViewModelStore()
    private val photo = File(context.cacheDir, "pack-test.png").apply {
        val picture = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
        Canvas(picture).drawCircle(150f, 150f, 120f, Paint().apply { color = Color.MAGENTA })
        outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private val packs = ArrayList<String>()
    private val projects = ArrayList<String>()
    private val stickers = ArrayList<String>()

    @After fun delete() {
        instrumentation.runOnMainSync(store::clear)
        runBlocking {
            packs.forEach { library.deletePack(it) }
            library.delete(stickers)
            projects.forEach { graph.projects.delete(it) }
        }
        photo.delete()
    }

    private fun newPack(name: String) = runBlocking { library.createPack(name, "Prueba") }.also { packs += it }

    /** Same steps as the screens: choosing a photo, exporting and saving in [packId]. */
    private fun create(startedFrom: String?, packId: String?): Sticker {
        val project = runBlocking {
            graph.factory.create(ProjectMode.STATIC, listOf(Picked(Uri.fromFile(photo))), startedFrom?.let { library.pack(it)?.pack }).project
        }
        projects += project.id
        assertEquals(startedFrom, project.packId)
        lateinit var export: ExportViewModel
        instrumentation.runOnMainSync { export = ExportViewModel(graph, context, project.id).also { store.put(project.id, it) } }
        waitUntil { export.project != null }
        instrumentation.runOnMainSync { export.generate() }
        waitUntil { export.result != null }
        var saved = false
        val name = packId?.let { runBlocking { library.pack(it)!!.pack.name } } ?: project.name
        instrumentation.runOnMainSync { export.saveSticker(name, "", false, packId, null) { saved = true } }
        waitUntil { saved }
        val sticker = assertNotNull(export.existing)
        stickers += sticker.id
        return sticker
    }

    private fun waitUntil(condition: () -> Boolean) {
        val limit = System.currentTimeMillis() + 15_000
        while (!condition()) {
            check(System.currentTimeMillis() < limit) { "No terminó a tiempo" }
            Thread.sleep(20)
        }
    }

    private fun names(packId: String) = runBlocking { library.pack(packId)!!.stickers.map { it.name } }

    @Test fun aPhotoChosenInAPackEndsInItWithItsName() {
        val pack = newPack("Mis gatos")
        val sticker = create(startedFrom = pack, packId = pack)
        assertEquals(listOf("Mis gatos"), names(pack))
        val project = runBlocking { assertNotNull(graph.projects.load(projects.single())) }
        assertEquals("Mis gatos", project.name)
        assertEquals(sticker.id, project.stickerId)
        assertEquals(pack, project.packId)
    }

    @Test fun stickersTakeTheNameOfThePackAndFollowIt() {
        val loose = create(startedFrom = null, packId = null)
        assertTrue(AutomaticName.matches(loose.name), loose.name)
        val named = create(startedFrom = null, packId = null)
        runBlocking { library.edit(named.id, "Con nombre propio", "") }

        val pack = newPack("Viaje")
        runBlocking { library.addToPack(pack, listOf(loose.id, named.id)) }
        assertEquals(listOf("Viaje", "Con nombre propio"), names(pack))
        runBlocking { library.updatePack(pack) { it.copy(name = "Viaje al sur") } }
        assertEquals(listOf("Viaje al sur", "Con nombre propio"), names(pack))
    }

    /** A project from before this version, or from another phone, has no pack or one that does not exist here. */
    @Test fun aPackThatNoLongerExistsIsIgnored() {
        val pack = newPack("Breve")
        val project = runBlocking { graph.factory.create(ProjectMode.STATIC, listOf(Picked(Uri.fromFile(photo))), library.pack(pack)!!.pack).project }
        projects += project.id
        val copy = runBlocking {
            library.deletePack(pack)
            val file = File(context.cacheDir, "pack-test.zip")
            file.outputStream().use { graph.projects.exportTo(project.id, it) }
            file.inputStream().use { graph.projects.importFrom(it) }.also { file.delete() }
        }
        projects += copy
        assertNull(runBlocking { graph.projects.load(copy) }!!.packId)
    }
}
