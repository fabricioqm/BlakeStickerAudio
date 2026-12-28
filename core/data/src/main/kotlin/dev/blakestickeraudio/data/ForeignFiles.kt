package dev.blakestickeraudio.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream

/** Where an entry of a zip goes, and how large it can be. */
internal class Unpacked(val file: File, val maxBytes: Long)

/**
 * Unpacks a zip that anyone may have made. What it says about itself is not trusted: only the entries that [accept]
 * gives a place to are written, and everything counts for the limits, also what is skipped, because a few kilobytes can
 * expand to fill the phone or keep it busy for hours.
 */
internal fun InputStream.unpack(maxBytes: Long, maxEntries: Int, onProgress: () -> Unit = {}, accept: (name: String) -> Unpacked?) {
    ZipInputStream(buffered()).use { zip ->
        var left = maxBytes
        var entries = 0
        while (true) {
            val entry = zip.nextEntry ?: break
            if (++entries > maxEntries) throw IOException("El archivo tiene demasiados elementos")
            val place = if (entry.isDirectory) null else accept(entry.name)
            left -= if (place == null) {
                zip.copyLimited(Nowhere, left, onProgress)
            } else {
                place.file.parentFile?.mkdirs()
                FileOutputStream(place.file).use { zip.copyLimited(it, minOf(left, place.maxBytes), onProgress) }
            }
        }
    }
}

enum class DocumentKind { PACK, PROJECT, BACKUP }

/** Tells the app's own files apart by their first elements, whatever their name. */
fun InputStream.documentKind(): DocumentKind = ZipInputStream(buffered()).use { zip ->
    var entries = 0
    while (entries < 4) {
        val entry = zip.nextEntry ?: break
        entries++
        if (entry.name == Backup.FILE) return DocumentKind.BACKUP
        if (entry.name == ProjectRepository.FILE) return DocumentKind.PROJECT
        zip.copyLimited(Nowhere, StickerLibrary.MAX_IMPORT)
    }
    if (entries == 0) throw IOException("No es un paquete de stickers, un proyecto ni una copia de seguridad")
    DocumentKind.PACK
}

/** Copies everything, unless it is more than [limit]. [onProgress] can stop it by throwing. */
internal fun InputStream.copyLimited(output: OutputStream, limit: Long, onProgress: () -> Unit = {}): Long {
    val buffer = ByteArray(1 shl 16)
    var total = 0L
    while (true) {
        onProgress()
        val n = read(buffer)
        if (n < 0) return total
        total += n
        if (total > limit) throw IOException("El archivo es demasiado grande")
        output.write(buffer, 0, n)
    }
}

/** Android has its own only since version 13. */
internal object Nowhere : OutputStream() {
    override fun write(b: Int) = Unit
    override fun write(b: ByteArray, off: Int, len: Int) = Unit
}
