package dev.blakestickeraudio.ui.importer

import android.content.ContentResolver
import android.net.Uri
import android.util.Size
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options
import dev.blakestickeraudio.data.GalleryItem
import dev.blakestickeraudio.ui.localDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** Asks for the system's own thumbnail, which already exists, instead of opening the full photo or video. */
data class GalleryThumbnail(val uri: Uri)

class GalleryThumbnailFetcher(private val data: GalleryThumbnail, private val resolver: ContentResolver) : Fetcher {
    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        ImageFetchResult(resolver.loadThumbnail(data.uri, Size(SIDE, SIDE), null).asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    class Factory : Fetcher.Factory<GalleryThumbnail> {
        override fun create(data: GalleryThumbnail, options: Options, imageLoader: ImageLoader) =
            GalleryThumbnailFetcher(data, options.context.contentResolver)
    }

    class Key : Keyer<GalleryThumbnail> {
        override fun key(data: GalleryThumbnail, options: Options) = "thumb:${data.uri}"
    }

    private companion object {
        const val SIDE = 320
    }
}

/** Rows of the gallery grid: a header per day, followed by its items. */
sealed interface GalleryEntry {
    data class Day(val date: LocalDate, val count: Int) : GalleryEntry
    data class Item(val item: GalleryItem) : GalleryEntry
}

fun groupByDay(items: List<GalleryItem>): List<GalleryEntry> = buildList(items.size + 64) {
    // Items are already sorted, so equal days are together.
    var start = 0
    while (start < items.size) {
        val day = localDate(items[start].dateMs)
        var end = start
        while (end < items.size && localDate(items[end].dateMs) == day) end++
        add(GalleryEntry.Day(day, end - start))
        for (i in start until end) add(GalleryEntry.Item(items[i]))
        start = end
    }
}
