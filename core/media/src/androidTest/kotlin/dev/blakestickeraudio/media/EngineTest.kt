package dev.blakestickeraudio.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.drawable.AnimatedImageDrawable
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.blakestickeraudio.codec.OggOpus
import dev.blakestickeraudio.codec.Pcm
import dev.blakestickeraudio.codec.Webp
import dev.blakestickeraudio.model.ImageLayer
import dev.blakestickeraudio.model.Layer
import dev.blakestickeraudio.model.ShapeKind
import dev.blakestickeraudio.model.ShapeLayer
import dev.blakestickeraudio.model.FadeSpec
import dev.blakestickeraudio.model.FadeSide
import dev.blakestickeraudio.model.CropSpec
import dev.blakestickeraudio.model.CutoutOptions
import dev.blakestickeraudio.model.CropShape
import dev.blakestickeraudio.model.AudioClip
import dev.blakestickeraudio.model.AudioOrigin
import dev.blakestickeraudio.model.CanvasSpec
import dev.blakestickeraudio.model.ExportSettings
import dev.blakestickeraudio.model.LoopMode
import dev.blakestickeraudio.model.MediaSource
import dev.blakestickeraudio.model.Motion
import dev.blakestickeraudio.model.OutlineSpec
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.model.SourceKind
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.TextLayer
import dev.blakestickeraudio.model.Transform
import dev.blakestickeraudio.model.VisualClip
import dev.blakestickeraudio.model.WhatsAppRules
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** End-to-end tests of the engine with the device's real encoders and decoders. */
@RunWith(AndroidJUnit4::class)
class EngineTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "engine-test")
    private val reader = SafeReader(context)
    private val intake = MediaIntake(reader)
    private val workspace = ProjectWorkspace(File(root, "project"), File(root, "work"), reader)
    private val exporter = ProjectExporter(context, workspace)
    private val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)

    @Before fun setUp() {
        root.deleteRecursively()
        workspace.sourcesDir.mkdirs()
        workspace.masksDir.mkdirs()
        workspace.workDir.mkdirs()
    }

    @After fun tearDown() { root.deleteRecursively() }

    private fun file(name: String) = File(workspace.sourcesDir, name)

    private fun png(name: String, width: Int, height: Int, draw: (Canvas) -> Unit): MediaSource {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap))
        FileOutputStream(file(name)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return MediaSource(name, SourceKind.IMAGE, name, name, "image/png", width, height)
    }

    /** 44.1 kHz mono, so that resampling and channel conversion are exercised too. */
    private fun wav(name: String, seconds: Int): MediaSource {
        val rate = 44_100
        val data = ByteBuffer.allocate(44 + rate * seconds * 2).order(ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36 + rate * seconds * 2).put("WAVEfmt ".toByteArray()).putInt(16)
        data.putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        data.put("data".toByteArray()).putInt(rate * seconds * 2)
        for (i in 0 until rate * seconds) data.putShort((sin(2 * PI * 440 * i / rate) * 12_000).toInt().toShort())
        file(name).writeBytes(data.array())
        return MediaSource(name, SourceKind.AUDIO, name, name, "audio/wav", durationUs = seconds * 1_000_000L, hasAudio = true)
    }

    /** One second of each color, with a white square at the top left to check the orientation. */
    private fun slides(seconds: Int = 1, withSound: Boolean = true): StickerProject {
        val images = colors.mapIndexed { i, color ->
            png("c$i.png", 512, 512) {
                it.drawColor(color)
                it.drawRect(0f, 0f, 128f, 128f, Paint().apply { this.color = Color.WHITE })
            }
        }
        val sound = wav("tone.wav", 3 * seconds)
        return StickerProject(
            id = "p", name = "P", mode = ProjectMode.ANIMATED, createdAt = 0, updatedAt = 0,
            sources = images + sound,
            clips = images.map { VisualClip(id = it.id, sourceId = it.id, windowOutUs = seconds * 1_000_000L, outUs = seconds * 1_000_000L) },
            audio = if (withSound) listOf(AudioClip("a", sound.id, AudioOrigin.IMPORTED, outUs = sound.durationUs)) else emptyList(),
        )
    }

    private fun assertColor(expected: Int, bitmap: Bitmap, x: Float, y: Float, what: String) {
        val actual = bitmap.getPixel((x * (bitmap.width - 1)).toInt(), (y * (bitmap.height - 1)).toInt())
        val distance = maxOf(
            abs(Color.red(expected) - Color.red(actual)), abs(Color.green(expected) - Color.green(actual)),
            abs(Color.blue(expected) - Color.blue(actual)),
        )
        assertTrue(distance < 40, "$what: expected ${Integer.toHexString(expected)} but was ${Integer.toHexString(actual)}")
    }

    private fun exportVideo(project: StickerProject = slides(), name: String = "out.mp4"): File = runBlocking {
        workspace.prepare(project)
        file(name).also { exporter.video(project, ExportSettings(videoSize = 480, videoFps = 30), it) {} }
    }

    @Test fun videoRoundTrip() {
        val video = exportVideo()
        val info = runBlocking { intake.accept(video) }
        assertEquals(SourceKind.VIDEO, info.kind)
        assertTrue(info.hasAudio)
        assertEquals(480 to 480, info.width to info.height)
        assertEquals(3_000_000.0, info.durationUs.toDouble(), 60_000.0)

        VideoFrameReader(video, 240).use { reader ->
            assertEquals(240 to 240, reader.width to reader.height)
            // Forward, backwards and far jumps.
            for (second in listOf(0, 1, 2, 1, 0, 2)) {
                val frame = assertNotNull(reader.frameAt(second * 1_000_000L + 500_000))
                assertColor(colors[second], frame, 0.7f, 0.7f, "second $second")
                assertColor(Color.WHITE, frame, 0.1f, 0.1f, "corner in second $second")
            }
            assertColor(Color.RED, assertNotNull(reader.frameAt(960_000)), 0.7f, 0.7f, "just before the change")
            assertColor(Color.GREEN, assertNotNull(reader.frameAt(1_001_000)), 0.7f, 0.7f, "just after the change")
            for (step in 29 downTo 0) {
                val expected = colors[step / 10]
                assertColor(expected, assertNotNull(reader.frameAt(step * 100_000L + 50_000)), 0.7f, 0.7f, "reverse $step")
            }
            val times = ArrayList<Long>()
            reader.forEachFrame(500_000, 1_500_000) { _, t -> times.add(t) }
            assertTrue(times.size in 29..32, "frames: ${times.size}")
            assertEquals(500_000, times.first())
            assertEquals(times.sorted(), times)
        }
    }

    @Test fun rotatedVideosAreShownUpright() {
        val video = exportVideo()
        for (degrees in listOf(90, 180, 270)) {
            val rotated = file("r$degrees.mp4")
            remux(video, rotated, degrees)
            // Reference: Android's own (slow) frame extraction, which applies the rotation.
            val expected = MediaMetadataRetriever().use {
                it.setDataSource(rotated.path)
                assertNotNull(it.getFrameAtTime(1_500_000, MediaMetadataRetriever.OPTION_CLOSEST))
            }
            VideoFrameReader(rotated, 480).use { reader ->
                val actual = assertNotNull(reader.frameAt(1_500_000))
                for ((x, y) in listOf(0.1f to 0.1f, 0.9f to 0.1f, 0.1f to 0.9f, 0.9f to 0.9f)) {
                    val color = expected.getPixel((x * (expected.width - 1)).toInt(), (y * (expected.height - 1)).toInt())
                    assertColor(color, actual, x, y, "$degrees degrees at $x,$y")
                }
            }
        }
    }

    private fun remux(source: File, target: File, degrees: Int) {
        val extractor = MediaExtractor().apply { setDataSource(source.path) }
        val muxer = MediaMuxer(target.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString("mime")!!.startsWith("video/") }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        muxer.setOrientationHint(degrees)
        val out = muxer.addTrack(format)
        muxer.start()
        val buffer = ByteBuffer.allocate(1 shl 20)
        val info = MediaCodec.BufferInfo()
        while (true) {
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            info.set(0, size, extractor.sampleTime, flags)
            muxer.writeSampleData(out, buffer, info)
            extractor.advance()
        }
        muxer.stop()
        muxer.release()
        extractor.release()
    }

    @Test fun animatedStickerRespectsWhatsApp() = runBlocking {
        val project = slides().copy(
            layers = listOf(TextLayer("t", "¡Hola!", Transform(cy = 0.8f), motion = Motion.PULSE)),
        )
        workspace.prepare(project)
        val sticker = exporter.animatedSticker(project, ExportSettings()) {}
        val info = assertNotNull(Webp.parse(sticker.webp))
        assertTrue(info.isAnimated && sticker.fits)
        assertEquals(512 to 512, info.width to info.height)
        assertEquals(3_000.0, info.durationMs.toDouble(), 5.0)
        // Frames that only bring the area that changes are placed each with its own rounding when shown smaller: the drawing jumps.
        assertTrue(info.frames.size > 3 && info.frames.all { it.x == 0 && it.y == 0 && it.width == 512 && it.height == 512 })
        val facts = WhatsAppRules.StickerFacts(true, info.width, info.height, sticker.webp.size.toLong(), info.durationMs, info.frames.minOf { it.durationMs })
        assertEquals(emptyList(), WhatsAppRules.check(facts))

        // Android's own decoder must accept it as an animation…
        assertTrue(ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(sticker.webp))) is AnimatedImageDrawable)
        // …and importing it again must give the same pictures.
        val again = file("again.webp").apply { writeBytes(sticker.webp) }
        assertEquals(SourceKind.ANIMATION, intake.accept(again).kind)
        val store = File(workspace.workDir, "again.bsf")
        FramePreparer.prepare(reader, again, SourceKind.ANIMATION, 0, 3_000_000, store) {}
        assertNotNull(FrameStore.open(store)).use { frames ->
            for (second in 0..2) {
                val frame = assertNotNull(frames.bitmap(frames.indexAt(second * 1_000_000L + 500_000)))
                assertColor(colors[second], frame, 0.9f, 0.4f, "sticker second $second")
                assertColor(Color.WHITE, frame, 0.1f, 0.1f, "sticker corner $second")
            }
        }
    }

    @Test fun heavyAnimationsAreFittedTo500Kb() = runBlocking {
        val noise = (0 until 12).map { n ->
            png("n$n.png", 512, 512) { canvas ->
                val random = java.util.Random(n.toLong())
                val paint = Paint()
                for (i in 0 until 6_000) {
                    paint.color = random.nextInt() or (0xFF shl 24)
                    val x = random.nextInt(512).toFloat()
                    val y = random.nextInt(512).toFloat()
                    canvas.drawRect(x, y, x + 14, y + 14, paint)
                }
            }
        }
        val project = slides(withSound = false).copy(
            sources = noise, loop = LoopMode.PING_PONG,
            clips = noise.map { VisualClip(id = it.id, sourceId = it.id, windowOutUs = 200_000, outUs = 200_000) },
        )
        val seen = ArrayList<Float>()
        val started = SystemClock.elapsedRealtime()
        val attempts = ArrayList<Int>()
        val sticker = exporter.animatedSticker(project, ExportSettings(quality = 90), { attempts += it }) { seen += it }
        Log.i("EngineTest", "heavy animation: ${SystemClock.elapsedRealtime() - started} ms, ${sticker.fps} fps, quality ${sticker.quality}")
        val known = seen.filter { it >= 0 }
        assertEquals(known.sorted(), known, "the progress goes back")
        assertEquals(1f, known.last())
        assertTrue(seen.any { it < 0 }, "finding what fits has no known progress")
        assertTrue(attempts.size > 1)
        assertEquals((1..attempts.size).toList(), attempts)
        assertTrue(sticker.fps < project.fps, "it must need a lower frame rate: ${sticker.fps}")
        assertTrue(sticker.fits && sticker.webp.size <= WhatsAppRules.ANIMATED_MAX_BYTES, "size ${sticker.webp.size}")
        assertTrue(sticker.quality < 90)
        assertEquals(4_800.0, assertNotNull(Webp.parse(sticker.webp)).durationMs.toDouble(), 200.0)
    }

    /** A cut-out subject that moves: its outline alone takes a good part of each frame, and does not depend on the quality. */
    private fun dancer(seconds: Int, fps: Int): StickerProject {
        val frames = (0 until seconds * fps).map { n ->
            png("d$n.png", 512, 512) { canvas ->
                val random = java.util.Random(5)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                canvas.rotate(12 * sin(n * 2 * PI / (seconds * fps)).toFloat(), 256f, 480f)
                canvas.translate(0f, (n % 9).toFloat())
                for (i in 0 until 70) canvas.drawCircle(120f + random.nextInt(270), 60f + random.nextInt(390), 18f + random.nextInt(26), paint.apply { color = random.nextInt() or (0xFF shl 24) })
                for (i in 0 until 50) canvas.drawLine(130f + random.nextInt(250), 70f + random.nextInt(370), 130f + random.nextInt(250), 70f + random.nextInt(370), paint.apply { color = random.nextInt() or (0xFF shl 24); strokeWidth = 2f })
            }
        }
        val each = 1_000_000L / fps
        return slides(withSound = false).copy(sources = frames, fps = fps, clips = frames.map { VisualClip(id = it.id, sourceId = it.id, windowOutUs = each, outUs = each) })
    }

    @Test fun framesAreKeptWhenTheyComeFirst() = runBlocking {
        val project = dancer(seconds = 3, fps = 15)
        val sharp = exporter.animatedSticker(project, ExportSettings()) {}
        val smooth = exporter.animatedSticker(project, ExportSettings(smooth = true)) {}
        fun StickerFile.described() = "$fps fps, $frameCount frames, quality $quality, ${webp.size / 1024} KB"
        Log.i("EngineTest", "sharp: ${sharp.described()}; smooth: ${smooth.described()}")
        assertTrue(sharp.fits && smooth.fits)
        assertTrue(sharp.fps < 15 && sharp.quality >= 30, "without frames to give up there is nothing to compare: ${sharp.described()}")
        assertEquals(45, smooth.frameCount, smooth.described())
        assertEquals(15, smooth.fps)
        assertEquals(sharp.durationMs.toDouble(), smooth.durationMs.toDouble(), 5.0)
        val info = assertNotNull(Webp.parse(smooth.webp))
        assertTrue(info.hasAlpha && info.frames.all { it.width == 512 && it.height == 512 })

        // It is still the same picture, in its place and as transparent.
        fun first(file: StickerFile) = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(file.webp))) { decoder, _, _ -> decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
        val (a, b) = first(sharp) to first(smooth)
        var apart = 0L
        for (y in 0 until 512 step 3) for (x in 0 until 512 step 3) apart += abs(Color.alpha(a.getPixel(x, y)) - Color.alpha(b.getPixel(x, y)))
        assertTrue(apart / (171.0 * 171) < 3, "the outline has moved: ${apart / (171.0 * 171)}")
    }

    @Test fun whatAlreadyFitsIsTheSameEitherWay() = runBlocking {
        val project = dancer(seconds = 1, fps = 8)
        val sharp = exporter.animatedSticker(project, ExportSettings()) {}
        assertTrue(sharp.fits && sharp.fps == 8)
        assertTrue(sharp.webp.contentEquals(exporter.animatedSticker(project, ExportSettings(smooth = true)) {}.webp))
    }

    @Test fun staticStickerKeepsTransparencyAndBorder() = runBlocking {
        val circle = png("circle.png", 800, 800) {
            it.drawCircle(400f, 400f, 200f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLUE })
        }
        val project = StickerProject(
            id = "s", name = "S", mode = ProjectMode.STATIC, createdAt = 0, updatedAt = 0, canvas = CanvasSpec(),
            sources = listOf(circle), clips = listOf(VisualClip(id = "c", sourceId = circle.id, windowOutUs = 1, outUs = 1)),
            outline = OutlineSpec(enabled = true, width = 20f),
        )
        val sticker = exporter.staticSticker(project, ExportSettings())
        assertTrue(sticker.fits && !sticker.animated)
        val bitmap = BitmapFactory.decodeByteArray(sticker.webp, 0, sticker.webp.size)
        assertEquals(512 to 512, bitmap.width to bitmap.height)
        assertEquals(0, Color.alpha(bitmap.getPixel(5, 5)))
        assertColor(Color.BLUE, bitmap, 0.5f, 0.5f, "center")
        // The circle ends 128 pixels from the center and the border 20 pixels later.
        assertColor(Color.WHITE, bitmap, 0.5f + 138f / 512, 0.5f, "border")
        assertEquals(255, Color.alpha(bitmap.getPixel(256 + 138, 256)))
        assertEquals(0, Color.alpha(bitmap.getPixel(256 + 155, 256)))
        val icon = ProjectExporter.trayIcon(bitmap)
        assertTrue(icon.size < WhatsAppRules.TRAY_MAX_BYTES)
    }

    @Test fun stickerSoundsRespectWhatsApp() {
        val sound = wav("long.wav", 14)
        val project = slides().copy(
            sources = listOf(sound), audio = listOf(AudioClip("a", sound.id, AudioOrigin.IMPORTED, outUs = sound.durationUs)),
        )
        AudioDecoder.decode(file(sound.fileName), workspace.pcmFile(sound.id))
        assertEquals(14 * 48_000.0, assertNotNull(workspace.openPcm(sound.id)).limit() / 2.0, 200.0)

        val result = assertNotNull(exporter.stickerSound(project, ExportSettings()))
        assertTrue(result.wasCut)
        assertTrue(result.durationMs in 9_900..WhatsAppRules.SOUND_MAX_MS)
        assertTrue(result.opus.size <= 100 * 1024, "size ${result.opus.size}")

        val opus = file("sound.opus").apply { writeBytes(result.opus) }
        assertEquals(SourceKind.AUDIO, runBlocking { intake.accept(opus) }.kind)
        // Decoding it again must give the same tone, without gaps: 440 cycles per second.
        val decoded = File(workspace.workDir, "decoded.pcm")
        AudioDecoder.decode(opus, decoded)
        val pcm = assertNotNull(AudioDecoder.open(decoded))
        assertEquals(OggOpus.durationMs(result.opus) * 48.0, pcm.limit() / 2.0, 2_000.0)
        var crossings = 0
        for (i in 48_000 until 96_000) if (pcm.get(i * 2) < 0 && pcm.get(i * 2 + 2) >= 0) crossings++
        assertEquals(440.0, crossings.toDouble(), 2.0)
        val level = Pcm.peaks(pcm, 48_000, 432_000, 8)
        assertTrue(level.all { it > 0.1f }, level.joinToString())
    }

    @Test fun backgroundIsRemovedOnTheDevice() {
        val picture = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        canvas.drawColor(Color.rgb(120, 170, 120))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(200, 60, 40)
        canvas.drawCircle(450f, 300f, 170f, paint)
        paint.color = Color.BLACK
        canvas.drawCircle(390f, 260f, 22f, paint)
        canvas.drawCircle(510f, 260f, 22f, paint)
        BackgroundRemover(context).use { remover ->
            val started = SystemClock.elapsedRealtime()
            val mask = remover.cutout(picture, 600).mask()
            val precise = SystemClock.elapsedRealtime()
            val quick = assertNotNull(remover.frameCutout(picture, 600)).mask(CutoutOptions(strength = 0.7f))
            Log.i("EngineTest", "Background: picture ${precise - started} ms, frame ${SystemClock.elapsedRealtime() - precise} ms")
            for ((name, result) in listOf("picture" to mask, "frame" to quick)) {
                assertEquals(600 to 400, result.width to result.height, name)
                fun alpha(x: Int, y: Int) = result.alpha[y * result.width + x].toInt() and 0xFF
                assertTrue(alpha(300, 200) > 200, "$name, subject: ${alpha(300, 200)}")
                assertTrue(alpha(10, 10) < 30 && alpha(590, 390) < 30, "$name, background")
            }
            assertFailsWith<NoSubjectException> { remover.cutout(Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888), 300) }
        }
    }

    /** The grain of a GIF changes in every frame, but the outline of what does not move must not. */
    @Test fun theOutlineOfAnAnimationDoesNotTremble() {
        val random = java.util.Random(9)
        val store = File(workspace.workDir, "grain.bsf")
        FrameStore.Writer(store, 300, 240).use { writer ->
            for (k in 0 until 8) {
                val picture = Bitmap.createBitmap(300, 240, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(picture)
                canvas.drawColor(Color.rgb(120, 170, 120))
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                paint.color = Color.rgb(200, 60, 40)
                canvas.drawCircle(150f, 120f, 70f, paint)
                paint.color = Color.BLACK
                canvas.drawCircle(125f, if (k < 4) 100f else 106f, 9f, paint)
                canvas.drawCircle(175f, 100f, 9f, paint)
                val pixels = IntArray(300 * 240).also { picture.getPixels(it, 0, 300, 0, 0, 300, 240) }
                for (i in pixels.indices) {
                    val grain = random.nextInt(9) - 4
                    fun tone(shift: Int) = ((pixels[i] shr shift and 0xFF) + grain).coerceIn(0, 255) shl shift
                    pixels[i] = (0xFF shl 24) or tone(16) or tone(8) or tone(0)
                }
                picture.setPixels(pixels, 0, 300, 0, 0, 300, 240)
                writer.add(k * 50_000L, FramePreparer.compress(picture, Bitmap.CompressFormat.PNG, 100))
            }
            writer.finish(400_000)
        }
        val frames = assertNotNull(FrameStore.open(store))
        val part = workspace.maskFile("part.bsf")
        val whole = workspace.maskFile("whole.bsf")
        BackgroundRemover(context).use { remover ->
            val masker = FrameMasker(remover, 300)
            val seen = ArrayList<Float>()
            runBlocking {
                masker.write(frames, FrameMasker.framesToMask(frames, true, 100_000L until 300_000, 100_000, 66_666), CutoutOptions(), null, part, 300_000)
                assertNotNull(FrameStore.open(part)).use { known ->
                    assertEquals(listOf(100_000L, 150_000, 200_000, 250_000), known.timesUs.toList())
                    masker.write(frames, FrameMasker.framesToMask(frames, true, 0L until 400_000, 0, 66_666), CutoutOptions(), known, whole, 400_000) { seen += it }
                }
            }
            assertEquals(seen.sorted(), seen)
            assertEquals(1f, seen.last(), 0.001f)
        }
        frames.use {
            assertNotNull(FrameStore.open(whole)).use { masks ->
                assertEquals(frames.timesUs.toList(), masks.timesUs.toList(), "one mask for each frame")
                assertEquals(400_000L, masks.endUs)
                val alphas = List(masks.count) { masks.mask(it) }
                for ((before, after) in alphas.zipWithNext()) {
                    val changed = before.indices.count { abs((before[it].toInt() and 0xFF) - (after[it].toInt() and 0xFF)) > 40 }
                    assertTrue(changed < 60, "$changed points of the outline change in a frame")
                }
                assertTrue(alphas.all { it[120 * 300 + 150].toInt() and 0xFF > 200 && it[5 * 300 + 5].toInt() and 0xFF < 30 })
                assertNotNull(FrameStore.open(part)).use { assertTrue(it.mask(1).contentEquals(alphas[3]), "the masks that were already made are kept") }
            }
        }
    }

    /** Half of the picture is masked out: it must be transparent in the final result, in stills and in videos. */
    @Test fun masksReachTheResult() {
        val image = png("red.png", 400, 400) { it.drawColor(Color.RED) }
        val half = Mask(200, 200, ByteArray(200 * 200) { if (it % 200 < 100) 0 else -1 })
        Masks.save(half, workspace.maskFile("still.bsf"))
        val still = VisualClip(id = "s", sourceId = image.id, windowOutUs = 1_000_000, outUs = 1_000_000, maskFile = "still.bsf")
        val video = exportVideo()
        val source = MediaSource("out", SourceKind.VIDEO, video.name, "out", width = 480, height = 480, durationUs = 3_000_000)
        FrameStore.Writer(workspace.maskFile("frames.bsf"), 200, 200).use {
            it.addMask(0, half.alpha)
            it.finish(3_000_000)
        }
        val moving = VisualClip(id = "v", sourceId = source.id, windowOutUs = 1_000_000, outUs = 1_000_000, frameMasksFile = "frames.bsf")
        val project = slides().copy(sources = listOf(image, source), clips = listOf(still, moving), audio = emptyList())
        runBlocking { workspace.prepare(project) }
        for (exporting in listOf(false, true)) ProjectAssets(context, workspace, exporting).use { assets ->
            val out = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
            for (time in listOf(500_000L, 1_500_000L)) {
                ProjectRenderer(assets).render(project, time, out)
                assertEquals(0, Color.alpha(out.getPixel(40, 128)), "removed side at $time, exporting $exporting")
                assertEquals(255, Color.alpha(out.getPixel(215, 128)), "kept side at $time, exporting $exporting")
                assertColor(Color.RED, out, 0.84f, 0.5f, "kept side at $time, exporting $exporting")
            }
        }
    }

    /** Fading is part of the clip and of the superimposed images, in the preview and in the exported files. */
    @Test fun fadedEdgesReachTheResult() {
        val image = png("red.png", 400, 400) { it.drawColor(Color.RED) }
        val still = VisualClip(id = "s", sourceId = image.id, windowOutUs = 1_000_000, outUs = 1_000_000)
        fun picture(clip: VisualClip, layers: List<ImageLayer> = emptyList(), exporting: Boolean): Bitmap {
            val project = slides().copy(sources = listOf(image), clips = listOf(clip), layers = layers, audio = emptyList())
            runBlocking { workspace.prepare(project) }
            return ProjectAssets(context, workspace, exporting).use { assets ->
                Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).also { ProjectRenderer(assets).render(project, 0, it) }
            }
        }
        for (exporting in listOf(false, true)) {
            val all = picture(still.copy(fade = FadeSpec(0.5f)), exporting = exporting)
            val line = (0..128).map { Color.alpha(all.getPixel(it, 128)) }
            assertTrue(line.first() < 6 && line.last() > 250, "$line")
            assertEquals(line.sorted(), line)
            assertTrue(line.zipWithNext().all { (a, b) -> b - a < 12 }, "smooth: $line")

            val top = picture(still.copy(fade = FadeSpec(1f, FadeSide.TOP)), exporting = exporting)
            assertTrue(Color.alpha(top.getPixel(128, 2)) < 6 && Color.alpha(top.getPixel(2, 252)) > 249)
            // Upside down, the side that is seen above is still the one that vanishes.
            val flipped = picture(still.copy(fade = FadeSpec(1f, FadeSide.TOP), transform = Transform(flipV = true)), exporting = exporting)
            assertTrue(Color.alpha(flipped.getPixel(128, 2)) < 6 && Color.alpha(flipped.getPixel(2, 252)) > 249)

            val round = picture(still.copy(fade = FadeSpec(0.4f, FadeSide.LEFT), crop = CropSpec(shape = CropShape.CIRCLE)), exporting = exporting)
            assertEquals(0, Color.alpha(round.getPixel(8, 8)), "outside the crop nothing appears")
            assertTrue(Color.alpha(round.getPixel(6, 128)) < 20 && Color.alpha(round.getPixel(240, 128)) > 250)

            val layer = ImageLayer("l", image.id, Transform(scale = 1f), fade = FadeSpec(0.5f))
            val over = picture(still.copy(opacity = 0f), listOf(layer), exporting)
            assertTrue(Color.alpha(over.getPixel(1, 128)) < 6 && Color.alpha(over.getPixel(128, 128)) > 250)
        }
    }

    @Test fun theBorderVanishesWithWhatItSurrounds() {
        val image = png("red.png", 400, 400) { it.drawColor(Color.RED) }
        fun picture(fade: FadeSpec, layers: List<Layer> = emptyList()): Bitmap {
            val still = VisualClip(id = "s", sourceId = image.id, windowOutUs = 1_000_000, outUs = 1_000_000, transform = Transform(scale = 0.75f), fade = fade)
            val project = slides().copy(
                sources = listOf(image), clips = listOf(still), layers = layers, audio = emptyList(), outline = OutlineSpec(enabled = true, width = 24f),
            )
            runBlocking { workspace.prepare(project) }
            return ProjectAssets(context, workspace, exporting = true).use { assets ->
                Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).also { ProjectRenderer(assets).render(project, 0, it) }
            }
        }
        // The picture goes from 32 to 224 and its border, of 12, from 20 to 236.
        val down = picture(FadeSpec(0.6f, FadeSide.BOTTOM))
        for ((x, name) in listOf(26 to "border", 128 to "picture")) {
            val column = (40..255).map { Color.alpha(down.getPixel(x, it)) }
            assertTrue(column.first() == 255 && column.last() == 0, "$name: $column")
            assertTrue(column.zipWithNext().all { (a, b) -> b <= a + 1 && a - b < 9 }, "$name vanishes little by little: $column")
        }
        assertEquals(Color.WHITE, down.getPixel(128, 26))
        for (y in 40..200) down.getPixel(128, y).let {
            if (Color.alpha(it) > 60) assertTrue(Color.red(it) > 245 && Color.green(it) < 16, "no white shows through at $y: ${Integer.toHexString(it)}")
        }

        // What is placed over the part that vanished keeps its own border.
        val shape = ShapeLayer("c", ShapeKind.SQUARE, Transform(cy = 0.85f), color = Color.BLUE, strokeWidth = 0f, size = 80f)
        val over = picture(FadeSpec(1f, FadeSide.BOTTOM), listOf(shape))
        assertEquals(Color.BLUE, over.getPixel(128, 217))
        for ((x, y) in listOf(102 to 217, 154 to 217, 128 to 243)) assertEquals(255, Color.alpha(over.getPixel(x, y)), "$x,$y")

        // Fading all around, the picture melts into the border and leaves nothing outside it.
        val all = picture(FadeSpec(1f))
        for (at in 22..128) assertEquals(255, Color.alpha(all.getPixel(at, 128)), "$at")
        for (at in 0..18) assertEquals(0, Color.alpha(all.getPixel(at, 128)), "$at")
        val green = (34..128).map { Color.green(all.getPixel(it, 128)) }
        assertTrue(green.first() > 245 && green.last() < 10 && green.zipWithNext().all { (a, b) -> a - b in -2..10 }, "$green")
    }
}
