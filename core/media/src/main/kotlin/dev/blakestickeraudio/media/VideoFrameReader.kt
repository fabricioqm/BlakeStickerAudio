package dev.blakestickeraudio.media

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TreeMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reads exact frames of a video, already rotated and scaled, using the phone's decoder.
 *
 * Moving forward is cheap; moving backwards decodes again from the previous key frame, keeping the frames it passes so
 * that playing a clip in reverse stays reasonable. All calls must come from the same thread.
 *
 * @param maxSide longest side of the delivered frames; videos are never enlarged
 */
class VideoFrameReader(file: File, maxSide: Int) : AutoCloseable {
    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    private val gl: GlSurface
    private val painter: TexturePainter
    private val texture: SurfaceTexture
    private val surface: Surface
    private val callbacks = HandlerThread("video-frames").apply { start() }
    private val frameReady = Semaphore(0)
    private val pixels: ByteBuffer
    private val rotation: Int

    val width: Int
    val height: Int
    val durationUs: Long

    private class Shown(val bitmap: Bitmap, val fromUs: Long, var untilUs: Long)

    private var current: Shown? = null
    private val passed = TreeMap<Long, Shown>()
    private var pendingBuffer = -1
    private var pendingUs = 0L
    private var fed = false
    private var inputDone = false
    private var outputDone = false
    private val info = MediaCodec.BufferInfo()

    init {
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
        } ?: throw IOException("El archivo no contiene video")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        rotation = format.intOr(MediaFormat.KEY_ROTATION, 0)
        durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0
        // Rotation is applied below, instead of leaving it to each manufacturer's decoder.
        format.setInteger(MediaFormat.KEY_ROTATION, 0)
        if (Build.VERSION.SDK_INT >= 31) {
            // Asks the decoder to convert HDR recordings to normal colors.
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }

        val sideways = rotation % 180 != 0
        val (codedWidth, codedHeight) = displaySize(format)
        val fullWidth = if (sideways) codedHeight else codedWidth
        val fullHeight = if (sideways) codedWidth else codedHeight
        val scale = min(1f, maxSide.toFloat() / max(fullWidth, fullHeight))
        width = max(2, (fullWidth * scale).roundToInt())
        height = max(2, (fullHeight * scale).roundToInt())

        gl = GlSurface.offScreen(width, height)
        gl.makeCurrent()
        painter = TexturePainter(external = true)
        texture = SurfaceTexture(painter.textureId)
        texture.setOnFrameAvailableListener({ frameReady.release() }, Handler(callbacks.looper))
        surface = Surface(texture)
        pixels = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())

        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, surface, null, 0)
        codec.start()
    }

    /** The frame on screen at [timeUs]. The bitmap belongs to the reader: do not modify or recycle it. */
    fun frameAt(timeUs: Long): Bitmap? {
        current?.let { if (timeUs >= it.fromUs && timeUs < it.untilUs) return it.bitmap }
        passed.floorEntry(timeUs)?.value?.let { if (timeUs < it.untilUs) return it.bitmap }

        val position = current?.fromUs
        val backwards = position != null && timeUs < position
        if (position == null || backwards || timeUs > position + FAR_AHEAD_US) {
            if (position != null || timeUs > 0) seek(timeUs)
        }
        passed.clear()
        var candidate = -1
        var candidateUs = 0L
        while (true) {
            val buffer = nextOutput() ?: break
            if (pendingUs > timeUs && (candidate >= 0 || current != null && !backwards)) break
            if (candidate >= 0) skip(candidate, candidateUs, pendingUs, keep = backwards)
            candidate = buffer
            candidateUs = pendingUs
            pendingBuffer = -1
            // The first frame may start slightly after zero: it is still the one to show.
            if (candidateUs > timeUs) break
        }
        if (candidate >= 0) {
            val until = if (pendingBuffer >= 0 || nextOutput() != null) pendingUs else Long.MAX_VALUE
            current = render(candidate)?.let { Shown(it, min(candidateUs, timeUs), until) } ?: current
        } else {
            current?.untilUs = if (pendingBuffer >= 0) pendingUs else Long.MAX_VALUE
        }
        return current?.bitmap
    }

    /**
     * Delivers every frame shown between two instants, in order. The bitmap given to [onFrame] is new each time and
     * belongs to the receiver. Return false to stop.
     */
    fun forEachFrame(fromUs: Long, toUs: Long, minGapUs: Long = 0, onFrame: (Bitmap, Long) -> Boolean) {
        seek(fromUs)
        var held = -1
        var heldUs = 0L
        var lastUs = Long.MIN_VALUE / 2

        fun deliver(): Boolean {
            val buffer = held
            held = -1
            if (buffer < 0) return true
            val shownUs = max(heldUs, fromUs)
            if (shownUs - lastUs < minGapUs) {
                codec.releaseOutputBuffer(buffer, false)
                return true
            }
            lastUs = shownUs
            return onFrame(render(buffer) ?: return true, shownUs)
        }

        while (true) {
            val buffer = nextOutput() ?: break
            val timeUs = pendingUs
            if (timeUs >= toUs) break
            pendingBuffer = -1
            if (timeUs <= fromUs) {
                // Only the last frame before the start is on screen when the range begins.
                if (held >= 0) codec.releaseOutputBuffer(held, false)
            } else if (!deliver()) {
                codec.releaseOutputBuffer(buffer, false)
                return
            }
            held = buffer
            heldUs = timeUs
        }
        deliver()
    }

    override fun close() {
        runCatching { codec.stop() }
        codec.release()
        extractor.release()
        surface.release()
        texture.release()
        gl.release()
        callbacks.quitSafely()
        passed.clear()
        current = null
    }

    private fun seek(timeUs: Long) {
        // Flushing a decoder that has received nothing yet would discard the video header given when configuring it.
        if (fed) codec.flush()
        pendingBuffer = -1
        inputDone = false
        outputDone = false
        current = null
        extractor.seekTo(timeUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        frameReady.drainPermits()
    }

    /** Decodes until there is a frame waiting in [pendingBuffer]. Returns null at the end of the video. */
    private fun nextOutput(): Int? {
        if (pendingBuffer >= 0) return pendingBuffer
        var idle = 0
        while (!outputDone) {
            if (!inputDone) feed()
            val index = codec.dequeueOutputBuffer(info, if (inputDone) 10_000 else 2_000)
            if (index >= 0) {
                idle = 0
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                if (info.size == 0) {
                    codec.releaseOutputBuffer(index, false)
                    continue
                }
                pendingBuffer = index
                pendingUs = info.presentationTimeUs
                return index
            } else if (index == MediaCodec.INFO_TRY_AGAIN_LATER && ++idle > 1_500) {
                throw IOException("El decodificador de video no responde")
            }
        }
        return null
    }

    private fun feed() {
        while (true) {
            val index = codec.dequeueInputBuffer(0)
            if (index < 0) return
            val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
            if (size < 0) {
                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputDone = true
                return
            }
            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
            fed = true
            extractor.advance()
        }
    }

    private fun skip(buffer: Int, fromUs: Long, untilUs: Long, keep: Boolean) {
        if (!keep) {
            codec.releaseOutputBuffer(buffer, false)
            return
        }
        val bitmap = render(buffer) ?: return
        passed[fromUs] = Shown(bitmap, fromUs, untilUs)
        while (passed.size > MAX_PASSED) passed.pollFirstEntry()
    }

    private fun render(buffer: Int): Bitmap? {
        codec.releaseOutputBuffer(buffer, true)
        if (!frameReady.tryAcquire(2, TimeUnit.SECONDS)) return null
        gl.makeCurrent()
        texture.updateTexImage()
        val matrix = FloatArray(16)
        texture.getTransformMatrix(matrix)
        // glReadPixels starts at the bottom row and bitmaps at the top one, so the picture is drawn upside down.
        val orientation = TexturePainter.flipVertical()
        if (rotation != 0) {
            Matrix.translateM(orientation, 0, 0.5f, 0.5f, 0f)
            // Negative because the flip above is applied after this rotation.
            Matrix.rotateM(orientation, 0, -rotation.toFloat(), 0f, 0f, 1f)
            Matrix.translateM(orientation, 0, -0.5f, -0.5f, 0f)
        }
        val combined = FloatArray(16)
        Matrix.multiplyMM(combined, 0, matrix, 0, orientation, 0)
        painter.draw(width, height, combined)
        pixels.rewind()
        GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        pixels.rewind()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            copyPixelsFromBuffer(pixels)
            setHasAlpha(false)
        }
    }

    companion object {
        private const val FAR_AHEAD_US = 2_000_000L
        private const val MAX_PASSED = 24

        /** Visible size of the picture: decoders may work with a slightly larger area. */
        internal fun displaySize(format: MediaFormat): Pair<Int, Int> {
            if (format.containsKey("crop-right") && format.containsKey("crop-bottom")) {
                val w = format.getInteger("crop-right") - format.intOr("crop-left", 0) + 1
                val h = format.getInteger("crop-bottom") - format.intOr("crop-top", 0) + 1
                if (w > 0 && h > 0) return w to h
            }
            return format.getInteger(MediaFormat.KEY_WIDTH) to format.getInteger(MediaFormat.KEY_HEIGHT)
        }
    }
}

internal fun MediaFormat.intOr(key: String, default: Int): Int =
    if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(default) else default
