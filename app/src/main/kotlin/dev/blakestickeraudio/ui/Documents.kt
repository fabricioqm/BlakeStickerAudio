package dev.blakestickeraudio.ui

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import dev.blakestickeraudio.Graph
import dev.blakestickeraudio.data.Backup
import dev.blakestickeraudio.data.DocumentKind
import dev.blakestickeraudio.data.documentKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Opens files created by the app, telling packs, projects and safety copies apart by their content, not by their name. */
object Documents {
    sealed interface Result {
        data class Project(val id: String) : Result
        data class Pack(val id: String) : Result
        data class Copy(val restored: Backup.Summary) : Result
    }

    /** @param onProgress only of a safety copy: how long the others take cannot be known */
    suspend fun import(context: Context, graph: Graph, uri: Uri, onProgress: (Float) -> Unit = {}): Result = withContext(Dispatchers.IO) {
        fun open() = context.contentResolver.openInputStream(uri) ?: throw IOException("No se pudo abrir el archivo")
        val kind = open().use { it.documentKind() }
        open().use { input ->
            when (kind) {
                DocumentKind.PROJECT -> Result.Project(graph.projects.importFrom(input))
                DocumentKind.PACK -> Result.Pack(graph.library.importPack(input, graph.settings.current().publisher))
                DocumentKind.BACKUP -> Result.Copy(graph.backup.restore(input, onProgress))
            }
        }
    }

    /** Writes a safety copy where the user chose. If it does not get to the end, no file is left that looks like a good one. */
    suspend fun saveBackup(context: Context, graph: Graph, uri: Uri, onProgress: (Float) -> Unit): Backup.Summary = withContext(Dispatchers.IO) {
        try {
            val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No se pudo escribir en ese lugar")
            val saved = output.use { graph.backup.write(it, onProgress) }
            graph.settings.update { it.copy(lastBackup = System.currentTimeMillis()) }
            saved
        } catch (e: Throwable) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
            throw e
        }
    }
}
