package dev.blakestickeraudio.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import dev.blakestickeraudio.media.MediaIntake
import dev.blakestickeraudio.media.ProjectWorkspace
import dev.blakestickeraudio.media.SafeReader
import dev.blakestickeraudio.media.room
import dev.blakestickeraudio.model.AudioClip
import dev.blakestickeraudio.model.ExportSettings
import dev.blakestickeraudio.model.ImageLayer
import dev.blakestickeraudio.model.MediaSource
import dev.blakestickeraudio.model.OutlineSpec
import dev.blakestickeraudio.model.EditorState
import dev.blakestickeraudio.model.ProjectJson
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.model.SafeFileName
import dev.blakestickeraudio.model.SourceKind
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.checked
import dev.blakestickeraudio.model.printable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

/**
 * Projects saved on the phone. Each one is a folder with its originals, its masks and a `project.json` with every edit,
 * so it can be continued later or moved to another phone as a single file.
 */
class ProjectRepository(
    private val context: Context,
    private val dao: ProjectDao,
    private val settings: SettingsRepository,
    private val reader: SafeReader,
) {
    private val intake = MediaIntake(reader)
    private val root = File(context.filesDir, "projects")
    private val work = File(context.cacheDir, "work")
    private val writing = Mutex()

    val projects: Flow<List<ProjectSummary>> = dao.projects()

    fun workspace(id: String) = ProjectWorkspace(folder(id), File(work, id), reader)
    fun thumbnail(id: String) = File(folder(id), "thumb.webp")
    private fun folder(id: String): File {
        require(id.isNotEmpty() && id.all { it.isLetterOrDigit() }) { "Identificador no válido" }
        return File(root, id)
    }

    fun exists(id: String) = File(folder(id), FILE).isFile

    suspend fun create(mode: ProjectMode, name: String): StickerProject {
        val defaults = settings.current()
        val now = System.currentTimeMillis()
        val project = StickerProject(
            id = newId(), name = name, mode = mode, createdAt = now, updatedAt = now,
            fps = defaults.fps,
            outline = OutlineSpec(enabled = defaults.outline, width = defaults.outlineWidth),
            export = ExportSettings(
                quality = defaults.quality, includeSound = defaults.includeSound, normalizeSound = defaults.normalizeSound,
                smooth = defaults.smooth, videoSize = defaults.videoSize,
            ),
            editor = EditorState(previewBackground = defaults.previewBackground),
        )
        save(project)
        return project
    }

    /** @param clean remove files no longer in use. Only when nobody can undo to a state that needs them. */
    suspend fun load(id: String, clean: Boolean = false): StickerProject? = withContext(Dispatchers.IO) {
        val file = File(folder(id), FILE)
        if (!file.exists()) return@withContext null
        val project = ProjectJson.decodeFromString(StickerProject.serializer(), file.readText())
        if (!clean) return@withContext project
        val workspace = workspace(id)
        val used = usedSources(project)
        val sources = project.sources.filter { it.id in used }
        val names = sources.map { it.fileName }.toSet()
        workspace.sourcesDir.listFiles()?.filter { it.name !in names }?.forEach { it.delete() }
        val masks = project.maskFiles
        workspace.masksDir.listFiles()?.filter { it.name !in masks }?.forEach { it.delete() }
        project.copy(sources = sources)
    }

    private fun usedSources(project: StickerProject): Set<String> =
        project.clips.map { it.sourceId }.toSet() + project.audio.map(AudioClip::sourceId) +
            project.layers.filterIsInstance<ImageLayer>().map { it.sourceId }

    private val StickerProject.maskFiles: List<String>
        get() = clips.flatMap { listOfNotNull(it.maskFile, it.frameMasksFile) } + layers.mapNotNull { (it as? ImageLayer)?.maskFile }

    suspend fun save(project: StickerProject) = withContext(Dispatchers.IO) {
        writing.withLock {
            val folder = folder(project.id).apply { mkdirs() }
            // Written aside and then renamed: a crash in the middle never damages the saved project.
            val temporary = File(folder, "$FILE.tmp")
            FileOutputStream(temporary).use { out ->
                out.write(ProjectJson.encodeToString(StickerProject.serializer(), project).toByteArray())
                out.fd.sync()
            }
            if (!temporary.renameTo(File(folder, FILE))) throw IOException("No se pudo guardar el proyecto")
            dao.save(
                ProjectSummary(
                    id = project.id, name = project.name, animated = project.mode == ProjectMode.ANIMATED,
                    durationMs = if (project.mode == ProjectMode.ANIMATED) Timeline.totalUs(project) / 1000 else 0,
                    hasAudio = project.audio.isNotEmpty(), elementCount = project.clips.size + project.layers.size + project.audio.size,
                    stickerId = project.stickerId, createdAt = project.createdAt, updatedAt = project.updatedAt,
                ),
            )
        }
    }

    suspend fun saveThumbnail(id: String, picture: Bitmap) = withContext(Dispatchers.IO) {
        if (!folder(id).exists()) return@withContext
        val temporary = File(folder(id), "thumb.tmp")
        FileOutputStream(temporary).use { picture.compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, it) }
        temporary.renameTo(thumbnail(id))
    }

    /** Copies a file into the project and finds out what it contains. Of a photo, a clean copy is kept: see [MediaIntake]. */
    suspend fun addSource(projectId: String, uri: Uri): MediaSource = withContext(Dispatchers.IO) {
        var name = "Archivo"
        if (uri.scheme == "content") {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) name = it.getString(0)?.printable()?.take(200)?.ifBlank { null } ?: name
                }
            }
        } else {
            name = uri.lastPathSegment ?: name
        }
        val extension = name.substringAfterLast('.', "").lowercase().takeIf { it.length in 2..5 && it.all { c -> c in 'a'..'z' || c in '0'..'9' } }
            ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(context.contentResolver.getType(uri)) ?: "bin"
        addSource(projectId, name, extension) { target ->
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("No se pudo abrir $name")
            // The app that shares it could go on sending data forever.
            input.use { from -> FileOutputStream(target).use { from.copyLimited(it, root.room(MAX_SOURCE)) { ensureActive() } } }
        }
    }

    suspend fun addSource(projectId: String, name: String, extension: String, write: (File) -> Unit): MediaSource =
        withContext(Dispatchers.IO) {
            val id = newId()
            val target = File(workspace(projectId).sourcesDir.apply { mkdirs() }, "$id.$extension")
            try {
                write(target)
                val info = intake.accept(target)
                MediaSource(
                    id = id, kind = info.kind, fileName = target.name, displayName = name, mimeType = info.mimeType,
                    width = info.width, height = info.height, durationUs = info.durationUs, hasAudio = info.hasAudio,
                    sizeBytes = target.length(), frames = info.frames,
                )
            } catch (e: Throwable) {
                target.delete()
                throw e
            }
        }

    suspend fun rename(id: String, name: String) {
        val project = load(id) ?: return
        save(project.copy(name = name.trim().ifEmpty { project.name }, updatedAt = System.currentTimeMillis()))
    }

    suspend fun duplicate(id: String): String? = withContext(Dispatchers.IO) {
        val project = load(id) ?: return@withContext null
        val now = System.currentTimeMillis()
        val copy = project.copy(id = newId(), name = "${project.name} (copia)", createdAt = now, updatedAt = now, stickerId = null)
        folder(id).copyRecursively(folder(copy.id))
        save(copy)
        copy.id
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        // Not while it is being saved: half of it would come back.
        writing.withLock {
            dao.delete(id)
            folder(id).deleteRecursively()
        }
        File(work, id).deleteRecursively()
        decided(id)
    }

    /** A project just started: until the user says what to do with it, it is not one more of theirs. */
    suspend fun started(id: String) = settings.update { it.copy(undecided = it.undecided + id) }

    /** It became a sticker, or the user wants to keep it as it is. */
    suspend fun decided(id: String) { if (isUndecided(id)) settings.update { it.copy(undecided = it.undecided - id) } }

    suspend fun isUndecided(id: String) = id in settings.current().undecided

    /** Those left halfway when Android closed the app, or the user did, with the editor open. */
    suspend fun leftHalfway(): List<ProjectSummary> {
        val ids = settings.current().undecided
        if (ids.isEmpty()) return emptyList()
        val found = projects.first().filter { it.id in ids }
        val (pending, rest) = found.partition { it.stickerId == null && it.elementCount > 0 }
        // Without any content there is nothing to ask about.
        rest.filter { it.stickerId == null }.forEach { delete(it.id) }
        settings.update { it.copy(undecided = it.undecided intersect pending.map { project -> project.id }.toSet()) }
        return pending
    }

    /** Writes the whole project, originals included, as a single file. */
    suspend fun exportTo(id: String, output: OutputStream) = withContext(Dispatchers.IO) {
        val folder = folder(id)
        ZipOutputStream(output.buffered()).use { zip ->
            // The media is already compressed.
            zip.setLevel(1)
            zip.write("type.txt", TYPE.byteInputStream())
            for (file in listOf(File(folder, FILE), thumbnail(id))) if (file.exists()) zip.write(file.name, file.inputStream())
            for (name in listOf("sources", "masks")) {
                File(folder, name).listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }?.forEach { zip.write("$name/${it.name}", it.inputStream()) }
            }
        }
    }

    /** Opens a project that anyone may have made, as a new one. */
    suspend fun importFrom(input: InputStream): String = newId().also { id ->
        open(id, input) { project, now -> project.copy(stickerId = null, packId = null, updatedAt = now) }
    }

    /** Puts back a project of a safety copy, which is still the same one. */
    internal suspend fun restore(id: String, input: InputStream) =
        open(id, input) { project, now -> project.copy(updatedAt = project.updatedAt.coerceIn(0, now)) }

    /** It only gets a place among the user's once all of it has been checked. */
    private suspend fun open(id: String, input: InputStream, adopt: (StickerProject, now: Long) -> StickerProject) = withContext(Dispatchers.IO) {
        if (folder(id).exists()) throw IOException("El proyecto ya está en la app")
        val temporary = File(context.cacheDir, "$IMPORT$id")
        try {
            input.unpack(temporary.room(MAX_IMPORT), MAX_ENTRIES, { ensureActive() }) { name ->
                // Only the expected names are accepted: a manipulated file cannot write anywhere else.
                if (ENTRY.matches(name)) Unpacked(File(temporary, name), if (name == FILE) MAX_JSON else MAX_IMPORT) else null
            }
            val file = File(temporary, FILE)
            if (!file.exists()) throw IOException("El archivo no contiene un proyecto")
            val read = runCatching { ProjectJson.decodeFromString(StickerProject.serializer(), file.readText()) }
                .getOrElse { throw IOException("El proyecto está dañado o es de una versión más nueva") }
            val project = try {
                read.checked()
            } catch (e: IllegalArgumentException) {
                throw IOException(e.message)
            }
            val names = project.sources.map { "sources/${it.fileName}" } + project.maskFiles.map { "masks/$it" }
            if (names.any { !File(temporary, it).isFile }) throw IOException("Al proyecto le faltan archivos")
            for (name in project.sources.filter { it.kind == SourceKind.IMAGE }.map { it.fileName }.distinct()) {
                ensureActive()
                intake.rebuild(File(temporary, "sources/$name"))
            }
            // The app makes it again when the project is edited.
            File(temporary, "thumb.webp").let { if (it.exists()) try { intake.rebuild(it) } catch (_: IOException) { it.delete() } }
            root.mkdirs()
            if (!temporary.renameTo(folder(id))) throw IOException("No se pudo guardar el proyecto")
            val now = System.currentTimeMillis()
            save(adopt(project, now).copy(id = id, createdAt = project.createdAt.coerceIn(0, now)))
        } catch (e: Throwable) {
            folder(id).deleteRecursively()
            throw e
        } finally {
            temporary.deleteRecursively()
        }
    }

    suspend fun storageBytes(): Long = withContext(Dispatchers.IO) { root.sizeOnDisk() }
    suspend fun cacheBytes(): Long = withContext(Dispatchers.IO) { context.cacheDir.sizeOnDisk() }

    /** Everything in the cache can be prepared again from the originals. */
    suspend fun clearCache() = withContext(Dispatchers.IO) { context.cacheDir.listFiles()?.forEach { it.deleteRecursively() } }

    /** Deletes what was being recorded, imported or exported when Android closed the app. What is recent may be in use. */
    suspend fun deleteLeftovers() = withContext(Dispatchers.IO) {
        val limit = System.currentTimeMillis() - 24 * 3_600_000L
        val exports = File(context.cacheDir, "export").listFiles().orEmpty()
        val others = context.cacheDir.listFiles().orEmpty().filter { it.name.startsWith(RECORDING) || it.name.startsWith(IMPORT) }
        for (file in others + exports) if (file.lastModified() < limit) file.deleteRecursively()
    }

    companion object {
        const val EXTENSION = "bsaproj"

        /** Start of the names of the temporary files in the cache. */
        const val RECORDING = "recording-"
        internal const val IMPORT = "import-"
        internal const val FILE = "project.json"
        private const val TYPE = "BlakeStickerAudio project 1"
        private const val MAX_SOURCE = 2L * 1024 * 1024 * 1024
        internal const val MAX_IMPORT = 2L * 1024 * 1024 * 1024
        private const val MAX_JSON = 16L * 1024 * 1024
        private const val MAX_ENTRIES = 5_000
        private val ENTRY = Regex("""project\.json|thumb\.webp|(sources|masks)/${SafeFileName.pattern}""")
    }
}

internal fun File.sizeOnDisk(): Long = walkBottomUp().filter { it.isFile }.sumOf { it.length() }

internal fun ZipOutputStream.write(name: String, input: InputStream) {
    putNextEntry(ZipEntry(name))
    input.use { it.copyTo(this, 1 shl 16) }
    closeEntry()
}
