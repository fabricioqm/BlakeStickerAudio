package dev.blakestickeraudio.ui.importer

import android.media.MediaMetadataRetriever
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.blakestickeraudio.Graph
import dev.blakestickeraudio.data.GalleryItem
import dev.blakestickeraudio.data.GalleryKind
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.ui.readable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why the gallery was opened: it decides what can be chosen and what happens next. */
enum class ImportPurpose(val title: String, val multiple: Boolean = true) {
    ANY("Importar"),
    STATIC("Elige una imagen"),
    ANIMATED("Elige tus archivos"),
    VISUAL("Añadir a la pista visual"),
    LAYER("Superponer imagen"),
    AUDIO("Añadir sonido"),
    REPLACE_AUDIO("Reemplazar sonido", multiple = false);

    val createsProject get() = this == ANY || this == STATIC || this == ANIMATED
    val filters: List<GalleryFilter>
        get() = when (this) {
            ANY, ANIMATED -> GalleryFilter.entries
            STATIC, LAYER -> listOf(GalleryFilter.IMAGES)
            VISUAL -> listOf(GalleryFilter.ALL, GalleryFilter.IMAGES, GalleryFilter.GIFS, GalleryFilter.VIDEOS)
            // A video can also be chosen for its sound alone.
            AUDIO, REPLACE_AUDIO -> listOf(GalleryFilter.SOUNDS, GalleryFilter.VIDEOS)
        }
}

enum class GalleryFilter(val label: String) { ALL("Todo"), IMAGES("Imágenes"), GIFS("GIF"), VIDEOS("Videos"), SOUNDS("Audio") }

/** A chosen file, before knowing which part of it will be used. */
data class Choice(val uri: Uri, val name: String, val kind: GalleryKind?, val durationMs: Long)

@OptIn(ExperimentalCoroutinesApi::class)
class ImportViewModel(private val graph: Graph, private val context: Context, val purpose: ImportPurpose) : ViewModel() {
    val filter = MutableStateFlow(purpose.filters.first())
    val selection = MutableStateFlow<List<Choice>>(emptyList())

    /** Changes when permissions do, to read the gallery again. */
    private val access = MutableStateFlow(0)
    private val canRead = MutableStateFlow(false)

    data class Work(val title: String, val progress: Float)
    val work = MutableStateFlow<Work?>(null)
    val message = MutableStateFlow<String?>(null)

    /** Long videos waiting for the user to choose a part. */
    val toTrim = MutableStateFlow<Choice?>(null)
    /** Waiting for the user to choose between a still and an animated sticker. */
    val toDecide = MutableStateFlow<List<Picked>?>(null)
    private var ready = ArrayList<Picked>()
    private var pending = ArrayDeque<Choice>()
    private var onlySounds = false
    private var onReady: ((List<Picked>) -> Unit)? = null
    private var job: Job? = null

    /** Null while it is being read for the first time. */
    val entries = combine(filter, access, canRead) { filter, _, allowed -> filter to allowed }.flatMapLatest { (filter, allowed) ->
        when {
            !allowed -> flowOf(emptyList())
            filter == GalleryFilter.SOUNDS -> graph.gallery.sounds().map { list -> list.map { GalleryEntry.Item(it) } }
            else -> graph.gallery.media().map { list -> groupByDay(list.filter { matches(it, filter) }) }
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun matches(item: GalleryItem, filter: GalleryFilter) = when (filter) {
        GalleryFilter.ALL -> true
        GalleryFilter.IMAGES -> item.kind == GalleryKind.IMAGE
        GalleryFilter.GIFS -> item.kind == GalleryKind.GIF
        GalleryFilter.VIDEOS -> item.kind == GalleryKind.VIDEO
        GalleryFilter.SOUNDS -> item.kind == GalleryKind.AUDIO
    }

    fun permissionsChanged(allowed: Boolean) {
        canRead.value = allowed
        access.update { it + 1 }
    }

    fun toggle(item: GalleryItem) {
        val choice = Choice(item.uri, item.name, item.kind, item.durationMs)
        selection.update { list ->
            when {
                list.any { it.uri == item.uri } -> list.filter { it.uri != item.uri }
                !purpose.multiple -> listOf(choice)
                list.size >= MAX_FILES -> list.also { message.value = "Puedes elegir hasta $MAX_FILES archivos a la vez" }
                else -> list + choice
            }
        }
    }

    fun clearSelection() { selection.value = emptyList() }

    /** Continues with the chosen files, asking for the part to use of each long video. */
    fun proceed(choices: List<Choice>, onReady: (List<Picked>) -> Unit) {
        this.onReady = onReady
        ready = ArrayList()
        pending = ArrayDeque(choices)
        onlySounds = purpose == ImportPurpose.AUDIO || purpose == ImportPurpose.REPLACE_AUDIO
        next()
    }

    /** Same, for files from other apps, about which nothing is known yet. */
    fun proceedWith(uris: List<Uri>, onReady: (List<Picked>) -> Unit) {
        viewModelScope.launch {
            val choices = withContext(Dispatchers.IO) { uris.map(::describe) }
            proceed(choices, onReady)
        }
    }

    private fun describe(uri: Uri): Choice {
        val mime = context.contentResolver.getType(uri).orEmpty()
        val kind = when {
            mime == "image/gif" -> GalleryKind.GIF
            mime.startsWith("image/") -> GalleryKind.IMAGE
            mime.startsWith("video/") -> GalleryKind.VIDEO
            mime.startsWith("audio/") -> GalleryKind.AUDIO
            else -> null
        }
        val duration = if (kind != GalleryKind.VIDEO) 0 else runCatching {
            MediaMetadataRetriever().use {
                it.setDataSource(context, uri)
                it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
            }
        }.getOrDefault(0)
        return Choice(uri, uri.lastPathSegment.orEmpty(), kind, duration)
    }

    private fun next() {
        while (true) {
            val choice = pending.removeFirstOrNull()
            if (choice == null) {
                val picks = ready.toList()
                if (picks.isNotEmpty()) onReady?.invoke(picks)
                return
            }
            if (choice.kind == GalleryKind.VIDEO && choice.durationMs > LONG_VIDEO_MS && !onlySounds) {
                toTrim.value = choice
                return
            }
            ready += Picked(choice.uri.toString())
        }
    }

    fun trimmed(choice: Choice, fromUs: Long, toUs: Long) {
        toTrim.value = null
        ready += Picked(choice.uri.toString(), fromUs, toUs)
        next()
    }

    fun cancelTrim() {
        toTrim.value = null
        pending.clear()
    }

    /** Asks which kind of sticker to create only when both make sense. */
    fun decide(choices: List<Choice>, picks: List<Picked>, onCreated: (String) -> Unit) {
        val onlyImages = choices.isNotEmpty() && choices.all { it.kind == GalleryKind.IMAGE }
        when {
            purpose == ImportPurpose.STATIC -> create(ProjectMode.STATIC, picks, onCreated)
            purpose == ImportPurpose.ANIMATED || !onlyImages -> create(ProjectMode.ANIMATED, picks, onCreated)
            else -> toDecide.value = picks
        }
    }

    fun create(mode: ProjectMode, picks: List<Picked>, onCreated: (String) -> Unit) {
        toDecide.value = null
        job = viewModelScope.launch {
            work.value = Work("Copiando los originales", -1f)
            try {
                val added = graph.factory.create(mode, picks) { work.value = Work("Copiando los originales", it) }
                selection.value = emptyList()
                added.failures.firstOrNull()?.let { message.value = it }
                onCreated(added.project.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = e.readable("No se pudo abrir el archivo")
            } finally {
                work.value = null
            }
        }
    }

    fun cancelWork() { job?.cancel() }

    companion object {
        const val MAX_FILES = 30
        const val LONG_VIDEO_MS = 15_000L
    }
}
