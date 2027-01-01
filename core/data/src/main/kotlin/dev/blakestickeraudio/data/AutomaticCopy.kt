package dev.blakestickeraudio.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import dev.blakestickeraudio.media.room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * A safety copy that the app keeps up to date by itself in the Downloads folder, where it stays if the app is uninstalled.
 * It needs no permission: Android lets every app write its own files there. After installing the app again those files are
 * no longer its own, so it can neither find nor replace them: the user picks the copy, as any other.
 */
class AutomaticCopy(
    private val context: Context, private val backup: Backup, private val library: StickerLibrary, private val projects: ProjectRepository,
    private val settings: SettingsRepository,
) {
    private val resolver = context.contentResolver
    private val writing = Mutex()

    /** Something was made or changed since the last copy. With nothing in the app there is nothing to keep, and a good copy to lose. */
    suspend fun isDue(): Boolean = settings.current().let { it.automaticCopy && !backup.isEmpty() && (it.copyContents != contents() || find(it.copyId) == null) }

    /** Writes the new copy whole and only then removes the previous one. Does nothing if that one is still good. */
    suspend fun update() = withContext(Dispatchers.IO) {
        writing.withLock {
            if (!isDue()) return@withLock
            val contents = contents()
            try {
                // Only what the copy takes, and something left over for the phone.
                if (runCatching { context.filesDir.room() }.getOrDefault(0) < (library.storageBytes() + projects.storageBytes()) * 11 / 10) throw NoRoom()
                val id = write()
                settings.update { it.copy(copyId = id, copyContents = contents, lastCopy = System.currentTimeMillis(), copyProblem = false) }
                deleteOthers(id)
            } catch (e: NoRoom) {
                settings.update { it.copy(copyProblem = true) }
            }
        }
    }

    private class NoRoom : IOException("No queda espacio en el teléfono")

    private suspend fun write(): Long {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$NAME ${LocalDateTime.now().format(MOMENT)}.${Backup.EXTENSION}")
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, FOLDER)
            // Until it is finished nobody else sees it, and if it never is, Android deletes it.
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(COLLECTION, values) ?: throw IOException("No se pudo escribir en Descargas")
        try {
            (resolver.openOutputStream(uri, "w") ?: throw IOException("No se pudo escribir en Descargas")).use { backup.write(it) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return ContentUris.parseId(uri)
        } catch (e: Throwable) {
            withContext(NonCancellable) { runCatching { resolver.delete(uri, null, null) } }
            throw e
        }
    }

    /** Previous copies, and those that were left halfway. Never the ones the user keeps with another name or in another place. */
    private fun deleteOthers(current: Long) {
        for ((uri, id) in mine()) if (id != current) runCatching { resolver.delete(uri, null, null) }
    }

    /** Android only shows an app the files that it wrote itself. */
    private fun mine(): List<Pair<Uri, Long>> {
        val which = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Downloads.RELATIVE_PATH} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} LIKE ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("$FOLDER/", "$NAME %"))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        return resolver.query(COLLECTION, arrayOf(MediaStore.Downloads._ID), which, null)
            ?.use { cursor -> List(cursor.count) { cursor.moveToPosition(it); cursor.getLong(0).let { id -> ContentUris.withAppendedId(COLLECTION, id) to id } } }.orEmpty()
    }

    /** Size of the copy with this identifier, or null if the user has deleted it. */
    private fun find(id: Long): Long? = if (id < 0) null else runCatching {
        resolver.query(ContentUris.withAppendedId(COLLECTION, id), arrayOf(MediaStore.Downloads.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else null }
    }.getOrNull()

    /** Space taken by the last copy, or null if there is none. */
    suspend fun size(): Long? = withContext(Dispatchers.IO) { find(settings.current().copyId) }

    /** Changes whenever there is something new to keep. */
    private suspend fun contents(): String {
        val stickers = library.stickers.first().map { it.id to it.updatedAt }.sortedBy { it.first }
        val packs = library.packs.first().map { it.pack.id to it.pack.version }.sortedBy { it.first }
        val edited = projects.projects.first().map { it.id to it.updatedAt }.sortedBy { it.first }
        return "%08x-%08x-%08x".format(stickers.hashCode(), packs.hashCode(), edited.hashCode())
    }

    companion object {
        /** Inside the phone's shared storage. */
        val FOLDER: String = Environment.DIRECTORY_DOWNLOADS + "/BlakeStickerAudio"
        private const val NAME = "Copia automática"
        private val MOMENT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss")
        private val COLLECTION: Uri = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }
}
