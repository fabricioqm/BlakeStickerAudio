package dev.blakestickeraudio.media

import android.graphics.Bitmap
import dev.blakestickeraudio.codec.Webp
import dev.blakestickeraudio.model.FileType
import dev.blakestickeraudio.model.SourceKind
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Every file from outside goes through here before the app uses it.
 *
 * - What is not a picture, a video or a sound is refused, whatever its name says.
 * - Photos are opened in an isolated process and written again from their pixels. The app only ever opens that copy, in
 *   which nothing hidden in the original remains: neither traps nor the place where the photo was taken.
 * - HEIC and AVIF photos are opened by the same Android service as videos, and also written again.
 * - GIFs are read by the app's own decoder, and animated WebP by the isolated process, frame by frame.
 * - Videos and sounds are opened by Android, which already does it in isolated processes of its own.
 */
class MediaIntake(private val reader: SafeReader) {

    /** Finds out what a file just copied contains. If it is a photo, a clean copy takes its place. */
    suspend fun accept(file: File): MediaInfo = when (val type = typeOf(file)) {
        FileType.FOREIGN -> throw UnsupportedMediaException("Ese archivo no es una foto, un video ni un sonido, aunque su nombre lo parezca")
        FileType.GIF -> MediaProbe.gif(file).let { if (it.kind == SourceKind.IMAGE) rebuild(file) else it }
        FileType.WEBP -> MediaProbe.webp(file).let { if (it.kind == SourceKind.IMAGE) rebuild(file) else it }
        FileType.OTHER -> MediaProbe.tracks(file)
        else -> rebuild(file, type)
    }

    /** Replaces a photo with a copy made from its pixels, no larger than what the app uses. */
    suspend fun rebuild(file: File, type: FileType = typeOf(file)): MediaInfo {
        val picture = if (type == FileType.HEIF) {
            // Android opens these in the same service as videos, apart from the app and out of reach of an isolated process.
            runCatching { StillImages.load(file, StillImages.MAX_SIDE) }.getOrNull()
        } else {
            reader.open { it.picture(file, StillImages.MAX_SIDE) }
        } ?: throw UnsupportedMediaException("La imagen está dañada o su formato no se puede abrir")
        val jpeg = type == FileType.JPEG || type == FileType.HEIF && !picture.hasAlpha()
        val copy = File(file.parentFile, "${file.name}.tmp")
        try {
            FileOutputStream(copy).use { out ->
                // Without loss, except for photos that already had it.
                if (jpeg) picture.compress(Bitmap.CompressFormat.JPEG, 97, out) else picture.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (!copy.renameTo(file)) throw IOException("No se pudo guardar la imagen")
        } finally {
            copy.delete()
        }
        return MediaInfo(SourceKind.IMAGE, if (jpeg) "image/jpeg" else "image/png", picture.width, picture.height)
    }

    /**
     * Which of these WebP stickers open whole. They are not written again: WhatsApp needs them small, and doing it would
     * spoil them, so the isolated process tries them first.
     */
    suspend fun usable(stickers: List<ByteArray>): List<Boolean> = reader.open { session ->
        stickers.chunked(PictureReaderService.PARALLEL).flatMap { group ->
            try {
                coroutineScope { group.map { async { session.opens(it) } }.awaitAll() }
            } catch (_: UnsafeMediaException) {
                // One of them brought down the process with all of them inside: one at a time, only that one is left out.
                group.map { sticker -> try { session.opens(sticker) } catch (_: UnsafeMediaException) { false } }
            }
        }
    }

    fun isVideo(file: File): Boolean = typeOf(file) == FileType.OTHER && runCatching { MediaProbe.tracks(file).kind == SourceKind.VIDEO }.getOrDefault(false)

    private fun typeOf(file: File): FileType {
        val head = file.inputStream().use { input -> ByteArray(FileType.HEAD).let { it.copyOf(input.read(it).coerceAtLeast(0)) } }
        if (head.size < 12) throw UnsupportedMediaException("El archivo está vacío o dañado")
        return FileType.of(head)
    }
}
