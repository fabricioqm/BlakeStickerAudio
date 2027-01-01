package dev.blakestickeraudio.ui.projects

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import dev.blakestickeraudio.data.ProjectRepository
import dev.blakestickeraudio.data.ProjectSummary
import dev.blakestickeraudio.design.ActionRow
import dev.blakestickeraudio.design.ConfirmDialog
import dev.blakestickeraudio.design.EmptyState
import dev.blakestickeraudio.design.MainButton
import dev.blakestickeraudio.design.Panel
import dev.blakestickeraudio.design.ProgressOverlay
import dev.blakestickeraudio.design.RoundAction
import dev.blakestickeraudio.design.Sheet
import dev.blakestickeraudio.design.SoftButton
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.TextDialog
import dev.blakestickeraudio.design.TopBar
import dev.blakestickeraudio.design.checkerboard
import dev.blakestickeraudio.graph
import dev.blakestickeraudio.ui.Sharing
import dev.blakestickeraudio.ui.friendlyDate
import dev.blakestickeraudio.ui.shortTime
import dev.blakestickeraudio.ui.readable
import dev.blakestickeraudio.ui.rememberFileSaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ProjectDialog { MENU, RENAME, DELETE }

@Composable
fun ProjectsScreen(onOpen: (String) -> Unit, onCreate: () -> Unit, onImport: (Uri) -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val graph = context.graph
    val scope = rememberCoroutineScope()
    val projects by graph.projects.projects.collectAsStateWithLifecycle(null)
    var chosen by remember { mutableStateOf<ProjectSummary?>(null) }
    var dialog by remember { mutableStateOf<ProjectDialog?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var cleaning by remember { mutableStateOf(false) }
    val unfinished = projects.orEmpty().filter { it.stickerId == null }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(onImport) }

    val save = rememberFileSaver(onMessage)

    suspend fun write(project: ProjectSummary) = withContext(Dispatchers.IO) {
        Sharing.prepare(context, "${project.name}.${ProjectRepository.EXTENSION}").also { file -> file.outputStream().use { graph.projects.exportTo(project.id, it) } }
    }

    fun run(title: String, work: suspend () -> Unit) = scope.launch {
        dialog = null
        busy = title
        try {
            work()
        } catch (e: Exception) {
            onMessage(e.readable("No se pudo completar"))
        } finally {
            busy = null
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            TopBar("Proyectos") { RoundAction(Icons.Rounded.FileOpen, "Importar proyecto", { open.launch(arrayOf("*/*")) }) }
            when {
                projects == null -> Unit
                projects!!.isEmpty() -> EmptyState(
                    Icons.Rounded.FolderCopy, "Nada a medias", "Lo que edites se guarda aquí solo, con sus originales, para seguir cuando quieras.", Modifier.padding(top = 48.dp),
                ) { MainButton("Empezar un proyecto", onCreate, icon = Icons.Rounded.Add) }
                else -> LazyColumn(contentPadding = PaddingValues(Studio.Edge, 4.dp, Studio.Edge, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (unfinished.isNotEmpty()) item(key = "unfinished") {
                        Row(Modifier.fillMaxWidth().padding(start = 4.dp).animateItem(), verticalAlignment = Alignment.CenterVertically) {
                            Text("${unfinished.size} sin terminar", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
                            SoftButton(if (unfinished.size == 1) "Eliminarlo" else "Eliminarlos", { cleaning = true }, compact = true, danger = true)
                        }
                    }
                    items(projects!!, key = { it.id }) { project ->
                        ProjectRow(project, { onOpen(project.id) }, { chosen = project; dialog = ProjectDialog.MENU }, Modifier.animateItem())
                    }
                }
            }
        }
        busy?.let { ProgressOverlay(it, -1f, Modifier.fillMaxSize()) }
    }

    if (cleaning) ConfirmDialog(
        if (unfinished.size == 1) "¿Eliminar el que está sin terminar?" else "¿Eliminar los ${unfinished.size} sin terminar?",
        "Son los que no tienen un sticker guardado, también si solo los exportaste como video. Tu galería, tus stickers y los demás proyectos no cambian.", "Eliminar",
        { cleaning = false },
        onConfirm = {
            cleaning = false
            val ids = unfinished.map { it.id }
            run("Eliminando") { ids.forEach { graph.projects.delete(it) } }
        },
    )
    val project = chosen ?: return
    when (dialog) {
        ProjectDialog.MENU -> Sheet({ dialog = null }, project.name) {
            ActionRow(Icons.Rounded.Edit, "Cambiar nombre", { dialog = ProjectDialog.RENAME })
            ActionRow(Icons.Rounded.ContentCopy, "Duplicar", { run("Duplicando") { graph.projects.duplicate(project.id) } })
            ActionRow(Icons.Rounded.SaveAlt, "Guardar como archivo", { run("Preparando el archivo") { save(write(project)) } }, detail = "Editable, con sus fotos, videos, sonidos y capas")
            ActionRow(Icons.Rounded.IosShare, "Compartir proyecto editable", {
                run("Preparando el archivo") { Sharing.send(context, write(project), "application/octet-stream", "Compartir el proyecto") }
            })
            ActionRow(Icons.Rounded.DeleteOutline, "Eliminar proyecto", { dialog = ProjectDialog.DELETE }, danger = true)
        }
        ProjectDialog.RENAME -> TextDialog("Cambiar nombre", project.name, "Guardar", { dialog = null }, { run("Guardando") { graph.projects.rename(project.id, it) } })
        ProjectDialog.DELETE -> ConfirmDialog(
            "¿Eliminar el proyecto?", "Se borrarán su edición y las copias de los originales guardadas en la app. Los stickers ya creados y tu galería no cambian.",
            "Eliminar", { dialog = null }, onConfirm = { run("Eliminando") { graph.projects.delete(project.id) } },
        )
        null -> Unit
    }
}

@Composable
fun ProjectRow(project: ProjectSummary, onOpen: () -> Unit, onMenu: (() -> Unit)?, modifier: Modifier = Modifier) {
    Panel(modifier.fillMaxWidth(), onOpen) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            ProjectThumbnail(project, Modifier.size(76.dp))
            Column(Modifier.weight(1f).padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(project.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(if (project.animated) Icons.Rounded.Movie else Icons.Rounded.Image, null, Modifier.size(15.dp), tint = Studio.VioletBright)
                    Text(if (project.animated) "Animado, ${shortTime(project.durationMs)}" else "Estático", style = MaterialTheme.typography.bodySmall, color = Studio.TextSoft)
                    if (project.hasAudio) Icon(Icons.Rounded.GraphicEq, "Con sonido", Modifier.size(15.dp), tint = Studio.Sound)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (project.stickerId == null) Text("Sin terminar", style = MaterialTheme.typography.bodySmall, color = Studio.Graphics)
                    Text(friendlyDate(project.updatedAt), style = MaterialTheme.typography.bodySmall, color = Studio.TextFaint)
                }
            }
            if (onMenu != null) RoundAction(Icons.Rounded.MoreVert, "Opciones de ${project.name}", onMenu)
        }
    }
}

@Composable
fun ProjectThumbnail(project: ProjectSummary, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Box(modifier.clip(MaterialTheme.shapes.medium).background(Studio.SurfaceHigh).checkerboard(8.dp)) {
        val key = "${project.id}-${project.updatedAt}"
        AsyncImage(
            remember(key) { ImageRequest.Builder(context).data(context.graph.projects.thumbnail(project.id)).memoryCacheKey(key).build() },
            null, Modifier.fillMaxSize(),
        )
    }
}
