package dev.blakestickeraudio.codec

import dev.blakestickeraudio.model.AudioClip
import dev.blakestickeraudio.model.AudioOrigin
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.awt.image.IndexColorModel
import java.io.ByteArrayOutputStream
import java.nio.ShortBuffer
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebpTest {
    /** Smallest valid lossless header: signature, then width - 1, height - 1 and the alpha bit. */
    private fun lossless(width: Int, height: Int, extra: Int): ByteArray {
        val bits = (width - 1) or ((height - 1) shl 14) or (1 shl 28)
        val payload = byteArrayOf(0x2F) + ByteArray(4) { (bits ushr (8 * it)).toByte() } + ByteArray(extra) { it.toByte() }
        val padding = if (payload.size % 2 == 1) byteArrayOf(0) else ByteArray(0)
        val body = "WEBPVP8L".toByteArray() + int(payload.size) + payload + padding
        return "RIFF".toByteArray() + int(body.size) + body
    }

    private fun int(v: Int) = ByteArray(4) { (v ushr (8 * it)).toByte() }

    @Test fun `still images are measured`() {
        val info = assertNotNull(Webp.parse(lossless(512, 300, 10)))
        assertEquals(512 to 300, info.width to info.height)
        assertTrue(info.hasAlpha && !info.isAnimated)
        assertNull(Webp.parse(ByteArray(40)))
    }

    @Test fun `animations are read back as written`() {
        val a = Webp.frameData(lossless(512, 512, 11))
        val b = Webp.frameData(lossless(100, 60, 12))
        val file = Webp.writeAnimation(
            512, 512,
            listOf(
                Webp.Frame(0, 0, 512, 512, 66, false, false, a),
                Webp.Frame(20, 42, 100, 60, 1200, true, true, b),
            ),
        )
        val size = (0..3).sumOf { (file[4 + it].toInt() and 0xFF) shl (8 * it) }
        assertEquals(file.size - 8, size)
        val info = assertNotNull(Webp.parse(file))
        assertTrue(info.isAnimated)
        assertEquals(1266, info.durationMs)
        val second = info.frames[1]
        assertEquals(listOf(20, 42, 100, 60), listOf(second.x, second.y, second.width, second.height))
        assertTrue(second.blend && second.disposeToBackground)
        assertTrue(!info.frames[0].blend && !info.frames[0].disposeToBackground)
        assertContentEquals(b, second.data)
        val still = assertNotNull(Webp.parse(Webp.toStillImage(second)))
        assertEquals(100 to 60, still.width to still.height)
    }

    @Test fun `durations that do not fit in a number do not become negative`() {
        val frame = Webp.Frame(0, 0, 16, 16, 0xFFFFFF, false, false, Webp.frameData(lossless(16, 16, 4)))
        assertEquals(Int.MAX_VALUE, assertNotNull(Webp.parse(Webp.writeAnimation(16, 16, List(200) { frame }))).durationMs)
    }
}

class OggOpusTest {
    @Test fun `duration is exact and every page is valid`() {
        // Configuration 31 (20 ms at full band), one frame per packet.
        val packets = List(501) { byteArrayOf((31 shl 3).toByte()) + Random(it).nextBytes(if (it % 7 == 0) 300 else 80) }
        assertEquals(960, OggOpus.packetSamples(packets[0]))
        val file = OggOpus.write(packets, 1, 312, 480_000)
        assertEquals(10_000, OggOpus.durationMs(file))

        var p = 0
        var pages = 0
        var lastGranule = -1L
        while (p < file.size) {
            assertEquals("OggS", String(file, p, 4))
            val segments = file[p + 26].toInt() and 0xFF
            val size = 27 + segments + (0 until segments).sumOf { file[p + 27 + it].toInt() and 0xFF }
            val page = file.copyOfRange(p, p + size)
            val stored = (0..3).fold(0) { acc, i -> acc or ((page[22 + i].toInt() and 0xFF) shl (8 * i)) }
            page.fill(0, 22, 26)
            assertEquals(OggOpus.crc(page), stored)
            val granule = (0..7).fold(0L) { acc, i -> acc or ((page[6 + i].toLong() and 0xFF) shl (8 * i)) }
            assertTrue(granule >= lastGranule)
            lastGranule = granule
            pages++
            p += size
            if (p == file.size) assertEquals(4, page[5].toInt())
        }
        assertEquals(file.size, p)
        assertEquals(480_312, lastGranule)
        assertTrue(pages > 5)
    }

    @Test fun `impossible durations are not believed`() {
        val file = OggOpus.write(List(10) { byteArrayOf((31 shl 3).toByte()) + ByteArray(40) }, 1, 312, 9_000)
        val last = (file.size - 27 downTo 0).first { String(file, it, 4) == "OggS" }
        for (granule in listOf(Long.MAX_VALUE, -5L, 1L shl 40)) {
            for (i in 0..7) file[last + 6 + i] = (granule ushr (8 * i)).toByte()
            assertEquals(-1, OggOpus.durationMs(file), "position $granule")
        }
    }

    @Test fun `the checksum matches the Ogg polynomial`() {
        // Known value of CRC-32/MPEG-2 style polynomial 0x04C11DB7, no reflection, initial value 0.
        assertEquals(0x04C11DB7, OggOpus.crc(byteArrayOf(1)))
    }
}

class GifDecoderTest {
    private fun gif(frames: List<BufferedImage>, delay: Int, disposal: String): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("gif").next()
        val out = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).use { stream ->
            writer.output = stream
            writer.prepareWriteSequence(null)
            for (frame in frames) {
                val metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier(frame), null)
                val root = metadata.getAsTree(metadata.nativeMetadataFormatName) as IIOMetadataNode
                val control = root.getElementsByTagName("GraphicControlExtension").item(0) as IIOMetadataNode
                control.setAttribute("delayTime", delay.toString())
                control.setAttribute("disposalMethod", disposal)
                metadata.setFromTree(metadata.nativeMetadataFormatName, root)
                writer.writeToSequence(IIOImage(frame, null, metadata), null)
            }
            writer.endWriteSequence()
        }
        return out.toByteArray()
    }

    private val palette = IntArray(256) { Color(it, 255 - it, (it * 7) % 256).rgb }.let { colors ->
        IndexColorModel(8, 256, colors, 0, false, -1, 0)
    }

    private fun noise(seed: Int) = BufferedImage(97, 61, BufferedImage.TYPE_BYTE_INDEXED, palette).also { image ->
        val random = Random(seed)
        for (y in 0 until 61) for (x in 0 until 97) image.raster.setSample(x, y, 0, if (x < 30) seed else random.nextInt(256))
    }

    @Test fun `frames match another decoder pixel by pixel`() {
        val images = List(4) { noise(it + 1) }
        val decoder = GifDecoder(gif(images, delay = 7, disposal = "none"))
        var index = 0
        decoder.decode { pixels, duration ->
            assertEquals(70, duration)
            val expected = images[index]
            for (y in 0 until 61) for (x in 0 until 97) assertEquals(expected.getRGB(x, y), pixels[y * 97 + x])
            index++
            true
        }
        assertEquals(4, index)
        assertEquals(97 to 61, decoder.width to decoder.height)
    }

    @Test fun `unspecified delays and truncated files`() {
        val bytes = gif(List(3) { noise(it + 1) }, delay = 0, disposal = "restoreToBackgroundColor")
        val durations = ArrayList<Int>()
        GifDecoder(bytes).decode { _, d -> durations.add(d) }
        assertEquals(listOf(100, 100, 100), durations)
        var frames = 0
        GifDecoder(bytes.copyOf(bytes.size / 2)).decode { _, _ -> frames++; true }
        assertTrue(frames in 1..2)
    }

    /** A few bytes per frame, each as large as the whole canvas. */
    private fun bomb(width: Int, height: Int, frames: Int): ByteArray {
        val size = byteArrayOf(width.toByte(), (width shr 8).toByte(), height.toByte(), (height shr 8).toByte())
        val frame = byteArrayOf(0x2C, 0, 0, 0, 0) + size + byteArrayOf(0, 2, 2, 0x4C, 0x01, 0)
        val palette = byteArrayOf(0, 0, 0, -1, -1, -1)
        return "GIF89a".toByteArray() + size + byteArrayOf(0x80.toByte(), 0, 0) + palette + List(frames) { frame }.reduce(ByteArray::plus) + 0x3B
    }

    @Test fun `a file is measured without drawing its frames`() {
        val bytes = gif(List(4) { noise(it + 1) }, delay = 7, disposal = "none")
        val drawn = ArrayList<Int>()
        val measured = ArrayList<Int>()
        GifDecoder(bytes).decode { _, ms -> drawn.add(ms) }
        GifDecoder(bytes).run {
            measure { measured.add(it) }
            assertEquals(97 to 61, width to height)
            // It can still be drawn afterwards.
            var frames = 0
            decode { pixels, _ -> pixels.any { it != 0 }.also { frames++ } }
            assertEquals(4, frames)
        }
        assertEquals(drawn, measured)

        // Drawing these would take minutes.
        val start = System.nanoTime()
        var frames = 0
        GifDecoder(bomb(3840, 2160, 3_000)).measure { ++frames > 0 }
        assertEquals(3_000, frames)
        assertTrue(System.nanoTime() - start < 2_000_000_000)
    }

    @Test fun `enormous canvases are rejected before taking memory`() {
        assertTrue(runCatching { GifDecoder(bomb(65_535, 65_535, 1)).decode { _, _ -> true } }.isFailure)
    }
}

class OutlineTest {
    @Test fun `the border has the requested radius in every direction`() {
        val size = 128
        val alpha = ByteArray(size * size)
        for (y in 0 until size) for (x in 0 until size) if (hypot(x - 64.0, y - 64.0) <= 20) alpha[y * size + x] = -1
        val out = ByteArray(size * size)
        Outline(size, size).grow(alpha, 12f, out)
        for (y in 0 until size) for (x in 0 until size) {
            val d = hypot(x - 64.0, y - 64.0)
            val value = out[y * size + x].toInt() and 0xFF
            if (d < 30.5) assertEquals(255, value, "inside at $x,$y")
            if (d > 33.5) assertEquals(0, value, "outside at $x,$y")
        }
    }

    @Test fun `an empty image has no border`() {
        val out = ByteArray(64 * 32) { 9 }
        Outline(64, 32).grow(ByteArray(64 * 32), 8f, out)
        assertTrue(out.all { it.toInt() == 0 })
    }
}

class PcmTest {
    private fun tone(seconds: Double, level: Double): ShortBuffer {
        val frames = (seconds * Pcm.SAMPLE_RATE).toInt()
        return ShortBuffer.wrap(ShortArray(frames * 2) { (sin((it / 2) * 0.05) * level * 32767).toInt().toShort() })
    }

    private val clip = AudioClip("a", "s", AudioOrigin.IMPORTED, outUs = 1_000_000)

    private fun ShortArray.peakBetween(fromUs: Long, toUs: Long): Int =
        (Pcm.framesFor(fromUs) * 2 until Pcm.framesFor(toUs) * 2).maxOf { abs(this[it].toInt()) }

    @Test fun `clips sound only where they are placed`() {
        val out = Pcm.mix(listOf(clip.copy(startUs = 500_000)), 2_000_000) { tone(1.0, 0.5) }
        assertEquals(Pcm.framesFor(2_000_000) * 2, out.size)
        assertEquals(0, out.peakBetween(0, 499_000))
        assertTrue(out.peakBetween(600_000, 1_400_000) in 16_000..16_500)
        assertEquals(0, out.peakBetween(1_501_000, 2_000_000))
    }

    @Test fun `volume, mute and speed`() {
        val half = Pcm.mix(listOf(clip.copy(volume = 0.5f)), 1_000_000) { tone(1.0, 0.5) }
        assertTrue(half.peakBetween(100_000, 900_000) in 8_000..8_300)
        assertTrue(Pcm.isSilent(Pcm.mix(listOf(clip.copy(muted = true)), 1_000_000) { tone(1.0, 0.5) }))
        val fast = Pcm.mix(listOf(clip.copy(speed = 2f)), 1_000_000) { tone(1.0, 0.5) }
        assertEquals(0, fast.peakBetween(501_000, 1_000_000))
    }

    @Test fun `overlapping loud clips never overflow`() {
        val loud = List(4) { clip.copy(id = "$it", volume = 2f) }
        val out = Pcm.mix(loud, 1_000_000) { tone(1.0, 0.9) }
        var largestJump = 0
        for (i in 2 until out.size step 2) largestJump = maxOf(largestJump, abs(out[i] - out[i - 2]))
        // An overflow would jump from one end of the range to the other.
        assertTrue(largestJump < 20_000, "jump of $largestJump")
    }

    @Test fun `quiet sounds are raised and loud ones lowered to the same level`() {
        fun level(input: Double): Double {
            val mono = Pcm.normalize(Pcm.toMono(tone(1.0, input).array()))
            return mono.maxOf { abs(it.toInt()) } / 32768.0
        }
        assertEquals(level(0.1), level(0.8), 0.02)
        assertTrue(Pcm.isSilent(Pcm.normalize(ShortArray(48_000))))
    }

    @Test fun `waveform follows the sound`() {
        val peaks = Pcm.peaks(tone(1.0, 0.5), 0, 96_000, 10)
        assertEquals(0.5f, peaks[0], 0.02f)
        assertEquals(0f, peaks[9])
    }
}
