package dev.blakestickeraudio

import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.blakestickeraudio.codec.OggOpus
import dev.blakestickeraudio.codec.Webp
import dev.blakestickeraudio.data.NewSticker
import dev.blakestickeraudio.data.WhatsAppCopies
import dev.blakestickeraudio.media.AudioEncoder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Reads the packs as WhatsApp does and applies the checks of its public validator (StickerPackValidator, in
 * https://github.com/WhatsApp/stickers). It does not replace a test with the real WhatsApp.
 */
@RunWith(AndroidJUnit4::class)
class WhatsAppContractTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val library = context.graph.library
    private val base = Uri.parse("content://${context.packageName}.stickers")
    private val stickers = ArrayList<String>()
    private val packs = ArrayList<String>()

    @After fun cleanUp() = runBlocking {
        packs.forEach { library.deletePack(it) }
        library.delete(stickers)
    }

    private fun still(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(color)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, it) }.toByteArray()
    }

    private fun animated(): ByteArray = Webp.writeAnimation(
        512, 512, listOf(Color.RED, Color.BLUE).map { Webp.Frame(0, 0, 512, 512, 100, blend = false, disposeToBackground = false, data = Webp.frameData(still(it))) },
    )

    private fun sound() = AudioEncoder.stickerSound(ShortArray(48_000 * 2) { (sin(2 * PI * 440 * it / 48_000) * 9000).toInt().toShort() })

    private fun add(name: String, webp: ByteArray, sound: ByteArray? = null) = runBlocking {
        library.save(NewSticker(name, webp, sound, "😀,🐱")).id.also { stickers += it }
    }

    private fun pack(name: String, ids: List<String>) = runBlocking { library.createPack(name, "Autor", ids).also { packs += it } }

    private fun <T> rows(path: String, read: (Cursor) -> T): List<T> =
        assertNotNull(context.contentResolver.query(base.buildUpon().appendEncodedPath(path).build(), null, null, null, null)).use {
            buildList { while (it.moveToNext()) add(read(it)) }
        }

    private fun Cursor.text(column: String): String? = getString(getColumnIndexOrThrow(column))
    private fun bytes(path: String) = assertNotNull(context.contentResolver.openInputStream(base.buildUpon().appendEncodedPath(path).build())).use { it.readBytes() }

    @Test fun packsFollowTheOfficialRules() {
        val stills = List(3) { add("Fijo $it", still(Color.rgb(40 * it, 90, 160)), if (it == 0) sound() else null) }
        val moving = List(3) { add("Animado $it", animated(), if (it == 1) sound() else null) }
        val id = pack("Mezclado", stills + moving)

        val offered = rows("metadata") { Triple(it.text("sticker_pack_identifier")!!, it.text("sticker_pack_name")!!, it.getInt(it.getColumnIndexOrThrow("animated_sticker_pack"))) }
            .filter { it.first.startsWith(id) }
        // WhatsApp does not mix still and animated stickers: the app delivers them as two packs.
        assertEquals(setOf(0, 1), offered.map { it.third }.toSet())
        assertEquals(2, offered.size)

        for ((identifier, name, animated) in offered) {
            assertTrue(identifier.length <= 128 && Regex("[\\w-.,'\\s]+").matches(identifier) && ".." !in identifier, "identifier $identifier")
            assertTrue(name.isNotEmpty() && name.length <= 128)
            rows("metadata/$identifier") { row ->
                assertTrue(row.text("sticker_pack_publisher")!!.length in 1..128)
                assertTrue(row.text("image_data_version")!!.isNotEmpty())
            }
            val tray = bytes("stickers_asset/$identifier/tray.png")
            assertTrue(tray.size <= 50 * 1024, "tray icon size")
            val icon = BitmapFactory.decodeByteArray(tray, 0, tray.size)
            assertEquals(96 to 96, icon.width to icon.height)

            val listed = rows("stickers/$identifier") { Triple(it.text("sticker_file_name")!!, it.text("sticker_emoji")!!, it.text("sticker_sound_file_name")) }
            assertTrue(listed.size in 3..30)
            for ((file, emojis, _) in listed) {
                assertTrue(emojis.split(',').size in 1..3)
                val data = bytes("stickers_asset/$identifier/$file")
                val info = assertNotNull(Webp.parse(data))
                assertEquals(512 to 512, info.width to info.height)
                assertEquals(animated == 1, info.frames.size > 1)
                assertTrue(data.size <= (if (animated == 1) 500 else 100) * 1024)
                assertTrue(info.durationMs <= 10_000 && info.frames.all { !info.isAnimated || it.durationMs >= 8 })
            }
            val sounds = listed.mapNotNull { it.third }
            assertEquals(1, sounds.size, "only one sticker of each part has a sound")
            val sound = bytes("stickers_asset/$identifier/${sounds.single()}")
            assertTrue(sound.size <= 256 * 1024 && OggOpus.durationMs(sound) in 1..10_000)
        }
    }

    @Test fun incompletePacksAndForeignFilesAreNotOffered() {
        val lonely = add("Solo", still(Color.GREEN))
        val small = pack("Pequeño", listOf(lonely, add("Otro", still(Color.RED))))
        val full = pack("Completo", List(3) { add("C$it", still(Color.rgb(9 * it, 9, 9))) })
        val offered = rows("metadata") { it.text("sticker_pack_identifier")!! }
        assertTrue(offered.none { it.startsWith(small) }, "WhatsApp rejects packs with fewer than 3 stickers")
        val identifier = offered.single { it.startsWith(full) }
        assertNull(rows("stickers/$identifier") { it.text("sticker_sound_file_name") }.firstOrNull { it != null })
        // A sticker from another pack cannot be read through this one.
        assertFailsWith<FileNotFoundException> { bytes("stickers_asset/$identifier/$lonely.webp") }
        assertFailsWith<FileNotFoundException> { bytes("stickers_asset/$identifier/..%2F..%2Fdatabases%2Fapp.webp") }
    }

    @Test fun theAppKnowsWhatWhatsAppHasOfEachPack() = runBlocking {
        val still = List(3) { add("F$it", still(Color.rgb(50 * it, 9, 9))) }
        val id = pack("Copias", still)
        val copies = WhatsAppCopies(context)
        val app = "test.${System.nanoTime()}"
        fun contents(): String = runBlocking { assertNotNull(library.pack(id)) }.let { WhatsAppCopies.contentsOf(it, it.parts, it.parts.first()) }
        fun known() = copies.contents.value[WhatsAppCopies.key(app, "$id-s1")]

        // What WhatsApp reads while it asks only counts if the user accepts.
        val first = contents()
        assertNull(known())
        copies.ask(app, "$id-s1")
        copies.read(app, "$id-s1", first)
        copies.answered(app, "$id-s1", accepted = false)
        assertNull(known())
        copies.ask(app, "$id-s1")
        copies.read(app, "$id-s1", first)
        copies.answered(app, "$id-s1", accepted = true)
        assertEquals(first, known())

        // Animated stickers go in another part: this one has nothing new.
        library.addToPack(id, List(3) { add("A$it", animated()) })
        assertEquals(first, contents())
        library.addToPack(id, listOf(add("Nuevo", still(Color.GREEN))))
        val second = contents()
        assertTrue(second != first, "a new sticker is a change")
        library.updatePack(id) { it.copy(name = "Otro nombre") }
        assertTrue(contents() != second, "the name is a change")
        // WhatsApp can also update on its own, without asking. It is remembered after closing the app.
        copies.read(app, "$id-s1", contents())
        assertEquals(contents(), known())
        assertEquals(contents(), WhatsAppCopies(context).contents.value[WhatsAppCopies.key(app, "$id-s1")])
    }

    /** Export and import, as when moving to another phone. */
    @Test fun packsSurviveExportAndImport() = runBlocking {
        val id = pack("Viaje", listOf(add("Con sonido", animated(), sound()), add("Fijo", still(Color.CYAN))))
        val file = ByteArrayOutputStream().also { library.exportPack(id, it) }.toByteArray()
        val copy = library.importPack(ByteArrayInputStream(file), "Otro").also { packs += it }
        val before = assertNotNull(library.pack(id))
        val after = assertNotNull(library.pack(copy))
        stickers += after.stickers.map { it.id }
        assertTrue(copy != id && after.stickers.none { new -> before.stickers.any { it.id == new.id } })
        assertEquals("Viaje" to "Autor", after.pack.name to after.pack.publisher)
        assertEquals(before.stickers.map { Triple(it.name, it.emojis, it.soundMs) }, after.stickers.map { Triple(it.name, it.emojis, it.soundMs) })
        for ((a, b) in before.stickers.zip(after.stickers)) assertTrue(library.image(a.id).readBytes().contentEquals(library.image(b.id).readBytes()))
    }
}
