package dev.blakestickeraudio.media

import java.io.File
import java.nio.ByteBuffer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Files that lie about themselves. The masks of a project travel with it, so anyone can have made them. */
class HostileMediaTest {
    private val folder = File.createTempFile("bsa", "").apply { delete(); mkdirs() }

    @AfterTest fun delete() { folder.deleteRecursively() }

    private fun store(width: Int = 8, height: Int = 4): File = File(folder, "m.bsf").also { file ->
        FrameStore.Writer(file, width, height).use { writer ->
            for (i in 0..2) writer.addMask(i * 1000L, ByteArray(width * height) { (it + i).toByte() })
            writer.finish(3000)
        }
    }

    /** Changes a number of the file, at a distance from its end. */
    private fun changed(fromEnd: Int, write: ByteBuffer.() -> Unit): File = store().apply {
        val bytes = readBytes()
        ByteBuffer.wrap(bytes, bytes.size - fromEnd, fromEnd).write()
        writeBytes(bytes)
    }

    @Test fun `masks are read back as written`() {
        assertNotNull(FrameStore.open(store())).use { store ->
            assertEquals(3, store.count)
            assertTrue(store.mask(2).contentEquals(ByteArray(32) { (it + 2).toByte() }))
        }
    }

    @Test fun `a file that lies is not opened`() {
        val footer = 32
        val lies = listOf<Triple<String, Int, ByteBuffer.() -> Unit>>(
            Triple("count", 16) { putInt(Int.MAX_VALUE) }, Triple("negative count", 16) { putInt(-1) },
            Triple("width", 12) { putInt(1_000_000) }, Triple("no width", 12) { putInt(0) }, Triple("negative height", 8) { putInt(-4) },
            Triple("index", footer) { putLong(-8) }, Triple("index beyond", footer) { putLong(Long.MAX_VALUE) },
            Triple("size", footer + 4) { putInt(Int.MAX_VALUE) }, Triple("negative size", footer + 4) { putInt(-1) },
            Triple("offset", footer + 12) { putLong(Long.MAX_VALUE) }, Triple("negative offset", footer + 12) { putLong(-1) },
        )
        for ((what, fromEnd, write) in lies) assertNull(FrameStore.open(changed(fromEnd, write)), what)
    }

    @Test fun `a damaged mask does not break the drawing`() {
        val file = store()
        val bytes = file.readBytes()
        bytes.fill(-1, 0, 20)
        file.writeBytes(bytes)
        assertNotNull(FrameStore.open(file)).use { assertEquals(32, it.mask(0).size) }
    }

    @Test fun `animations that would keep the phone busy for hours are rejected`() {
        MediaProbe.checkAnimation(512, 512, 600)
        MediaProbe.checkAnimation(1920, 1080, 1_800)
        MediaProbe.checkAnimation(480, 270, 9_000)
        for ((w, h, frames) in listOf(Triple(3840, 2160, 3_000), Triple(16_000, 16_000, 2), Triple(1, 1, 1_000_000))) {
            assertFailsWith<UnsupportedMediaException>("$w x $h x $frames") { MediaProbe.checkAnimation(w, h, frames) }
        }
    }
}
