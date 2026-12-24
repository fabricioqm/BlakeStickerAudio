package dev.blakestickeraudio.data

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

enum class GalleryKind { IMAGE, GIF, VIDEO, AUDIO }

data class GalleryItem(
    val uri: Uri,
    val kind: GalleryKind,
    val name: String,
    val dateMs: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    /** Artist, for music. */
    val detail: String? = null,
)

/** The phone's photos, videos and sounds, newest first. Reads only the system's index: files are not opened. */
class GalleryRepository(private val context: Context) {

    /** Emits the list again whenever something is added or removed while it is being observed. */
    fun media(): Flow<List<GalleryItem>> = observe(FILES).map { queryMedia() }.flowOn(Dispatchers.IO)

    fun sounds(): Flow<List<GalleryItem>> = observe(AUDIO).map { queryAudio() }.flowOn(Dispatchers.IO)

    private fun observe(uri: Uri): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        context.contentResolver.registerContentObserver(uri, true, observer)
        trySend(Unit)
        awaitClose { context.contentResolver.unregisterContentObserver(observer) }
    }.conflate()

    private fun queryMedia(): List<GalleryItem> {
        val columns = arrayOf(
            MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_TAKEN, MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DURATION, MediaStore.Files.FileColumns.SIZE,
        )
        val type = MediaStore.Files.FileColumns.MEDIA_TYPE
        val items = ArrayList<GalleryItem>()
        context.contentResolver.query(FILES, columns, "$type IN ($IMAGE, $VIDEO)", null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val isVideo = cursor.getInt(1) == VIDEO
                val mime = cursor.getString(2).orEmpty()
                val modified = cursor.getLong(5) * 1000
                items += GalleryItem(
                    uri = ContentUris.withAppendedId(
                        if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        cursor.getLong(0),
                    ),
                    kind = when {
                        isVideo -> GalleryKind.VIDEO
                        mime == "image/gif" -> GalleryKind.GIF
                        else -> GalleryKind.IMAGE
                    },
                    name = cursor.getString(3).orEmpty(),
                    dateMs = if (cursor.isNull(4)) modified else cursor.getLong(4),
                    durationMs = cursor.getLong(6),
                    sizeBytes = cursor.getLong(7),
                )
            }
        }
        return items.sortedByDescending { it.dateMs }
    }

    private fun queryAudio(): List<GalleryItem> {
        val columns = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.SIZE,
        )
        val items = ArrayList<GalleryItem>()
        val order = "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
        context.contentResolver.query(AUDIO, columns, null, null, order)?.use { cursor ->
            while (cursor.moveToNext()) {
                items += GalleryItem(
                    uri = ContentUris.withAppendedId(AUDIO, cursor.getLong(0)),
                    kind = GalleryKind.AUDIO,
                    name = cursor.getString(1).orEmpty(),
                    dateMs = cursor.getLong(3) * 1000,
                    durationMs = cursor.getLong(4),
                    sizeBytes = cursor.getLong(5),
                    detail = cursor.getString(2)?.takeIf { it != MediaStore.UNKNOWN_STRING },
                )
            }
        }
        return items
    }

    private companion object {
        val FILES: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val AUDIO: Uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        const val IMAGE = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
        const val VIDEO = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
    }
}
