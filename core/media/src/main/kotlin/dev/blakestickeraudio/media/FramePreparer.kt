package dev.blakestickeraudio.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import dev.blakestickeraudio.codec.GifDecoder
import dev.blakestickeraudio.codec.Webp
import dev.blakestickeraudio.model.SourceKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Prepares the frames of a video or animation for editing.
 *
 * Animations are stored whole and without loss, so they are also used to export. Videos are stored small, only for the
 * preview: exporting always goes back to the original file.
 */
object FramePreparer {
    const val VIDEO_PREVIEW_SIDE = 640
    private const val SHORT_CLIP_US = 15_000_000L

    suspend fun prepare(
        source: File, kind: SourceKind, fromUs: Long, toUs: Long, target: File, onProgress: (Float) -> Unit,
    ) = coroutineScope {
        when (kind) {
            SourceKind.VIDEO -> video(this, source, fromUs, toUs, target, onProgress)
            SourceKind.ANIMATION -> animation(this, source, target, onProgress)
            else -> error("Nothing to prepare")
        }
    }

    private fun video(
        scope: CoroutineScope, source: File, fromUs: Long, toUs: Long, target: File, onProgress: (Float) -> Unit,
    ) {
        VideoFrameReader(source, VIDEO_PREVIEW_SIDE).use { reader ->
            FrameStore.Writer(target, reader.width, reader.height).use { writer ->
                val queue = Queue(scope, writer)
                // Only the preview is limited to about 30 frames per second, and only for long clips.
                val gap = if (toUs - fromUs > SHORT_CLIP_US) 30_000L else 15_000L
                reader.forEachFrame(fromUs, toUs, gap) { bitmap, timeUs ->
                    scope.ensureActive()
                    queue.add(timeUs) { compress(bitmap, Bitmap.CompressFormat.JPEG, 88) }
                    onProgress(((timeUs - fromUs).toFloat() / (toUs - fromUs)).coerceIn(0f, 1f))
                    true
                }
                queue.drain()
                writer.finish(toUs)
            }
        }
    }

    private fun animation(scope: CoroutineScope, source: File, target: File, onProgress: (Float) -> Unit) {
        val data = MediaProbe.readAnimation(source)
        if (Webp.isWebp(data)) webp(scope, data, target, onProgress) else gif(scope, data, target, onProgress)
    }

    private fun gif(scope: CoroutineScope, data: ByteArray, target: File, onProgress: (Float) -> Unit) {
        // The size is needed before writing.
        val decoder = GifDecoder(data)
        var frames = 0
        decoder.measure { ++frames > 0 }
        val width = decoder.width
        val height = decoder.height
        MediaProbe.checkAnimation(width, height, frames)
        FrameStore.Writer(target, width, height).use { writer ->
            val queue = Queue(scope, writer)
            var timeUs = 0L
            decoder.decode { pixels, ms ->
                scope.ensureActive()
                val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
                queue.add(timeUs) { compress(bitmap, Bitmap.CompressFormat.PNG, 100) }
                timeUs += ms * 1000L
                onProgress(-1f)
                true
            }
            queue.drain()
            writer.finish(timeUs)
        }
    }

    private fun webp(scope: CoroutineScope, data: ByteArray, target: File, onProgress: (Float) -> Unit) {
        val info = Webp.parse(data) ?: throw UnsupportedMediaException("El archivo WebP está dañado")
        MediaProbe.checkAnimation(info.width, info.height, info.frames.size)
        val canvasBitmap = Bitmap.createBitmap(info.width, info.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        val clear = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        FrameStore.Writer(target, info.width, info.height).use { writer ->
            val queue = Queue(scope, writer)
            var timeUs = 0L
            info.frames.forEachIndexed { index, frame ->
                scope.ensureActive()
                val still = Webp.toStillImage(frame)
                val left = frame.x.toFloat()
                val top = frame.y.toFloat()
                if (!frame.blend) canvas.drawRect(left, top, left + frame.width, top + frame.height, clear)
                picture(still)?.let { canvas.drawBitmap(it, left, top, null) }
                val copy = canvasBitmap.copy(Bitmap.Config.ARGB_8888, false)
                queue.add(timeUs) { compress(copy, Bitmap.CompressFormat.PNG, 100) }
                if (frame.disposeToBackground) canvas.drawRect(left, top, left + frame.width, top + frame.height, clear)
                timeUs += frame.durationMs.coerceAtLeast(10) * 1000L
                onProgress((index + 1f) / info.frames.size)
            }
            queue.drain()
            writer.finish(timeUs)
        }
    }

    /** The picture inside a frame says its own size, which may not be the one the animation declares. */
    private fun picture(still: ByteArray): Bitmap? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(still, 0, still.size, size)
        if (size.outWidth <= 0 || size.outHeight <= 0 || size.outWidth.toLong() * size.outHeight > GifDecoder.MAX_PIXELS) return null
        return BitmapFactory.decodeByteArray(still, 0, still.size)
    }

    internal fun compress(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int): ByteArray =
        ByteArrayOutputStream(bitmap.width * bitmap.height / 4).also { bitmap.compress(format, quality, it) }.toByteArray()

    /** Compresses frames on several cores while keeping their order and a bounded amount of memory. */
    private class Queue(private val scope: CoroutineScope, private val writer: FrameStore.Writer) {
        private val pending = ArrayDeque<Pair<Long, Deferred<ByteArray>>>()

        fun add(timeUs: Long, work: () -> ByteArray) {
            if (pending.size >= PARALLEL) writeFirst()
            pending += timeUs to scope.async(Dispatchers.Default) { work() }
        }

        fun drain() {
            while (pending.isNotEmpty()) writeFirst()
        }

        private fun writeFirst() {
            val (timeUs, job) = pending.removeFirst()
            writer.add(timeUs, runBlocking { job.await() })
        }

        private companion object {
            const val PARALLEL = 6
        }
    }
}
