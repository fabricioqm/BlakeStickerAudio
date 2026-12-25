package dev.blakestickeraudio.ui.export

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.blakestickeraudio.Graph
import dev.blakestickeraudio.data.NewSticker
import dev.blakestickeraudio.data.ProjectRepository
import dev.blakestickeraudio.data.Sticker
import dev.blakestickeraudio.media.ProjectExporter
import dev.blakestickeraudio.media.SoundFile
import dev.blakestickeraudio.media.StickerFile
import dev.blakestickeraudio.model.ExportSettings
import dev.blakestickeraudio.model.ExportTarget
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.model.SteadyProgress
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.WhatsAppRules
import dev.blakestickeraudio.ui.Sharing
import dev.blakestickeraudio.ui.readable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/** A finished file, exactly as it will be saved or shared. */
sealed interface ExportResult {
    class OfSticker(val image: StickerFile, val sound: SoundFile?, val imageFile: File, val soundFile: File?) : ExportResult {
        val problems: List<WhatsAppRules.Problem> = WhatsAppRules.check(
            WhatsAppRules.StickerFacts(
                animated = image.animated, width = WhatsAppRules.STICKER_SIZE, height = WhatsAppRules.STICKER_SIZE, sizeBytes = image.webp.size.toLong(),
                durationMs = image.durationMs, soundBytes = sound?.opus?.size?.toLong(), soundMs = sound?.durationMs,
            ),
        )
    }
    class OfVideo(val file: File) : ExportResult
    class OfProject(val file: File) : ExportResult
}

class ExportViewModel(private val graph: Graph, private val context: Context, val id: String) : ViewModel() {
    var project by mutableStateOf<StickerProject?>(null)
        private set
    var existing by mutableStateOf<Sticker?>(null)
        private set
    var working by mutableStateOf(false)
        private set
    /** Progress of [working], or below zero while it is not known. */
    var progress by mutableStateOf(SteadyProgress.UNKNOWN)
        private set
    /** How many combinations of quality and frame rate it has tried to fit in WhatsApp. */
    var attempt by mutableIntStateOf(0)
        private set
    var result by mutableStateOf<ExportResult?>(null)
        private set
    var notFound by mutableStateOf(false)
        private set
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    // Video decoders and OpenGL contexts belong to the thread that created them.
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "export") }.asCoroutineDispatcher()
    private val folder = File(context.cacheDir, "export/$id")
    private var job: Job? = null

    init {
        viewModelScope.launch {
            val loaded = runCatching { graph.projects.load(id) }.getOrNull()
            if (loaded == null) {
                notFound = true
                return@launch
            }
            existing = loaded.stickerId?.let { graph.library.sticker(it) }
            val target = loaded.export.target ?: if (loaded.mode == ProjectMode.STATIC) ExportTarget.STATIC_STICKER else ExportTarget.ANIMATED_STICKER
            project = loaded.copy(export = loaded.export.copy(target = target))
        }
    }

    fun change(edit: (ExportSettings) -> ExportSettings) {
        val current = project ?: return
        project = current.copy(export = edit(current.export))
        save()
    }

    fun changeFps(fps: Int) {
        project = project?.copy(fps = fps)
        save()
    }

    private fun save() {
        val state = project ?: return
        viewModelScope.launch { graph.projects.save(state) }
    }

    fun generate() {
        val current = project ?: return
        if (working) return
        working = true
        progress = SteadyProgress.UNKNOWN
        attempt = 0
        job = viewModelScope.launch {
            try {
                result = withContext(thread) { create(current) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                messages.tryEmit("No hay memoria suficiente. Cierra otras apps o baja las dimensiones.")
            } catch (e: Exception) {
                messages.tryEmit(e.readable("No se pudo exportar"))
            } finally {
                working = false
            }
        }
    }

    fun cancel() { job?.cancel() }

    /** Back to the settings, keeping them. */
    fun discard() { result = null }

    private suspend fun create(project: StickerProject): ExportResult {
        val settings = project.export
        folder.deleteRecursively()
        folder.mkdirs()
        if (settings.target == ExportTarget.PROJECT) {
            val file = Sharing.prepare(context, "${project.name}.${ProjectRepository.EXTENSION}")
            file.outputStream().use { graph.projects.exportTo(id, it) }
            return ExportResult.OfProject(file)
        }
        val workspace = graph.projects.workspace(id)
        val steady = SteadyProgress { progress = it }
        // Normally the editor has already prepared everything, and this stage does not even start.
        workspace.prepare(project, steady.stage(0.3f))
        val exporting = steady.stage(1f)
        val exporter = ProjectExporter(context, workspace)
        // A new name each time, so no picture cache shows the previous one.
        val stamp = System.currentTimeMillis()
        if (settings.target == ExportTarget.VIDEO) {
            val file = File(folder, "$stamp.mp4")
            exporter.video(project, settings, file, exporting)
            return ExportResult.OfVideo(file)
        }
        val image = if (settings.target == ExportTarget.STATIC_STICKER) {
            exporter.staticSticker(project, settings, if (project.mode == ProjectMode.STATIC) 0 else project.editor.playheadUs.coerceIn(0, (Timeline.totalUs(project) - 1).coerceAtLeast(0)))
        } else {
            // When nothing moves WhatsApp wants a normal image, whose size limit is also different.
            (if (Timeline.isStill(project)) null else exporter.animatedSticker(project, settings, { attempt = it }, exporting).takeIf { it.animated })
                ?: exporter.staticSticker(project, settings)
        }
        val sound = if (settings.includeSound) exporter.stickerSound(project, settings) else null
        val imageFile = File(folder, "$stamp.webp").apply { writeBytes(image.webp) }
        val soundFile = sound?.let { File(folder, "$stamp.opus").apply { writeBytes(it.opus) } }
        return ExportResult.OfSticker(image, sound, imageFile, soundFile)
    }

    /** Saves the sticker in the library and, optionally, in a pack. A blank [newPack] is ignored. */
    fun saveSticker(name: String, emojis: String, replace: Boolean, packId: String?, newPack: String?, onSaved: (String?) -> Unit) {
        val made = result as? ExportResult.OfSticker ?: return
        val current = project ?: return
        if (working) return
        working = true
        viewModelScope.launch {
            try {
                val sticker = graph.library.save(
                    NewSticker(name.trim().ifEmpty { current.name }, made.image.webp, made.sound?.opus, emojis, projectId = id),
                    replaceId = existing?.id?.takeIf { replace },
                )
                val pack = packId ?: newPack?.trim()?.ifEmpty { null }?.let { graph.library.createPack(it, graph.settings.current().publisher) }
                if (pack != null) graph.library.addToPack(pack, listOf(sticker.id))
                val saved = current.copy(stickerId = sticker.id, packId = pack ?: current.packId)
                graph.projects.save(saved)
                project = saved
                existing = sticker
                onSaved(pack)
            } catch (e: IOException) {
                messages.tryEmit(e.readable("No se pudo guardar"))
            } finally {
                working = false
            }
        }
    }

    fun saveVideoToGallery() {
        val made = result as? ExportResult.OfVideo ?: return
        val name = project?.name ?: return
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { copyToGallery(made.file, name) } }
            messages.tryEmit(if (saved.isSuccess) "Video guardado en Películas/BlakeStickerAudio" else "No se pudo guardar el video")
        }
    }

    private fun copyToGallery(file: File, name: String) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name.replace(Regex("[\\\\/:*?\"<>|]"), "-") + ".mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/BlakeStickerAudio")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: throw IOException()
        try {
            (resolver.openOutputStream(uri) ?: throw IOException()).use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    fun attachVideo() {
        val made = result as? ExportResult.OfVideo ?: return
        val sticker = existing ?: return
        viewModelScope.launch {
            graph.library.attachVideo(sticker.id, made.file)
            messages.tryEmit("Video guardado junto a «${sticker.name}»")
        }
    }

    override fun onCleared() {
        // The thread ends after the current job, which is cancelled with this screen.
        thread.executor.execute { folder.deleteRecursively() }
        thread.close()
    }
}
