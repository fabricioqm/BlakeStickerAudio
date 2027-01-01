package dev.blakestickeraudio.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import dev.blakestickeraudio.codec.LightEdges
import dev.blakestickeraudio.codec.OggOpus
import dev.blakestickeraudio.codec.Pcm
import dev.blakestickeraudio.codec.Webp
import dev.blakestickeraudio.model.ExportSettings
import dev.blakestickeraudio.model.SteadyProgress
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.WhatsAppRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Result of exporting a sticker, with the values really used, which may be lower than the ones requested. */
class StickerFile(
    val webp: ByteArray,
    val animated: Boolean,
    val durationMs: Int,
    val frameCount: Int,
    val quality: Int,
    val fps: Int,
    /** False when it could not be made small enough for WhatsApp. */
    val fits: Boolean,
)

class SoundFile(val opus: ByteArray, val durationMs: Int, val wasCut: Boolean)

/**
 * Turns a project into final files. Every function must run on a single thread of its own, because it owns video decoders
 * and OpenGL contexts while it works.
 */
class ProjectExporter(private val context: Context, private val workspace: ProjectWorkspace) {
    private val size = WhatsAppRules.STICKER_SIZE

    /** @param timeUs instant of the project to capture */
    suspend fun staticSticker(project: StickerProject, settings: ExportSettings, timeUs: Long = 0): StickerFile {
        val picture = ProjectAssets(context, workspace, exporting = true).use { assets ->
            StickerFrame(project, ProjectRenderer(assets)).draw(timeUs)
        }
        currentCoroutineContext().ensureActive()
        val limit = WhatsAppRules.STATIC_MAX_BYTES
        if (settings.quality >= 100) {
            val exact = FramePreparer.compress(picture, Bitmap.CompressFormat.WEBP_LOSSLESS, 100)
            if (exact.size <= limit || !settings.autoFit) return StickerFile(exact, false, 0, 1, 100, 0, exact.size <= limit)
        }
        var quality = settings.quality.coerceIn(1, 100)
        var data = FramePreparer.compress(picture, Bitmap.CompressFormat.WEBP_LOSSY, quality)
        while (settings.autoFit && data.size > limit && quality > 5) {
            quality = max(5, quality - 7)
            data = FramePreparer.compress(picture, Bitmap.CompressFormat.WEBP_LOSSY, quality)
        }
        return StickerFile(data, false, 0, 1, quality, 0, data.size <= limit)
    }

    /** Animated if something moves, and if not a normal image: WhatsApp wants it that way, and its size limit is also different. */
    suspend fun sticker(project: StickerProject, settings: ExportSettings, onAttempt: (Int) -> Unit = {}, onProgress: (Float) -> Unit = {}): StickerFile =
        (if (Timeline.isStill(project)) null else animatedSticker(project, settings, onAttempt, onProgress).takeIf { it.animated }) ?: staticSticker(project, settings)

    /**
     * Animated sticker: one animation cycle, 10 seconds at most. With automatic fitting on, it first lowers the quality
     * and only then the frame rate. [ExportSettings.smooth] decides how far the quality can go down before that.
     *
     * @param onAttempt called with 1, 2, 3… each time it tries other settings to fit in WhatsApp
     * @param onProgress from 0 to 1, or [SteadyProgress.UNKNOWN] during those attempts
     */
    suspend fun animatedSticker(
        project: StickerProject, settings: ExportSettings, onAttempt: (Int) -> Unit = {}, onProgress: (Float) -> Unit,
    ): StickerFile {
        val durationUs = min(Timeline.cycleUs(project), WhatsAppRules.MAX_ANIMATION_MS * 1000L)
        val fps = project.fps.coerceIn(1, 60)
        val progress = SteadyProgress(onProgress)
        val raw = File(workspace.workDir, "export.raw")
        try {
            val assets = ProjectAssets(context, workspace, exporting = true)
            val grid = try { assets.frameGrid(project) } catch (e: Throwable) { assets.close(); throw e }
            val times = grid.timesUs.filter { it < durationUs }.toLongArray()
            return RawFrames(raw, size, times.size).use { frames ->
                val drawing = progress.stage(0.6f)
                assets.use {
                    val frame = StickerFrame(project, ProjectRenderer(assets))
                    for ((index, time) in times.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        frames.put(index, frame.draw(time))
                        drawing((index + 1f) / times.size)
                    }
                }
                fit(frames, times, durationUs, fps, grid.followsAnimation, settings, onAttempt, progress.stage(1f))
            }
        } finally {
            raw.delete()
        }
    }

    /** Chooses the frame rate and the quality. Drawing is the slow part: every rate is tried with the frames already drawn. */
    private suspend fun fit(
        frames: RawFrames, times: LongArray, durationUs: Long, fps: Int, followsAnimation: Boolean, settings: ExportSettings, onAttempt: (Int) -> Unit, onProgress: (Float) -> Unit,
    ): StickerFile {
        val limit = WhatsAppRules.ANIMATED_MAX_BYTES
        var rate = fps
        var quality = settings.quality.coerceIn(1, 100)
        var parts = frames.changes(times.indices.toList(), times, durationUs)
        var attempt = 0
        fun tryAgain() {
            onAttempt(++attempt)
            onProgress(SteadyProgress.UNKNOWN)
        }
        if (settings.autoFit) {
            val slower = (if (settings.smooth) SMOOTH_RATES else LOWER_RATES).filter { it < fps }.iterator()
            while (true) {
                currentCoroutineContext().ensureActive()
                tryAgain()
                val estimated = largestQuality(frames, parts, quality, (limit * 0.95f).toInt())
                // Below this quality, fewer frames look better than worse ones. Unless it is the frames that matter.
                if (estimated >= (if (frames.lightEdges) MIN_QUALITY else MIN_GOOD_QUALITY) || estimated == quality) {
                    quality = estimated
                    break
                }
                if (settings.smooth && !frames.lightEdges) {
                    frames.lightEdges = true
                    continue
                }
                if (!slower.hasNext()) {
                    quality = estimated
                    break
                }
                val before = parts.size
                while (slower.hasNext() && parts.size == before) {
                    rate = slower.next()
                    val kept = if (followsAnimation) Timeline.everyFew(times, durationUs, rate) else Timeline.framesAt(times.size, fps, rate)
                    if (followsAnimation) rate = min(rate, Math.round(kept.size * 1_000_000.0 / durationUs).toInt().coerceAtLeast(1))
                    parts = frames.changes(kept, times, durationUs)
                }
            }
        }
        // The estimate is almost always right. When it is not, what is left cannot be known.
        var report = onProgress
        while (true) {
            val data = assemble(frames, parts, quality, report)
            val fits = data.size <= limit
            if (fits || !settings.autoFit || quality <= 1) {
                return StickerFile(data, parts.size > 1, parts.sumOf { it.durationMs }, parts.size, quality, rate, fits)
            }
            quality = max(1, min(quality - 2, (quality * 0.85f).toInt()))
            tryAgain()
            report = { onProgress(SteadyProgress.UNKNOWN) }
        }
    }

    /** Estimates the size from a few frames, to avoid encoding the whole animation many times. */
    private suspend fun largestQuality(frames: RawFrames, parts: List<Part>, wanted: Int, limit: Int): Int {
        val samples = if (parts.size <= SAMPLES) parts else List(SAMPLES) { parts[it * (parts.size - 1) / (SAMPLES - 1)] }.distinct()
        suspend fun estimate(quality: Int): Float =
            encodeAll(frames, samples, quality) {}.sumOf { it.data.size } * (parts.size.toFloat() / samples.size) + parts.size * 24f

        if (estimate(wanted) <= limit) return wanted
        var low = 1
        var high = wanted
        while (high - low > 3) {
            val middle = (low + high) / 2
            if (estimate(middle) <= limit) low = middle else high = middle
        }
        return low
    }

    private suspend fun assemble(frames: RawFrames, parts: List<Part>, quality: Int, onProgress: (Float) -> Unit): ByteArray =
        Webp.writeAnimation(size, size, encodeAll(frames, parts, quality, onProgress))

    private suspend fun encodeAll(
        frames: RawFrames, parts: List<Part>, quality: Int, onProgress: (Float) -> Unit,
    ): List<Webp.Frame> = coroutineScope {
        val workers = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        val result = ArrayList<Webp.Frame>(parts.size)
        for (group in parts.chunked(workers)) {
            ensureActive()
            result += group.map { part ->
                async(Dispatchers.Default) {
                    val format = if (quality >= 100) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
                    val still = FramePreparer.compress(frames.bitmap(part.index), format, quality)
                    Webp.Frame(0, 0, size, size, part.durationMs, blend = false, disposeToBackground = false, data = Webp.frameData(still))
                }
            }.awaitAll()
            onProgress(result.size.toFloat() / parts.size)
        }
        result
    }

    /** The project's sound for a sticker, or null if there is none. */
    fun stickerSound(project: StickerProject, settings: ExportSettings): SoundFile? {
        val end = Timeline.audioEndUs(project)
        if (end <= 0) return null
        // One hundredth of a second below the limit, so rounding never exceeds it.
        val limitUs = WhatsAppRules.SOUND_MAX_MS * 1000L - 10_000
        val mixed = Pcm.toMono(workspace.mix(project.audio, min(end, limitUs)))
        if (Pcm.isSilent(mixed)) return null
        val sound = if (settings.normalizeSound) Pcm.normalize(mixed) else mixed
        val opus = AudioEncoder.stickerSound(sound)
        val duration = OggOpus.durationMs(opus)
        if (duration <= 0) throw IOException("El sonido creado no es válido")
        return SoundFile(opus, duration, wasCut = end > limitUs)
    }

    /** Video with the look of a sticker and its sound, for sharing anywhere. */
    suspend fun video(project: StickerProject, settings: ExportSettings, target: File, onProgress: (Float) -> Unit) {
        val short = settings.videoSize
        val ratio = project.canvas.width / project.canvas.height
        val width = even(if (ratio >= 1) short * ratio else short.toFloat())
        val height = even(if (ratio >= 1) short.toFloat() else short / ratio)
        val fps = settings.videoFps
        val durationUs = Timeline.totalUs(project)
        val times = Timeline.frameTimes(durationUs, fps)
        val sound = if (Timeline.audioEndUs(project) > 0) {
            workspace.mix(project.audio, durationUs).takeUnless { Pcm.isSilent(it) }
                ?.let { AudioEncoder.encode(it, Pcm.CHANNELS, MediaFormat.MIMETYPE_AUDIO_AAC, 160_000) }
        } else {
            null
        }

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, (width * height * fps * settings.videoQuality.bitsPerPixel).toInt().coerceIn(500_000, 16_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, target.name + ".tmp")
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var gl: GlSurface? = null
        var muxer: MediaMuxer? = null
        var started = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val input = codec.createInputSurface()
            val surface = GlSurface.forEncoder(input, width, height).also { gl = it }
            codec.start()
            val output = MediaMuxer(temporary.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            surface.makeCurrent()
            val painter = TexturePainter(external = false)
            val flip = TexturePainter.flipVertical()
            val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val opaque = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val opaqueCanvas = Canvas(opaque)
            var track = -1
            val info = MediaCodec.BufferInfo()

            fun drain(untilEnd: Boolean) {
                var idle = 0
                while (true) {
                    val index = codec.dequeueOutputBuffer(info, if (untilEnd) 10_000 else 0)
                    if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (!untilEnd) return
                        if (++idle > 500) throw IOException("El codificador de video no responde")
                    } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = output.addTrack(codec.outputFormat)
                        val soundTrack = sound?.let { output.addTrack(it.format) }
                        output.start()
                        started = true
                        if (sound != null && soundTrack != null) writeSound(output, soundTrack, sound)
                    } else if (index >= 0) {
                        idle = 0
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            output.writeSampleData(track, codec.getOutputBuffer(index)!!, info)
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }

            ProjectAssets(context, workspace, exporting = true).use { assets ->
                val renderer = ProjectRenderer(assets)
                for ((index, time) in times.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    renderer.render(project, time, frame)
                    opaqueCanvas.drawColor(settings.videoBackground or (0xFF shl 24))
                    opaqueCanvas.drawBitmap(frame, 0f, 0f, null)
                    // Video decoders switch OpenGL contexts while rendering.
                    surface.makeCurrent()
                    painter.upload(opaque)
                    painter.draw(width, height, flip)
                    surface.present(time)
                    drain(untilEnd = false)
                    onProgress((index + 1f) / times.size)
                }
            }
            surface.makeCurrent()
            codec.signalEndOfInputStream()
            drain(untilEnd = true)
            output.stop()
            started = false
            output.release()
            muxer = null
            target.delete()
            if (!temporary.renameTo(target)) throw IOException("No se pudo guardar el video")
        } finally {
            if (started) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { codec.stop() }
            codec.release()
            gl?.release()
            temporary.delete()
        }
    }

    private fun writeSound(muxer: MediaMuxer, track: Int, sound: EncodedAudio) {
        val info = MediaCodec.BufferInfo()
        for (i in sound.packets.indices) {
            info.set(0, sound.packets[i].size, sound.timesUs[i], MediaCodec.BUFFER_FLAG_KEY_FRAME)
            muxer.writeSampleData(track, ByteBuffer.wrap(sound.packets[i]), info)
        }
    }

    private fun even(value: Float) = (value / 2).roundToInt() * 2

    /**
     * A picture of the animation and how long it is seen. It is always whole: the format allows keeping only the area that
     * changes, but whoever shows the sticker smaller, which is always, rounds the position of each area on its own, and a
     * still drawing jumps by a pixel from one frame to the next.
     */
    private class Part(val index: Int, val durationMs: Int)

    /** Draws the project centered in WhatsApp's 512 x 512 square, whatever the proportions of its canvas. */
    private inner class StickerFrame(private val project: StickerProject, private val renderer: ProjectRenderer) {
        private val inner = project.canvas.let { canvas ->
            val scale = size / max(canvas.width, canvas.height)
            Bitmap.createBitmap((canvas.width * scale).roundToInt(), (canvas.height * scale).roundToInt(), Bitmap.Config.ARGB_8888)
        }
        private val square = if (inner.width == size && inner.height == size) inner else Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)

        fun draw(timeUs: Long): Bitmap {
            renderer.render(project, timeUs, inner)
            if (square !== inner) {
                square.eraseColor(0)
                Canvas(square).drawBitmap(inner, (size - inner.width) / 2f, (size - inner.height) / 2f, null)
            }
            return square
        }
    }

    /** Uncompressed frames kept in a file instead of memory: 10 seconds take around 150 MB. */
    private class RawFrames(file: File, private val side: Int, count: Int) : AutoCloseable {
        /** Hand out the frames with an outline that takes less space. */
        @Volatile var lightEdges = false

        private val frameBytes = side * side * 4
        private val access: RandomAccessFile
        private val pixels: IntBuffer
        private val map: ByteBuffer

        init {
            file.parentFile?.mkdirs()
            access = RandomAccessFile(file, "rw")
            access.setLength(frameBytes.toLong() * count)
            map = access.channel.map(FileChannel.MapMode.READ_WRITE, 0, access.length()).order(ByteOrder.nativeOrder())
            pixels = map.asIntBuffer()
        }

        private var current = IntArray(side * side)
        private var previous = IntArray(side * side)

        /** Frames go in order. */
        fun put(index: Int, bitmap: Bitmap) {
            bitmap.copyPixelsToBuffer(IntBuffer.wrap(current))
            if (index > 0) Grain.settle(previous, current, side)
            val target = pixels.duplicate()
            target.position(index * side * side)
            target.put(current)
            current = previous.also { previous = current }
        }

        private fun pixels(frame: Int): IntBuffer {
            val view = pixels.duplicate()
            view.position(frame * side * side)
            view.limit(view.position() + side * side)
            return view.slice()
        }

        /** Of the frames [shown], joins the identical ones that follow each other. */
        fun changes(shown: List<Int>, times: LongArray, durationUs: Long): List<Part> {
            val parts = ArrayList<Part>()
            var start = 0
            fun close(end: Int) {
                val from = times[shown[start]] / 1000
                val to = (if (end < shown.size) times[shown[end]] else durationUs) / 1000
                parts += Part(shown[start], max(WhatsAppRules.MIN_FRAME_MS, (to - from).toInt()))
            }
            for (index in 1 until shown.size) {
                if (pixels(shown[index - 1]) == pixels(shown[index])) continue
                close(index)
                start = index
            }
            close(shown.size)
            return parts
        }

        fun bitmap(index: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val stored = pixels(index)
            bitmap.copyPixelsFromBuffer(if (lightEdges) IntBuffer.wrap(IntArray(side * side).also { stored.get(it); LightEdges.apply(it, side) }) else stored)
            return bitmap
        }

        override fun close() = access.close()
    }

    companion object {
        private const val SAMPLES = 8
        private const val MIN_GOOD_QUALITY = 30

        /** At the size of a chat, a picture in movement still looks clean with this one. */
        private const val MIN_QUALITY = 4
        private val LOWER_RATES = listOf(15, 12, 10, 8, 6)

        /** Closer to each other: none is given up that could have been kept. */
        private val SMOOTH_RATES = listOf(24, 20, 18, 15, 13, 12, 11, 10, 9, 8, 7, 6)

        /** Pack icon shown in WhatsApp's sticker tray: a small PNG below 50 KB. */
        fun trayIcon(sticker: Bitmap): ByteArray {
            val side = WhatsAppRules.TRAY_SIZE
            val icon = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val scale = min(side.toFloat() / sticker.width, side.toFloat() / sticker.height)
            val w = sticker.width * scale
            val h = sticker.height * scale
            // Halving first keeps small icons sharp.
            var source = sticker
            while (source.width > side * 2 && source.height > side * 2) {
                source = Bitmap.createScaledBitmap(source, source.width / 2, source.height / 2, true)
            }
            Canvas(icon).drawBitmap(source, null, RectF((side - w) / 2, (side - h) / 2, (side + w) / 2, (side + h) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
            return FramePreparer.compress(icon, Bitmap.CompressFormat.PNG, 100)
        }
    }
}
