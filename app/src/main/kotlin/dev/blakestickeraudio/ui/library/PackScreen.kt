package dev.blakestickeraudio.ui.library

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.blakestickeraudio.data.PackWithStickers
import dev.blakestickeraudio.data.Sticker
import dev.blakestickeraudio.data.StickerLibrary
import dev.blakestickeraudio.data.WhatsApp
import dev.blakestickeraudio.data.WhatsAppApp
import dev.blakestickeraudio.data.WhatsAppCopies
import dev.blakestickeraudio.design.ActionRow
import dev.blakestickeraudio.design.ConfirmDialog
import dev.blakestickeraudio.design.EmptyState
import dev.blakestickeraudio.design.Hint
import dev.blakestickeraudio.design.MainButton
import dev.blakestickeraudio.design.Panel
import dev.blakestickeraudio.design.RoundAction
import dev.blakestickeraudio.design.SectionTitle
import dev.blakestickeraudio.design.Sheet
import dev.blakestickeraudio.design.SoftButton
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.TextDialog
import dev.blakestickeraudio.design.TopBar
import dev.blakestickeraudio.graph
import dev.blakestickeraudio.model.WhatsAppRules
import dev.blakestickeraudio.ui.Sharing
import dev.blakestickeraudio.ui.count
import dev.blakestickeraudio.ui.graphViewModel
import dev.blakestickeraudio.ui.readable
import dev.blakestickeraudio.ui.rememberFileSaver
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class PackDialog { MENU, RENAME, PUBLISHER, DELETE, COVER, ADD, FROM_LIBRARY }

@Composable
fun PackScreen(id: String, onBack: () -> Unit, onCreate: () -> Unit, onOpenProject: (String) -> Unit, onMessage: (String) -> Unit) {
    val model = graphViewModel("pack-$id") { graph, _ -> LibraryViewModel(graph) }
    val context = LocalContext.current
    val library = context.graph.library
    val scope = rememberCoroutineScope()
    val save = rememberFileSaver(onMessage)
    val state by model.all.collectAsStateWithLifecycle()
    val pack = state.packs.firstOrNull { it.pack.id == id }
    var dialog by remember { mutableStateOf<PackDialog?>(null) }
    var stickerDialog by remember { mutableStateOf<LibraryDialog?>(null) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }

    if (pack == null) {
        Column(Modifier.fillMaxSize()) {
            TopBar(if (state.loaded) "Paquete eliminado" else "", onBack = onBack)
        }
        return
    }

    val candidates = state.stickers.filter { candidate -> pack.stickers.none { it.id == candidate.id } }

    fun export(then: (File) -> Unit) = scope.launch {
        dialog = null
        try {
            then(withContext(Dispatchers.IO) {
                Sharing.prepare(context, "${pack.pack.name}.${StickerLibrary.PACK_EXTENSION}").also { file -> file.outputStream().use { library.exportPack(id, it) } }
            })
        } catch (e: Exception) {
            onMessage(e.readable("No se pudo exportar el paquete"))
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(pack.pack.name, onBack = onBack) { RoundAction(Icons.Rounded.MoreVert, "Opciones del paquete", { dialog = PackDialog.MENU }) }
        LazyVerticalGrid(
            GridCells.Fixed(3), Modifier.weight(1f), contentPadding = PaddingValues(Studio.Edge, 4.dp, Studio.Edge, 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PackCover(pack, Modifier.size(92.dp))
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(count(pack.stickers.size, "sticker", "stickers"), style = MaterialTheme.typography.titleLarge)
                        Text("De ${pack.pack.publisher}", color = Studio.TextSoft, style = MaterialTheme.typography.bodyMedium)
                        val sounds = pack.stickers.count { it.hasSound }
                        if (sounds > 0) Text(count(sounds, "con sonido", "con sonido"), color = Studio.Sound, style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
            if (pack.stickers.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { WhatsAppPanel(pack, onMessage) }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle("Stickers del paquete", Modifier.padding(top = 0.dp)) }
            items(pack.stickers, key = { it.id }) { sticker -> StickerCell(sticker, false, { openId = sticker.id }, Modifier.animateItem()) }
            item {
                Box(
                    Modifier.aspectRatio(1f).clip(MaterialTheme.shapes.medium).background(Studio.SurfaceHigh)
                        .then(Modifier), Alignment.Center,
                ) { RoundAction(Icons.Rounded.Add, "Añadir stickers", { if (candidates.isEmpty()) onCreate() else dialog = PackDialog.ADD }, Modifier.fillMaxSize(), tint = Studio.VioletBright) }
            }
        }
    }

    pack.stickers.firstOrNull { it.id == openId }?.takeIf { stickerDialog == null }?.let { sticker ->
        StickerSheet(
            sticker, state.packs, { openId = null },
            onEdit = { model.edit(sticker, { openId = null; onOpenProject(it) }, onMessage) },
            onDetails = { stickerDialog = LibraryDialog.Details(sticker) },
            onAddToPack = { stickerDialog = LibraryDialog.ChoosePack(setOf(sticker.id)) },
            onDuplicate = { model.duplicate(listOf(sticker.id)); openId = null; onMessage("Copia creada en la biblioteca") },
            onDelete = { stickerDialog = LibraryDialog.Delete(setOf(sticker.id)) },
            onRemoveFromPack = { model.removeFromPack(id, listOf(sticker.id)); openId = null },
        )
    }
    LibraryDialogs(stickerDialog, { stickerDialog = it }, model, state.packs, {}, onMessage) { openId = null }

    when (dialog) {
        PackDialog.MENU -> Sheet({ dialog = null }) {
            ActionRow(Icons.Rounded.Edit, "Cambiar nombre", { dialog = PackDialog.RENAME })
            ActionRow(Icons.Rounded.Image, "Cambiar portada", { dialog = PackDialog.COVER }, enabled = pack.stickers.isNotEmpty())
            ActionRow(Icons.Rounded.Person, "Cambiar autor", { dialog = PackDialog.PUBLISHER }, detail = pack.pack.publisher)
            ActionRow(Icons.Rounded.SaveAlt, "Guardar como archivo", { export(save) }, detail = "Copia del paquete con sus stickers y sonidos", enabled = pack.stickers.isNotEmpty())
            ActionRow(Icons.Rounded.IosShare, "Compartir paquete", {
                export { Sharing.send(context, it, "application/octet-stream", "Compartir el paquete") }
            }, detail = "Se abre con BlakeStickerAudio en otro teléfono", enabled = pack.stickers.isNotEmpty())
            ActionRow(Icons.Rounded.DeleteOutline, "Eliminar paquete", { dialog = PackDialog.DELETE }, danger = true)
        }
        PackDialog.RENAME -> TextDialog("Cambiar nombre", pack.pack.name, "Guardar", { dialog = null }, { model.renamePack(id, it); dialog = null })
        PackDialog.PUBLISHER -> TextDialog("Autor del paquete", pack.pack.publisher, "Guardar", { dialog = null }, { model.setPublisher(id, it); dialog = null })
        PackDialog.DELETE -> ConfirmDialog(
            "¿Eliminar el paquete?", "Los stickers seguirán en tu biblioteca. Si ya lo añadiste a WhatsApp, quítalo también allí.", "Eliminar", { dialog = null },
            onConfirm = { dialog = null; model.deletePack(id, onBack) },
        )
        PackDialog.COVER -> StickerChooser("Elige la portada", pack.stickers, false, { dialog = null }) { model.setCover(id, it.first()); dialog = null }
        PackDialog.ADD -> Sheet({ dialog = null }, "Añadir al paquete") {
            ActionRow(Icons.Rounded.AddPhotoAlternate, "Foto, GIF o video", { dialog = null; onCreate() }, detail = "Crea un sticker nuevo y lo guarda aquí")
            ActionRow(Icons.Rounded.EmojiEmotions, "Stickers de la biblioteca", { dialog = PackDialog.FROM_LIBRARY }, detail = "Los que ya tienes creados")
        }
        PackDialog.FROM_LIBRARY -> StickerChooser("Añadir stickers", candidates, true, { dialog = null }) { model.addToPack(id, it); dialog = null }
        null -> Unit
    }
}

@Composable
private fun StickerChooser(title: String, stickers: List<Sticker>, multiple: Boolean, onDismiss: () -> Unit, onChoose: (List<String>) -> Unit) {
    var chosen by remember { mutableStateOf(emptyList<String>()) }
    Sheet(onDismiss, title) {
        if (stickers.isEmpty()) {
            EmptyState(Icons.Rounded.Info, "No quedan stickers", "Todos los de tu biblioteca ya están en este paquete.")
            return@Sheet
        }
        LazyVerticalGrid(
            GridCells.Fixed(4), Modifier.heightIn(max = 420.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(stickers, key = { it.id }) { sticker ->
                StickerCell(sticker, sticker.id in chosen, {
                    if (multiple) chosen = if (sticker.id in chosen) chosen - sticker.id else chosen + sticker.id else onChoose(listOf(sticker.id))
                })
            }
        }
        if (multiple) MainButton("Añadir", { onChoose(chosen) }, Modifier.fillMaxWidth().padding(top = 14.dp), enabled = chosen.isNotEmpty())
    }
}

/** State of the pack in WhatsApp, with one button per pack that WhatsApp needs. */
@Composable
private fun WhatsAppPanel(pack: PackWithStickers, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val whatsApp = context.graph.whatsApp
    var checks by remember { mutableIntStateOf(0) }
    var apps by remember { mutableStateOf<List<WhatsAppApp>?>(null) }
    var added by remember { mutableStateOf<Set<Pair<String, String>>>(emptySet()) }
    val parts = remember(pack) { pack.parts }
    val copies by whatsApp.copies.contents.collectAsStateWithLifecycle()
    // What WhatsApp is being asked, to know what its answer is about: it could even recreate this screen meanwhile.
    var asked by rememberSaveable { mutableStateOf<List<String>?>(null) }

    LifecycleResumeEffect(Unit) {
        checks++
        onPauseOrDispose {}
    }
    LaunchedEffect(checks, pack) {
        withContext(Dispatchers.IO) {
            val installed = whatsApp.installed()
            val present = installed.flatMap { app ->
                parts.map { whatsApp.identifier(pack.pack.id, it) }.filter { whatsApp.isAdded(app, it) }.map { app.packageName to it }
            }.toSet()
            // Lets WhatsApp know that a pack it already has may have changed.
            present.map { it.second }.distinct().forEach(whatsApp::notifyChanged)
            apps = installed
            added = present
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        checks++
        val problem = result.data?.getStringExtra("validation_error")
        val accepted = result.resultCode == Activity.RESULT_OK && problem == null
        asked?.let { (app, identifier) ->
            whatsApp.copies.answered(app, identifier, accepted)
            if (problem != null) onMessage("WhatsApp no aceptó el paquete: $problem")
            // It can answer that it already has the pack, without looking at what is new in it.
            else if (accepted && result.data?.hasExtra("already_added") == true) onMessage("WhatsApp responde que ya lo tiene. Si los cambios no aparecen, quita allí el paquete y añádelo otra vez.")
        }
        asked = null
    }
    fun send(app: WhatsAppApp, identifier: String, name: String) {
        whatsApp.copies.ask(app.packageName, identifier)
        asked = listOf(app.packageName, identifier)
        runCatching { launcher.launch(whatsApp.addIntent(app, identifier, name)) }.onFailure {
            whatsApp.copies.answered(app.packageName, identifier, accepted = false)
            asked = null
            onMessage("Esta versión de WhatsApp no admite paquetes de otras apps")
        }
    }

    Panel(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("WhatsApp", style = MaterialTheme.typography.titleMedium)
            if (parts.size > 1) {
                Hint("WhatsApp no mezcla stickers fijos y animados, así que este paquete se añade en ${parts.size} partes.", icon = Icons.Rounded.Info)
            }
            for (part in parts) {
                val identifier = whatsApp.identifier(pack.pack.id, part)
                val name = WhatsApp.partName(pack.pack, parts, part)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (parts.size > 1) {
                        Text(
                            "${if (part.animated) "Animados" else "Fijos"}: ${count(part.stickers.size, "sticker", "stickers")}",
                            style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    when {
                        !part.isReady -> Hint(
                            "Faltan ${part.missing} ${if (part.animated) "animados" else "fijos"} para llegar al mínimo de ${WhatsAppRules.MIN_PACK} que pide WhatsApp.",
                            icon = Icons.Rounded.Info, color = Studio.Graphics,
                        )
                        apps == null -> Box(Modifier.height(40.dp))
                        apps!!.isEmpty() -> Hint("WhatsApp no está instalado en este teléfono.", icon = Icons.Rounded.Info)
                        else -> for (app in apps!!) {
                            if (app.packageName to identifier in added) {
                                val copy = copies[WhatsAppCopies.key(app.packageName, identifier)]
                                InWhatsApp(app, current = copy?.let { it == WhatsAppCopies.contentsOf(pack, parts, part) }) { send(app, identifier, name) }
                            } else {
                                MainButton("Añadir a ${app.label}", { send(app, identifier, name) }, Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
            if (pack.stickers.any { it.hasSound }) {
                val old = apps.orEmpty().filter { !it.supportsSounds }
                Hint(
                    if (old.isNotEmpty()) {
                        "Tu ${old.first().label} (${old.first().version}) añadirá los stickers sin sonido. Para oírlos necesita la versión ${WhatsAppRules.SOUND_MIN_VERSION} o superior."
                    } else {
                        "El sonido va en un archivo aparte junto al sticker y se oye al tocarlo en el chat."
                    },
                    icon = Icons.Rounded.GraphicEq, color = if (old.isNotEmpty()) Studio.Graphics else Studio.TextFaint,
                )
            }
        }
    }
}

/** A pack WhatsApp already has. [current] is null when it was added before the app kept count of it. */
@Composable
private fun InWhatsApp(app: WhatsAppApp, current: Boolean?, onUpdate: () -> Unit) {
    val changed = current == false
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (changed) Icons.Rounded.Sync else Icons.Rounded.CheckCircle, null, Modifier.size(20.dp), tint = if (changed) Studio.Graphics else Studio.Good)
        Box(Modifier.width(8.dp))
        Text(
            if (changed) "Hay cambios que ${app.label} todavía no tiene" else if (current == true) "En ${app.label} y al día" else "Añadido a ${app.label}",
            Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
        )
        // Reading the pack does not prove that WhatsApp shows it: it can always be sent once more.
        if (current == true) TextButton(onUpdate) { Text("Volver a enviar", color = Studio.TextSoft) }
    }
    when (current) {
        true -> Unit
        false -> MainButton("Actualizar en ${app.label}", onUpdate, Modifier.fillMaxWidth(), icon = Icons.Rounded.Sync)
        null -> SoftButton("Actualizar en ${app.label}", onUpdate, Modifier.fillMaxWidth(), icon = Icons.Rounded.Sync)
    }
}
