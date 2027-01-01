package dev.blakestickeraudio.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.blakestickeraudio.data.ProjectSummary
import dev.blakestickeraudio.design.ActionRow
import dev.blakestickeraudio.design.Sheet
import dev.blakestickeraudio.ui.projects.ProjectRow

/** Asked when leaving a sticker that was started and not finished, so they do not pile up without the user knowing. */
@Composable
fun LeaveSheet(onContinue: () -> Unit, onDiscard: () -> Unit, onKeep: () -> Unit) {
    Sheet(onContinue, "Todavía no has creado el sticker") {
        ActionRow(Icons.Rounded.DeleteOutline, "Descartar", onDiscard, detail = "Se cierra y no queda nada. Tu galería no cambia.", danger = true)
        ActionRow(Icons.Rounded.FolderCopy, "Guardar sin terminar", onKeep, detail = "Queda en Proyectos para seguir otro día")
        ActionRow(Icons.Rounded.Edit, "Seguir editando", onContinue)
    }
}

/** The same when the app was closed with the editor open: there was no chance to ask then. */
@Composable
fun LeftHalfwaySheet(projects: List<ProjectSummary>, onDismiss: () -> Unit, onContinue: (ProjectSummary) -> Unit, onDiscard: () -> Unit, onKeep: () -> Unit) {
    val only = projects.singleOrNull()
    Sheet(onDismiss, if (only != null) "Dejaste un sticker sin terminar" else "Dejaste ${projects.size} stickers sin terminar") {
        if (only != null) {
            ProjectRow(only, { onContinue(only) }, null, Modifier.padding(bottom = 8.dp))
            ActionRow(Icons.Rounded.Edit, "Seguir editando", { onContinue(only) })
        }
        ActionRow(Icons.Rounded.FolderCopy, if (only != null) "Guardar sin terminar" else "Guardarlos sin terminar", onKeep, detail = "En Proyectos, para seguir otro día")
        ActionRow(Icons.Rounded.DeleteOutline, if (only != null) "Descartar" else "Descartarlos", onDiscard, detail = "Tu galería no cambia", danger = true)
    }
}
