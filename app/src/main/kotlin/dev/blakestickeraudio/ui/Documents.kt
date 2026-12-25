package dev.blakestickeraudio.ui

import android.content.Context
import android.net.Uri
import dev.blakestickeraudio.Graph
import dev.blakestickeraudio.data.holdsProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Opens files created by the app, telling packs and projects apart by their content, not by their name. */
object Documents {
    sealed interface Result {
        data class Project(val id: String) : Result
        data class Pack(val id: String) : Result
    }

    suspend fun import(context: Context, graph: Graph, uri: Uri): Result = withContext(Dispatchers.IO) {
        fun open() = context.contentResolver.openInputStream(uri) ?: throw IOException("No se pudo abrir el archivo")
        val isProject = open().use { it.holdsProject() }
        open().use { input ->
            if (isProject) Result.Project(graph.projects.importFrom(input)) else Result.Pack(graph.library.importPack(input, graph.settings.current().publisher))
        }
    }
}
