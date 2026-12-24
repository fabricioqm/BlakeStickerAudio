package dev.blakestickeraudio.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.blakestickeraudio.Graph
import dev.blakestickeraudio.data.PackWithStickers
import dev.blakestickeraudio.data.Sticker
import dev.blakestickeraudio.data.StickerType
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.ui.importer.Picked
import dev.blakestickeraudio.ui.readable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.Normalizer

/** Shared by the library and the pack screen: both show and manage stickers. */
class LibraryViewModel(private val graph: Graph) : ViewModel() {
    data class State(val loaded: Boolean = false, val stickers: List<Sticker> = emptyList(), val packs: List<PackWithStickers> = emptyList())

    val query = MutableStateFlow("")
    val type = MutableStateFlow<StickerType?>(null)
    val selection = MutableStateFlow<Set<String>>(emptySet())

    val all = combine(graph.library.stickers, graph.library.packs) { stickers, packs -> State(true, stickers, packs) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), State())

    val visible = combine(all, query, type) { state, query, type ->
        val words = plain(query)
        state.copy(
            stickers = state.stickers.filter { (type == null || it.type == type) && plain(it.name).contains(words) },
            packs = state.packs.filter { plain(it.pack.name).contains(words) },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), State())

    /** Ignores accents and capitals: "cancion" finds "Canción". */
    private fun plain(text: String) = Normalizer.normalize(text.trim(), Normalizer.Form.NFD).replace(MARKS, "").lowercase()

    fun toggle(id: String) = selection.update { if (id in it) it - id else it + id }
    fun clearSelection() { selection.value = emptySet() }

    /** Opens the sticker's project or, if it no longer exists, makes one from the sticker itself. */
    fun edit(sticker: Sticker, onOpen: (String) -> Unit, onError: (String) -> Unit) = viewModelScope.launch {
        try {
            val existing = sticker.projectId?.let { graph.projects.load(it) }
            if (existing != null) {
                // Several stickers may come from the same project: the one being edited is the one to replace.
                if (existing.stickerId != sticker.id) graph.projects.save(existing.copy(stickerId = sticker.id))
                return@launch onOpen(existing.id)
            }
            val mode = if (sticker.animated || sticker.hasSound) ProjectMode.ANIMATED else ProjectMode.STATIC
            val picks = buildList {
                add(Picked(android.net.Uri.fromFile(graph.library.image(sticker.id)).toString()))
                if (sticker.hasSound) add(Picked(android.net.Uri.fromFile(graph.library.sound(sticker.id)).toString()))
            }
            val project = graph.factory.create(mode, picks).project
            graph.projects.save(project.copy(name = sticker.name, stickerId = sticker.id))
            onOpen(project.id)
        } catch (e: Exception) {
            onError(e.readable("No se pudo abrir el sticker"))
        }
    }

    fun saveDetails(id: String, name: String, emojis: String) = viewModelScope.launch { graph.library.edit(id, name, emojis) }
    fun duplicate(ids: Collection<String>) = viewModelScope.launch { graph.library.duplicate(ids.toList()) }
    fun delete(ids: Collection<String>) = viewModelScope.launch {
        graph.library.delete(ids.toList())
        clearSelection()
    }

    fun createPack(name: String, stickers: Collection<String>, onCreated: (String) -> Unit) = viewModelScope.launch {
        onCreated(graph.library.createPack(name, graph.settings.current().publisher, stickers.toList()))
        clearSelection()
    }

    fun addToPack(packId: String, stickers: Collection<String>) = viewModelScope.launch {
        graph.library.addToPack(packId, stickers.toList())
        clearSelection()
    }

    fun removeFromPack(packId: String, stickers: Collection<String>) = viewModelScope.launch {
        graph.library.removeFromPack(packId, stickers.toList())
        clearSelection()
    }

    fun renamePack(id: String, name: String) = viewModelScope.launch { graph.library.updatePack(id) { it.copy(name = name) } }
    fun setPublisher(id: String, name: String) = viewModelScope.launch { graph.library.updatePack(id) { it.copy(publisher = name) } }
    fun setCover(id: String, stickerId: String) = viewModelScope.launch { graph.library.updatePack(id) { it.copy(coverId = stickerId) } }
    fun deletePack(id: String, onDeleted: () -> Unit) = viewModelScope.launch {
        graph.library.deletePack(id)
        onDeleted()
    }

    private companion object {
        val MARKS = Regex("\\p{Mn}+")
    }
}
