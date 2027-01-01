package dev.blakestickeraudio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.blakestickeraudio.codec.Webp
import dev.blakestickeraudio.data.GalleryKind
import dev.blakestickeraudio.data.Sticker
import dev.blakestickeraudio.model.AutomaticName
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.ui.export.ExportViewModel
import dev.blakestickeraudio.ui.importer.Choice
import dev.blakestickeraudio.ui.importer.ImportPurpose
import dev.blakestickeraudio.ui.importer.ImportViewModel
import dev.blakestickeraudio.ui.importer.ImportViewModel.Outcome
import dev.blakestickeraudio.ui.importer.Picked
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    private val files = ArrayList<File>()

    @After fun delete() {
        instrumentation.runOnMainSync(store::clear)
        runBlocking {
            packs.forEach { library.deletePack(it) }
            library.delete(stickers)
            projects.forEach { graph.projects.delete(it) }
        }
        photo.delete()
        files.forEach { it.delete() }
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

    /** A flat picture of each color, to recognize it in its sticker. */
    private fun picture(color: Int) = File(context.cacheDir, "batch-$color.png").apply {
        val picture = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }.also { files += it }

    private fun importer(purpose: ImportPurpose, pack: String? = null): ImportViewModel {
        lateinit var model: ImportViewModel
        instrumentation.runOnMainSync { model = ImportViewModel(graph, context, purpose, pack).also { store.put("import-$purpose-$pack", it) } }
        return model
    }

    @Test fun eachPictureCanBecomeASticker() {
        val pack = newPack("Colores")
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        val broken = File(context.cacheDir, "batch-broken.png").apply { writeText("This is not a picture at all") }.also { files += it }
        val uris = colors.map { picture(it) }.toMutableList().apply { add(1, broken) }.map { Uri.fromFile(it) }
        val model = importer(ImportPurpose.STATIC, pack)
        instrumentation.runOnMainSync { model.decide(uris.map { Choice(it, GalleryKind.IMAGE) }) { error("It must ask before opening a project") } }
        val decision = assertNotNull(model.toDecide.value, "it must ask what to do with several pictures")
        assertEquals(listOf(Outcome.EACH, Outcome.STILL), decision.outcomes)

        var made: List<String>? = null
        instrumentation.runOnMainSync { model.createEach(decision.picks, smooth = false) { made = it } }
        waitUntil { made != null }
        stickers += made!!
        assertTrue("3 stickers creados en «Colores»" in model.message.value!! && "1 archivo no se pudo" in model.message.value!!, model.message.value)
        val inPack = runBlocking { library.pack(pack)!!.stickers }
        assertEquals(made, inPack.map { it.id }, "the pack follows the order in which they were chosen")
        inPack.zip(colors).forEach { (sticker, color) ->
            val bitmap = BitmapFactory.decodeFile(library.image(sticker.id).path)
            assertEquals(512 to 512, bitmap.width to bitmap.height)
            assertFalse(sticker.animated)
            assertEquals("Colores", sticker.name)
            val center = bitmap.getPixel(256, 256)
            assertTrue(listOf(Color.red(color) - Color.red(center), Color.green(color) - Color.green(center), Color.blue(color) - Color.blue(center)).all { kotlin.math.abs(it) < 20 })
            // Each one can be edited on its own.
            val project = runBlocking { assertNotNull(graph.projects.load(sticker.projectId!!)) }.also { projects += it.id }
            assertEquals(Triple(1, sticker.id, pack), Triple(project.clips.size + project.layers.size, project.stickerId, project.packId))
            assertTrue(graph.projects.thumbnail(project.id).exists())
        }
        assertEquals(3, inPack.map { it.projectId }.toSet().size)
    }

    @Test fun cancellingLeavesNothingHalfDone() {
        fun counts() = runBlocking { library.stickers.first().size to graph.projects.projects.first().size }
        val before = counts()
        val model = importer(ImportPurpose.ANY)
        val picks = List(12) { Picked(Uri.fromFile(picture(Color.rgb(20 * it, 0, 90)))) }
        instrumentation.runOnMainSync { model.createEach(picks, smooth = false) { error("It was cancelled") } }
        waitUntil { (model.work.value?.progress ?: 0f) > 0.2f }
        assertTrue(counts().first > before.first)
        instrumentation.runOnMainSync { model.cancelWork() }
        waitUntil { model.work.value == null && counts() == before }
    }

    @Test fun itOnlyAsksWhenThereIsSomethingToChoose() {
        val photo = Choice(Uri.fromFile(picture(Color.CYAN)), GalleryKind.IMAGE)
        fun asked(purpose: ImportPurpose, choices: List<Choice>): ImportViewModel.Decision? {
            val model = importer(purpose)
            var opened: String? = null
            instrumentation.runOnMainSync { model.decide(choices) { opened = it } }
            waitUntil { model.toDecide.value != null || opened != null }
            opened?.let { projects += it }
            return model.toDecide.value
        }
        assertNull(asked(ImportPurpose.STATIC, listOf(photo)))
        assertEquals(listOf(Outcome.EACH, Outcome.STILL), asked(ImportPurpose.STATIC, listOf(photo, photo))?.outcomes)
        assertEquals(Outcome.entries, asked(ImportPurpose.ANY, listOf(photo, photo))?.outcomes)
        assertNull(asked(ImportPurpose.ANIMATED, listOf(photo, photo)))
        // A GIF can always become a sticker as it is, except where the studio was asked for.
        val gif = Choice(Uri.fromFile(gif("ask", 3, 10)), GalleryKind.GIF)
        for (purpose in listOf(ImportPurpose.STATIC, ImportPurpose.ANY)) for (choices in listOf(listOf(gif), listOf(photo, gif))) {
            assertEquals(listOf(Outcome.EACH, Outcome.ANIMATED), asked(purpose, choices)?.outcomes)
        }
        assertNull(asked(ImportPurpose.ANIMATED, listOf(gif)))

        // Photos shared from another app or found in the folders.
        val model = importer(ImportPurpose.ANY)
        instrumentation.runOnMainSync { model.decideFiles(listOf(photo.uri, photo.uri), listOf("image/jpeg", "image/webp")) { error("It must ask") } }
        assertEquals(2, assertNotNull(model.toDecide.value).picks.size)
    }

    /** A GIF of flat colors with frames of [delay] hundredths of a second. The codes of its pictures are never compressed. */
    private fun gif(name: String, frames: Int, delay: Int): File = File(context.cacheDir, "batch-$name.gif").apply {
        val side = 64
        outputStream().buffered().use { out ->
            fun bytes(vararg values: Int) = values.forEach(out::write)
            out.write("GIF89a".toByteArray())
            bytes(side, 0, side, 0, 0x81, 0, 0, 255, 0, 0, 0, 200, 0, 0, 0, 255, 255, 255, 0)
            for (frame in 0 until frames) {
                bytes(0x21, 0xF9, 4, 0, delay and 0xFF, delay shr 8, 0, 0, 0x2C, 0, 0, 0, 0, side, 0, side, 0, 0, 2)
                // Codes of 3 bits, with a "clear" every two so that they never grow: clear, color, color.
                val codes = (0 until side * side / 2).flatMap { listOf(4, frame % 4, frame % 4) } + 5
                val data = ArrayList<Int>()
                var bits = 0
                var count = 0
                for (code in codes) {
                    bits = bits or (code shl count)
                    count += 3
                    while (count >= 8) {
                        data += bits and 0xFF
                        bits = bits shr 8
                        count -= 8
                    }
                }
                data += bits
                for (block in data.chunked(255)) {
                    out.write(block.size)
                    block.forEach(out::write)
                }
                out.write(0)
            }
            out.write(0x3B)
        }
    }.also { files += it }

    /** Whole, at its own rhythm and without opening the studio. */
    @Test fun aGifBecomesAStickerAsItIs() {
        val pack = newPack("Con GIF")
        val model = importer(ImportPurpose.STATIC, pack)
        val picks = listOf(gif("quick", 8, 5), picture(Color.RED), gif("long", 60, 25)).map { Picked(Uri.fromFile(it)) }
        val seen = ArrayList<Float>()
        var made: List<String>? = null
        val watch = Thread { while (made == null) { model.work.value?.progress?.let { seen += it }; Thread.sleep(3) } }.apply { start() }
        instrumentation.runOnMainSync { model.createEach(picks, smooth = false) { made = it } }
        waitUntil { made != null }
        watch.join()
        stickers += made!!
        assertEquals(seen.filter { it >= 0 }.sorted(), seen.filter { it >= 0 }, "the progress goes back")
        assertTrue("De 1 GIF se usaron los primeros 10 s" in model.message.value!!, model.message.value)

        val (quick, still, long) = runBlocking { library.pack(pack)!!.stickers }
        for (sticker in listOf(quick, still, long)) projects += sticker.projectId!!
        assertEquals(listOf(true, false, true), listOf(quick, still, long).map { it.animated })
        val frames = assertNotNull(Webp.parse(library.image(quick.id).readBytes())).frames
        assertEquals(List(8) { 50 }, frames.map { it.durationMs }, "every frame lasts what it lasts in the GIF")
        assertEquals(10_000, long.durationMs)
        assertEquals(40, long.frameCount)
        // Later it can be edited like any other.
        val project = runBlocking { assertNotNull(graph.projects.load(quick.projectId!!)) }
        assertEquals(Triple(ProjectMode.ANIMATED, 20, quick.id), Triple(project.mode, project.fps, project.stickerId))
        assertTrue(graph.projects.thumbnail(project.id).length() > 0)
        assertEquals(ProjectMode.STATIC, runBlocking { graph.projects.load(still.projectId!!) }!!.mode)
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
