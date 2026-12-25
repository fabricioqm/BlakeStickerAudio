package dev.blakestickeraudio.ui.importer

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

/** Why the gallery was opened: it decides what can be chosen and what happens next. */
enum class ImportPurpose(val title: String, val multiple: Boolean = true) {
    ANY("Importar"),
    STATIC("Elige una imagen"),
    ANIMATED("Elige tus archivos"),
    VISUAL("Añadir al sticker"),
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

data class Choice(val uri: Uri, val kind: GalleryKind)

@OptIn(ExperimentalCoroutinesApi::class)
class ImportViewModel(private val graph: Graph, private val context: Context, val purpose: ImportPurpose, private val packId: String? = null) : ViewModel() {
    val filter = MutableStateFlow(purpose.filters.first())
    val selection = MutableStateFlow<List<Choice>>(emptyList())

    /** Changes when permissions do, to read the gallery again. */
    private val access = MutableStateFlow(0)
    private val canRead = MutableStateFlow(false)

    data class Work(val title: String, val progress: Float)
    val work = MutableStateFlow<Work?>(null)
    val message = MutableStateFlow<String?>(null)

    /** Waiting for the user to choose between a still and an animated sticker. */
    val toDecide = MutableStateFlow<List<Picked>?>(null)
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
        val choice = Choice(item.uri, item.kind)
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

    /** Asks which kind of sticker to create only when both make sense. */
    fun decide(choices: List<Choice>, onCreated: (String) -> Unit) {
        val picks = choices.map { Picked(it.uri) }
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
            work.value = Work(COPYING, -1f)
            try {
                val pack = packId?.let { graph.library.pack(it)?.pack }
                val added = graph.factory.create(mode, picks, pack) { work.value = Work(COPYING, it) }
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
        private const val COPYING = "Copiando y comprobando"
    }
}
