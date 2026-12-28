package dev.blakestickeraudio.ui.library

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.blakestickeraudio.data.PackWithStickers
import dev.blakestickeraudio.data.StickerType
import dev.blakestickeraudio.design.Choice
import dev.blakestickeraudio.design.ChoiceRow
import dev.blakestickeraudio.design.ConfirmDialog
import dev.blakestickeraudio.design.EmptyState
import dev.blakestickeraudio.design.MainButton
import dev.blakestickeraudio.design.Panel
import dev.blakestickeraudio.design.RoundAction
import dev.blakestickeraudio.design.SoftButton
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.TextDialog
import dev.blakestickeraudio.design.ToolButton
import dev.blakestickeraudio.design.TopBar
import dev.blakestickeraudio.ui.count
import dev.blakestickeraudio.ui.graphViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun LibraryScreen(
    onOpenPack: (String) -> Unit, onOpenProject: (String) -> Unit, onCreate: () -> Unit, onImport: (Uri) -> Unit, onMessage: (String) -> Unit,
    /** Stickers just made, to show them already selected. */
    created: List<String> = emptyList(), onCreatedShown: () -> Unit = {}, onRecover: () -> Unit = {},
) {
    val model = graphViewModel { graph, _ -> LibraryViewModel(graph) }
    val state by model.visible.collectAsStateWithLifecycle()
    val all by model.all.collectAsStateWithLifecycle()
    val selection by model.selection.collectAsStateWithLifecycle()
    val query by model.query.collectAsStateWithLifecycle()
    val type by model.type.collectAsStateWithLifecycle()
    var showPacks by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<LibraryDialog?>(null) }
    val grid = rememberLazyGridState()
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(onImport) }

    fun closeSearch() {
        searching = false
        model.query.value = ""
    }
    LaunchedEffect(created) {
        if (created.isEmpty()) return@LaunchedEffect
        showPacks = false
        closeSearch()
        model.type.value = null
        model.selection.value = created.toSet()
        // The grid stays on the sticker that was first, which would leave the new ones above, out of sight.
        withTimeoutOrNull(3_000) {
            snapshotFlow { state.stickers.size to grid.layoutInfo.totalItemsCount }.first { (stickers, shown) -> stickers == shown && state.stickers.map { it.id }.containsAll(created) }
            grid.scrollToItem(0)
        }
        onCreatedShown()
    }
    // What was selected is forgotten on leaving: when coming back with a new sticker it would look like the selected one.
    val activity = LocalActivity.current
    DisposableEffect(Unit) { onDispose { if (activity?.isChangingConfigurations != true) model.clearSelection() } }
    BackHandler(searching) { closeSearch() }
    BackHandler(selection.isNotEmpty()) { model.clearSelection() }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (searching) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                TopBar("", onBack = ::closeSearch) {
                    OutlinedTextField(
                        query, { model.query.value = it }, Modifier.weight(6f).padding(vertical = 4.dp).focusRequester(focus),
                        placeholder = { Text("Buscar por nombre", color = Studio.TextFaint) }, singleLine = true, shape = MaterialTheme.shapes.medium,
                    )
                }
            } else {
                TopBar("Biblioteca") {
                    RoundAction(Icons.Rounded.Search, "Buscar", { searching = true })
                    RoundAction(Icons.Rounded.FileOpen, "Importar paquete", { open.launch(arrayOf("*/*")) })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = Studio.Edge), Arrangement.spacedBy(Studio.Gap)) {
                Choice("Stickers", !showPacks, { showPacks = false }, Modifier.weight(1f), Icons.Rounded.EmojiEmotions)
                Choice("Paquetes", showPacks, { showPacks = true; model.clearSelection() }, Modifier.weight(1f), Icons.Rounded.Inventory2)
            }
            when {
                !all.loaded -> Unit

                showPacks -> if (all.packs.isEmpty()) {
                    EmptyState(Icons.Rounded.Inventory2, "Crea tu primer paquete", "Agrupa de 3 a 30 stickers para añadirlos a WhatsApp.", Modifier.padding(top = 36.dp)) {
                        MainButton("Crear paquete", { dialog = LibraryDialog.NewPack(emptySet()) }, icon = Icons.Rounded.CreateNewFolder)
                    }
                } else {
                    PackGrid(state.packs, onOpenPack)
                }

                all.stickers.isEmpty() -> EmptyState(
                    Icons.Rounded.EmojiEmotions, "Aquí vivirán tus stickers", "Crea uno con una foto, un GIF o un video, y ponle el sonido que quieras.", Modifier.padding(top = 36.dp),
                ) {
                    MainButton("Crear sticker", onCreate, icon = Icons.Rounded.Add)
                    SoftButton("Recuperar mis stickers", onRecover, icon = Icons.Rounded.SettingsBackupRestore)
                }

                else -> {
                    ChoiceRow(
                        listOf(null) + StickerType.entries, type, { it?.label ?: "Todos" }, { model.type.value = it }, Modifier.padding(top = 10.dp),
                        PaddingValues(horizontal = Studio.Edge),
                    )
                    if (state.stickers.isEmpty()) {
                        EmptyState(Icons.Rounded.Search, "Sin resultados", "Ningún sticker coincide con lo que buscas.", Modifier.padding(top = 20.dp))
                    }
                    LazyVerticalGrid(
                        GridCells.Fixed(3), Modifier.fillMaxSize(), grid, contentPadding = PaddingValues(Studio.Edge, 12.dp, Studio.Edge, 96.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(state.stickers, key = { it.id }) { sticker ->
                            StickerCell(
                                sticker, sticker.id in selection, { if (selection.isEmpty()) openId = sticker.id else model.toggle(sticker.id) },
                                Modifier.animateItem(), onLongClick = { model.toggle(sticker.id) },
                            )
                        }
                    }
                }
            }
        }

        val hasContent = if (showPacks) all.packs.isNotEmpty() else all.stickers.isNotEmpty()
        if (selection.isEmpty() && hasContent) {
            MainButton(
                if (showPacks) "Crear paquete" else "Crear sticker", { if (showPacks) dialog = LibraryDialog.NewPack(emptySet()) else onCreate() },
                Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp), Icons.Rounded.Add,
            )
        }
        AnimatedVisibility(selection.isNotEmpty(), Modifier.align(Alignment.BottomCenter), enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            Row(Modifier.fillMaxWidth().background(Studio.SurfaceHigh).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundAction(Icons.Rounded.Close, "Quitar selección", model::clearSelection)
                Text("${selection.size}", Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleLarge)
                ToolButton(Icons.AutoMirrored.Rounded.PlaylistAdd, "A paquete", { dialog = LibraryDialog.ChoosePack(selection) })
                ToolButton(Icons.Rounded.ContentCopy, "Duplicar", { model.duplicate(selection); model.clearSelection() })
                ToolButton(Icons.Rounded.DeleteOutline, "Eliminar", { dialog = LibraryDialog.Delete(selection) }, tint = Studio.Danger)
            }
        }
    }

    val opened = all.stickers.firstOrNull { it.id == openId }
    if (opened != null && dialog == null) {
        StickerSheet(
            opened, all.packs, { openId = null },
            onEdit = { model.edit(opened, { openId = null; onOpenProject(it) }, onMessage) },
            onDetails = { dialog = LibraryDialog.Details(opened) },
            onAddToPack = { dialog = LibraryDialog.ChoosePack(setOf(opened.id)) },
            onDuplicate = { model.duplicate(listOf(opened.id)); openId = null },
            onDelete = { dialog = LibraryDialog.Delete(setOf(opened.id)) },
        )
    }
    LibraryDialogs(dialog, { dialog = it }, model, all.packs, onOpenPack, onMessage) { openId = null }
}

sealed interface LibraryDialog {
    data class ChoosePack(val stickers: Set<String>) : LibraryDialog
    data class NewPack(val stickers: Set<String>) : LibraryDialog
    data class Delete(val stickers: Set<String>) : LibraryDialog
    data class Details(val sticker: dev.blakestickeraudio.data.Sticker) : LibraryDialog
}

@Composable
fun LibraryDialogs(
    dialog: LibraryDialog?, set: (LibraryDialog?) -> Unit, model: LibraryViewModel, packs: List<PackWithStickers>, onOpenPack: (String) -> Unit,
    onMessage: (String) -> Unit, onDone: () -> Unit,
) {
    when (dialog) {
        is LibraryDialog.ChoosePack -> if (packs.isEmpty()) {
            LaunchedEffect(dialog) { set(LibraryDialog.NewPack(dialog.stickers)) }
        } else {
            ChoosePackSheet(packs, { set(null) }, { set(LibraryDialog.NewPack(dialog.stickers)) }) { packId ->
                model.addToPack(packId, dialog.stickers)
                onMessage("Añadido a ${packs.first { it.pack.id == packId }.pack.name}")
                set(null)
                onDone()
            }
        }
        is LibraryDialog.NewPack -> TextDialog("Paquete nuevo", "", "Crear", { set(null) }, { name ->
            model.createPack(name, dialog.stickers) { onOpenPack(it) }
            set(null)
            onDone()
        })
        is LibraryDialog.Delete -> ConfirmDialog(
            if (dialog.stickers.size == 1) "¿Eliminar este sticker?" else "¿Eliminar ${dialog.stickers.size} stickers?",
            "También desaparecerá de sus paquetes. Los proyectos y los archivos originales no se borran.", "Eliminar", { set(null) },
            onConfirm = {
                model.delete(dialog.stickers)
                set(null)
                onDone()
            },
        )
        is LibraryDialog.Details -> StickerDetailsSheet(dialog.sticker, { set(null) }) { name, emojis ->
            model.saveDetails(dialog.sticker.id, name, emojis)
            set(null)
        }
        null -> Unit
    }
}

@Composable
private fun PackGrid(packs: List<PackWithStickers>, onOpen: (String) -> Unit) {
    LazyVerticalGrid(
        GridCells.Fixed(2), Modifier.fillMaxSize(), contentPadding = PaddingValues(Studio.Edge, 14.dp, Studio.Edge, 96.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(packs, key = { it.pack.id }) { pack ->
            Panel(Modifier.animateItem(), { onOpen(pack.pack.id) }) {
                PackCover(pack, Modifier.padding(8.dp).fillMaxWidth().aspectRatio(1.25f))
                Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                    Text(pack.pack.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(count(pack.stickers.size, "sticker", "stickers"), style = MaterialTheme.typography.bodySmall, color = Studio.TextFaint)
                }
            }
        }
    }
}
