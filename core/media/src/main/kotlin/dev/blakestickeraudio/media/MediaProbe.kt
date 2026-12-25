package dev.blakestickeraudio.media

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import dev.blakestickeraudio.codec.GifDecoder
import dev.blakestickeraudio.codec.Webp
import dev.blakestickeraudio.model.SourceKind
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/** What a file really contains, whatever its name or declared type says. */
data class MediaInfo(
    val kind: SourceKind,
    val mimeType: String,
    val width: Int = 0,
    val height: Int = 0,
    val durationUs: Long = 0,
    val hasAudio: Boolean = false,
)

class UnsupportedMediaException(message: String) : IOException(message)

object MediaProbe {
    /** Animations are read whole into memory; anything larger is not a sticker source. */
    private const val MAX_ANIMATION_BYTES = 80L * 1024 * 1024

    /** Frames and pixels of a whole animation. They let through ten minutes of any normal GIF. */
    private const val MAX_FRAMES = 10_000
    private const val MAX_TOTAL_PIXELS = 8_000_000_000L

    /** A few kilobytes can declare thousands of enormous frames, which would keep the phone busy for hours. */
    internal fun checkAnimation(width: Int, height: Int, frames: Int) {
        val pixels = width.toLong() * height
        if (pixels > GifDecoder.MAX_PIXELS || frames > MAX_FRAMES || pixels * frames > MAX_TOTAL_PIXELS) throw UnsupportedMediaException("La animación es demasiado grande")
    }

    fun probe(file: File): MediaInfo {
        val head = file.inputStream().use { input -> ByteArray(64).let { it.copyOf(input.read(it).coerceAtLeast(0)) } }
        if (head.size < 12) throw UnsupportedMediaException("El archivo está vacío o dañado")
        if (String(head, 0, 3, Charsets.US_ASCII) == "GIF") return probeGif(file)
        if (Webp.isWebp(head)) {
            val info = Webp.parse(readAnimation(file)) ?: throw UnsupportedMediaException("El archivo WebP está dañado")
            if (info.isAnimated) checkAnimation(info.width, info.height, info.frames.size)
            return MediaInfo(
                kind = if (info.isAnimated && info.frames.size > 1) SourceKind.ANIMATION else SourceKind.IMAGE,
                mimeType = "image/webp",
                width = info.width,
                height = info.height,
                durationUs = if (info.isAnimated) info.durationMs * 1000L else 0,
            )
        }
        probeImage(file)?.let { return it }
        return probeTracks(file)
    }

    private fun probeGif(file: File): MediaInfo {
        val decoder = GifDecoder(readAnimation(file))
        var frames = 0
        var duration = 0L
        decoder.measure { ms ->
            frames++
            duration += ms * 1000L
            frames <= MAX_FRAMES
        }
        checkAnimation(decoder.width, decoder.height, frames)
        if (frames == 0) throw UnsupportedMediaException("El GIF está dañado")
        val kind = if (frames > 1) SourceKind.ANIMATION else SourceKind.IMAGE
        return MediaInfo(kind, "image/gif", decoder.width, decoder.height, if (frames > 1) duration else 0)
    }

    private fun probeImage(file: File): MediaInfo? = runCatching {
        var result: MediaInfo? = null
        // Decoding a tiny version is the only way to get the size with the photo's rotation applied.
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            result = MediaInfo(SourceKind.IMAGE, info.mimeType, info.size.width, info.size.height)
            decoder.setTargetSampleSize(max(1, max(info.size.width, info.size.height) / 64))
        }
        result
    }.getOrNull()

    private fun probeTracks(file: File): MediaInfo {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            var video: MediaFormat? = null
            var audio: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (video == null && mime.startsWith("video/")) video = format
                if (audio == null && mime.startsWith("audio/")) audio = format
            }
            val main = video ?: audio ?: throw UnsupportedMediaException("Este formato no se puede abrir en este teléfono")
            var duration = if (main.containsKey(MediaFormat.KEY_DURATION)) main.getLong(MediaFormat.KEY_DURATION) else 0
            if (duration <= 0) duration = containerDurationUs(file)
            if (duration <= 0) throw UnsupportedMediaException("No se puede leer la duración del archivo")
            val mime = main.getString(MediaFormat.KEY_MIME).orEmpty()
            if (video == null) return MediaInfo(SourceKind.AUDIO, mime, durationUs = duration, hasAudio = true)
            val (w, h) = VideoFrameReader.displaySize(video)
            val sideways = video.intOr(MediaFormat.KEY_ROTATION, 0) % 180 != 0
            return MediaInfo(
                SourceKind.VIDEO, mime, if (sideways) h else w, if (sideways) w else h, duration, hasAudio = audio != null,
            )
        } catch (e: UnsupportedMediaException) {
            throw e
        } catch (e: Exception) {
            throw UnsupportedMediaException("Este formato no se puede abrir en este teléfono")
        } finally {
            extractor.release()
        }
    }

    private fun containerDurationUs(file: File): Long = runCatching {
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(file.path)
            (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0) * 1000
        }
    }.getOrDefault(0)

    internal fun readAnimation(file: File): ByteArray {
        if (file.length() > MAX_ANIMATION_BYTES) throw UnsupportedMediaException("La animación es demasiado grande")
        return file.readBytes()
    }
}

object StillImages {
    /** Decodes an image with its rotation applied, never larger than [maxSide]. */
    fun load(file: File, maxSide: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
            val longest = max(info.size.width, info.size.height)
            if (longest > maxSide) {
                val scale = maxSide.toFloat() / longest
                decoder.setTargetSize(
                    max(1, (info.size.width * scale).roundToInt()), max(1, (info.size.height * scale).roundToInt()),
                )
            }
        }.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }
}
