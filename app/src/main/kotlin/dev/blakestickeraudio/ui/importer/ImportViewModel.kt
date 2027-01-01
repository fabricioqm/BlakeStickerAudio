package dev.blakestickeraudio.ui.importer

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.blakestickeraudio.Graph
import dev.blakestickeraudio.data.GalleryItem
import dev.blakestickeraudio.data.GalleryKind
import dev.blakestickeraudio.data.Pack
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.ui.count
import dev.blakestickeraudio.ui.fittingText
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
    STATIC("Elige tus imágenes"),
    ANIMATED("Elige tus archivos"),
    VISUAL("Añadir al sticker"),
    LAYER("Superponer imagen"),
    AUDIO("Añadir sonido"),
    REPLACE_AUDIO("Reemplazar sonido", multiple = false);

    val createsProject get() = this == ANY || this == STATIC || this == ANIMATED
    val filters: List<GalleryFilter>
        get() = when (this) {
            ANY, ANIMATED -> GalleryFilter.entries
            // GIFs too: they can become a sticker as they are, without the studio.
            STATIC -> listOf(GalleryFilter.ALL, GalleryFilter.IMAGES, GalleryFilter.GIFS)
            LAYER -> listOf(GalleryFilter.IMAGES)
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

    data class Work(val title: String, val progress: Float, val detail: String? = null)
    val work = MutableStateFlow<Work?>(null)
    val message = MutableStateFlow<String?>(null)

    enum class Outcome {
        /** A finished sticker from each file, as it is. */
        EACH,
        /** All together in a still sticker, in the studio. */
        STILL,
        /** All together in an animated sticker, in the studio. */
        ANIMATED,
    }

    /** Files that can become different things, waiting for the user to choose. */
    class Decision(val picks: List<Picked>, val outcomes: List<Outcome>, val gifs: Int)
    val toDecide = MutableStateFlow<Decision?>(null)
    private var job: Job? = null

    /** What the user has set for new stickers. */
    val smooth = graph.settings.settings.map { it.smooth }

    /** Null while it is being read for the first time. */
    val entries = combine(filter, access, canRead) { filter, _, allowed -> filter to allowed }.flatMapLatest { (filter, allowed) ->
        when {
            !allowed -> flowOf(emptyList())
            filter == GalleryFilter.SOUNDS -> graph.gallery.sounds().map { list -> list.map { GalleryEntry.Item(it) } }
            else -> graph.gallery.media().map { list -> groupByDay(list.filter { matches(it, filter) }) }
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun matches(item: GalleryItem, filter: GalleryFilter) = when (filter) {
        GalleryFilter.ALL -> purpose != ImportPurpose.STATIC || item.kind == GalleryKind.IMAGE || item.kind == GalleryKind.GIF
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

    /** Asks what to create only when there is more than one possibility. */
    fun decide(choices: List<Choice>, onCreated: (String) -> Unit) = decide(choices.map { Picked(it.uri) }, choices.map { it.kind }, onCreated)

    /** The same for files that do not come from the gallery, of which only their [types] are known. */
    fun decideFiles(uris: List<Uri>, types: List<String>, onCreated: (String) -> Unit) {
        val kinds = types.map {
            when {
                // A WebP can be a picture or an animation.
                it == "image/gif" || it == "image/webp" && uris.size == 1 -> GalleryKind.GIF
                it.startsWith("image/") -> GalleryKind.IMAGE
                it.startsWith("audio/") -> GalleryKind.AUDIO
                else -> GalleryKind.VIDEO
            }
        }
        val picks = uris.map(::Picked)
        if (purpose == ImportPurpose.ANY && kinds == listOf(GalleryKind.IMAGE)) create(ProjectMode.STATIC, picks, onCreated) else decide(picks, kinds, onCreated)
    }

    private fun decide(picks: List<Picked>, kinds: List<GalleryKind>, onCreated: (String) -> Unit) {
        val gifs = kinds.count { it == GalleryKind.GIF }
        val several = picks.size > 1
        val outcomes = when {
            purpose == ImportPurpose.ANIMATED || kinds.any { it != GalleryKind.IMAGE && it != GalleryKind.GIF } -> listOf(Outcome.ANIMATED)
            gifs > 0 -> listOf(Outcome.EACH, Outcome.ANIMATED)
            purpose == ImportPurpose.STATIC -> if (several) listOf(Outcome.EACH, Outcome.STILL) else listOf(Outcome.STILL)
            else -> if (several) Outcome.entries else listOf(Outcome.STILL, Outcome.ANIMATED)
        }
        when (outcomes.singleOrNull()) {
            Outcome.STILL -> create(ProjectMode.STATIC, picks, onCreated)
            Outcome.ANIMATED -> create(ProjectMode.ANIMATED, picks, onCreated)
            else -> toDecide.value = Decision(picks, outcomes, gifs)
        }
    }

    /** All the files together, in a single project that opens to go on with it. */
    fun create(mode: ProjectMode, picks: List<Picked>, onCreated: (String) -> Unit) = work(COPYING) { pack ->
        val added = graph.factory.create(mode, picks, pack) { work.value = Work(COPYING, it) }
        selection.value = emptyList()
        added.failures.firstOrNull()?.let { message.value = it }
        onCreated(added.project.id)
    }

    /** A finished sticker from each picture or GIF, as it is. */
    fun createEach(picks: List<Picked>, smooth: Boolean, onCreated: (List<String>) -> Unit) = work(if (picks.size == 1) CONVERTING else "Creando los stickers") { pack ->
        val made = StickerBatch(graph, context).create(picks, pack, smooth = smooth) { step ->
            work.value = Work(
                if (picks.size == 1) CONVERTING else "Creando ${step.index + 1} de ${picks.size}", step.whole,
                detail = if (step.attempt > 0) fittingText(step.attempt) else null,
            )
        }
        selection.value = emptyList()
        message.value = buildString {
            append(if (made.stickers.size == 1) "Sticker creado" else "${made.stickers.size} stickers creados")
            append(if (pack != null) " en «${pack.name}»." else ". Toca «A paquete» para ${if (made.stickers.size == 1) "guardarlo en uno" else "juntarlos"}.")
            if (made.shortened > 0) append(if (picks.size == 1) " Se usaron sus primeros 10 s, el máximo de WhatsApp." else " De ${count(made.shortened, "GIF", "GIF")} se usaron los primeros 10 s, el máximo de WhatsApp.")
            if (made.failures.isNotEmpty()) append(" ${count(made.failures.size, "archivo no se pudo", "archivos no se pudieron")} usar: ${made.failures.first().trimEnd('.')}.")
        }
        onCreated(made.stickers)
    }

    private fun work(title: String, block: suspend (Pack?) -> Unit) {
        toDecide.value = null
        job = viewModelScope.launch {
            work.value = Work(title, -1f)
            try {
                block(packId?.let { graph.library.pack(it)?.pack })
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
        private const val CONVERTING = "Convirtiendo en sticker"
    }
}
