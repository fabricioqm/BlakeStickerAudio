package dev.blakestickeraudio.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import dev.blakestickeraudio.model.MediaSource
import dev.blakestickeraudio.model.SourceKind
import java.io.File
import kotlin.math.max

/**
 * Small pictures of any instant of a video or animation, also of the parts that are not prepared for editing. All calls
 * must come from one thread at a time.
 *
 * @param prepared frames that are already prepared, or null. They are closed with this object
 */
class SourceThumbnails(private val file: File, private val source: MediaSource, private val prepared: FrameStore?) : AutoCloseable {
    private val retriever = lazy { MediaMetadataRetriever().apply { setDataSource(file.path) } }

    /** @param exact false accepts a nearby frame of a video, which is much faster to get */
    fun at(timeUs: Long, exact: Boolean): Bitmap? = runCatching {
        if (prepared != null && timeUs >= prepared.timesUs.first() && timeUs < prepared.endUs || source.kind != SourceKind.VIDEO) {
            prepared?.run { bitmap(indexAt(timeUs), (max(width, height) / SIDE).coerceAtLeast(1)) }
        } else {
            val option = if (exact) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            retriever.value.getScaledFrameAtTime(timeUs, option, SIDE, SIDE)
        }
    }.getOrNull()

    override fun close() {
        prepared?.close()
        if (retriever.isInitialized()) retriever.value.release()
    }

    private companion object {
        const val SIDE = 160
    }
}
