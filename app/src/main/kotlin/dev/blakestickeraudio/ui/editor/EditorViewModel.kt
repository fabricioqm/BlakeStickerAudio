package dev.blakestickeraudio.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaRecorder
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.blakestickeraudio.Graph
import dev.blakestickeraudio.codec.Pcm
import dev.blakestickeraudio.data.newId
import dev.blakestickeraudio.media.BackgroundRemover
import dev.blakestickeraudio.media.FrameStore
import dev.blakestickeraudio.media.Mask
import dev.blakestickeraudio.media.Masks
import dev.blakestickeraudio.media.PcmPlayer
import dev.blakestickeraudio.media.ProjectAssets
import dev.blakestickeraudio.media.ProjectRenderer
import dev.blakestickeraudio.media.StillImages
import dev.blakestickeraudio.model.AudioClip
import dev.blakestickeraudio.model.AudioOrigin
import dev.blakestickeraudio.model.CropSpec
import dev.blakestickeraudio.model.EditorState
import dev.blakestickeraudio.model.ImageLayer
import dev.blakestickeraudio.model.Layer
import dev.blakestickeraudio.model.MediaSource
import dev.blakestickeraudio.model.PreviewBackground
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.model.SourceKind
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.TimeRange
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.Transform
import dev.blakestickeraudio.model.VisualClip
import dev.blakestickeraudio.model.withId
import dev.blakestickeraudio.model.withTransform
import dev.blakestickeraudio.ui.importer.ImportPurpose
import dev.blakestickeraudio.ui.importer.Picked
import dev.blakestickeraudio.ui.readable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/** What is selected in the editor. */
sealed interface Selection {
    data class Clip(val clip: VisualClip, val source: MediaSource) : Selection
    data class Element(val layer: Layer) : Selection
    data class Sound(val clip: AudioClip, val source: MediaSource) : Selection
}

enum class EditorPanel { STYLE, SHAPES, DRAW, OUTLINE, CANVAS, ANIMATION, POSITION, SPEED, VOLUME, COLOR, MOTION, DURATION, RECORD }

/** Editors that take the whole screen. */
sealed interface FullEditor {
    data class Crop(val id: String) : FullEditor
    data class Background(val id: String) : FullEditor
    data class Frames(val clipId: String) : FullEditor
    data class Segment(val clipId: String) : FullEditor
}

class Busy(val title: String, val progress: Float, val cancel: (() -> Unit)?)

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModel(private val graph: Graph, private val context: Context, val id: String) : ViewModel() {
    var project by mutableStateOf<StickerProject?>(null)
        private set
    var selectedId by mutableStateOf<String?>(null)
        private set
    var playheadUs by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set
    var frame by mutableStateOf<ImageBitmap?>(null)
        private set
    var undoCount by mutableIntStateOf(0)
        private set
    var redoCount by mutableIntStateOf(0)
        private set
    var busy by mutableStateOf<Busy?>(null)
        private set
    var notFound by mutableStateOf(false)
        private set
    var panel by mutableStateOf<EditorPanel?>(null)
    var fullEditor by mutableStateOf<FullEditor?>(null)

    /** Hides the text being typed in the panel or similar temporary changes from the canvas selection. */
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** Sound level of each source, 50 values per second. */
    val peaks = mutableStateMapOf<String, FloatArray>()
    private val thumbnails = mutableStateMapOf<String, ImageBitmap>()
    private val requestedThumbnails = HashSet<String>()

    /** Raised when new media is ready, so thumbnails that could not be read yet are tried again. */
    private var prepared by mutableIntStateOf(0)

    val workspace = graph.projects.workspace(id)
    private val renderThread = Executors.newSingleThreadExecutor { Thread(it, "preview-render") }.asCoroutineDispatcher()
    private val mediaThread = Executors.newSingleThreadExecutor { Thread(it, "preview-media") }.asCoroutineDispatcher()
    private val assets = ProjectAssets(context, workspace, exporting = false)
    private val renderer = ProjectRenderer(assets)
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val player = PcmPlayer()

    private val undo = ArrayDeque<StickerProject>()
    private val redo = ArrayDeque<StickerProject>()
    private var gesture: Any? = null
    private var saveJob: Job? = null

    /** The last state this editor saved. */
    private var written: StickerProject? = null
    private var playJob: Job? = null
    private var workJob: Job? = null
    private var mixed: Triple<List<AudioClip>, Long, ShortArray>? = null
    private var playSide = FULL_SIDE

    val selection: Selection?
        get() {
            val p = project ?: return null
            val id = selectedId ?: return null
            p.clips.firstOrNull { it.id == id }?.let { clip -> return p.source(clip.sourceId)?.let { Selection.Clip(clip, it) } }
            p.layers.firstOrNull { it.id == id }?.let { return Selection.Element(it) }
            p.audio.firstOrNull { it.id == id }?.let { clip -> return p.source(clip.sourceId)?.let { Selection.Sound(clip, it) } }
            return null
        }

    /** The selected element while it can be seen: what is not on the canvas at this instant cannot be moved there. */
    val selectedOnCanvas: String?
        get() {
            val p = project ?: return null
            return selectedId?.takeIf { id -> Timeline.locate(p, playheadUs)?.clip?.id == id || Timeline.visibleLayers(p, playheadUs).any { it.id == id } }
        }

    val totalUs: Long get() = project?.let { Timeline.totalUs(it) } ?: 0
    val isAnimated: Boolean get() = project?.mode == ProjectMode.ANIMATED

    init {
        viewModelScope.launch(renderThread) { renderLoop() }
        viewModelScope.launch {
            val loaded = runCatching { graph.projects.load(id, clean = true) }.getOrNull()
            if (loaded == null) {
                notFound = true
                return@launch
            }
            project = loaded
            playheadUs = loaded.editor.playheadUs.coerceIn(0, Timeline.totalUs(loaded))
            selectedId = loaded.editor.selectedId
            prepare()
        }
    }

    // ---- Preparing media -------------------------------------------------------------------------------------------

    /** Extracts preview frames and sound for whatever is new. */
    private suspend fun prepare() {
        val p = project ?: return
        try {
            withContext(mediaThread) {
                workspace.prepare(p) { progress -> busy = Busy("Preparando la edición", progress, null) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            messages.tryEmit(e.readable("No se pudo preparar un archivo"))
        } finally {
            busy = null
        }
        prepared++
        withContext(renderThread) { assets.refresh() }
        withContext(Dispatchers.Default) {
            for (sound in p.audio) {
                if (sound.sourceId in peaks) continue
                val pcm = workspace.openPcm(sound.sourceId) ?: continue
                val frames = pcm.limit() / Pcm.CHANNELS
                val levels = Pcm.peaks(pcm, 0, frames, max(1, (frames.toLong() * PEAKS_PER_SECOND / Pcm.SAMPLE_RATE).toInt()))
                // Drawn relative to its loudest moment: a quiet recording must be as easy to cut as a loud one.
                val loudest = max(0.05f, levels.maxOrNull() ?: 1f)
                peaks[sound.sourceId] = FloatArray(levels.size) { levels[it] / loudest * 0.9f }
            }
        }
        requestFrame()
        project?.let { cover(it) }
    }

    private fun work(title: String, block: suspend () -> Unit) {
        pause()
        workJob?.cancel()
        workJob = viewModelScope.launch {
            busy = Busy(title, -1f) { workJob?.cancel() }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.tryEmit(e.readable("No se pudo completar"))
            } finally {
                busy = null
            }
        }
    }

    fun add(picks: List<Picked>, purpose: ImportPurpose) = work("Copiando los originales") {
        val before = project ?: return@work
        val replacing = (selection as? Selection.Sound)?.clip
        val at = if (purpose == ImportPurpose.AUDIO && playheadUs < totalUs - 50_000) playheadUs else 0
        val forSound = purpose == ImportPurpose.AUDIO || purpose == ImportPurpose.REPLACE_AUDIO
        if (forSound) {
            var next = before
            for (pick in picks) {
                val source = graph.projects.addSource(id, Uri.parse(pick.uri))
                if (!source.hasAudio) {
                    messages.tryEmit("Ese archivo no tiene sonido")
                    continue
                }
                val origin = if (source.kind == SourceKind.VIDEO) AudioOrigin.EXTRACTED else AudioOrigin.IMPORTED
                var clip = graph.factory.sound(source, origin, at)
                if (purpose == ImportPurpose.REPLACE_AUDIO && replacing != null) {
                    // Takes the place of the previous sound, with its settings.
                    clip = clip.copy(startUs = replacing.startUs, volume = replacing.volume, fadeInUs = replacing.fadeInUs, fadeOutUs = replacing.fadeOutUs)
                    next = next.copy(audio = next.audio.map { if (it.id == replacing.id) clip else it }, sources = next.sources + source)
                } else {
                    next = next.copy(audio = next.audio + clip, sources = next.sources + source)
                }
                selectedId = clip.id
            }
            commit(next)
        } else {
            val added = graph.factory.add(before, picks, asLayer = purpose == ImportPurpose.LAYER && before.clips.isNotEmpty(), atUs = 0)
            commit(added.project)
            added.selectedId?.let { selectedId = it }
            added.failures.firstOrNull()?.let { messages.tryEmit(it) }
            if (added.separatedAudio) messages.tryEmit("Video y audio en pistas separadas")
            if (purpose != ImportPurpose.LAYER) added.selectedId?.let { seek(Timeline.clipStartUs(added.project, it)) }
        }
        prepare()
    }

    // ---- Editing and history ---------------------------------------------------------------------------------------

    /**
     * Applies a change. Consecutive changes with the same [key], such as those of one drag, are undone together; call
     * [endGesture] when the finger is lifted.
     */
    fun edit(key: Any? = null, change: (StickerProject) -> StickerProject) {
        val before = project ?: return
        val after = change(before)
        if (after == before) return
        if (key == null || key != gesture) remember(before)
        gesture = key
        apply(before, after)
    }

    fun endGesture() { gesture = null }

    private fun commit(after: StickerProject) {
        val before = project ?: return
        remember(before)
        gesture = null
        apply(before, after)
    }

    private fun remember(state: StickerProject) {
        undo.addLast(state)
        while (undo.size > HISTORY) undo.removeFirst()
        redo.clear()
        undoCount = undo.size
        redoCount = 0
    }

    private fun apply(before: StickerProject, after: StickerProject) {
        project = after.copy(updatedAt = System.currentTimeMillis())
        if (playing && (after.audio != before.audio || after.clips.size != before.clips.size || Timeline.totalUs(after) != Timeline.totalUs(before))) pause()
        val total = Timeline.totalUs(after)
        if (playheadUs > total) playheadUs = total
        requestFrame()
        saveSoon()
    }

    fun undo() = travel(undo, redo)
    fun redo() = travel(redo, undo)

    private fun travel(from: ArrayDeque<StickerProject>, to: ArrayDeque<StickerProject>) {
        val current = project ?: return
        val target = from.removeLastOrNull() ?: return
        to.addLast(current)
        gesture = null
        undoCount = undo.size
        redoCount = redo.size
        // Export settings and the created sticker are not part of what is being drawn.
        apply(current, target.copy(export = current.export, editor = current.editor, stickerId = current.stickerId, name = current.name, sources = (current.sources + target.sources).distinctBy { it.id }))
        if (selection == null) selectedId = null
        viewModelScope.launch { prepare() }
    }

    // How the project is being looked at: saved with it, but there is nothing to undo.

    fun setPreviewBackground(value: PreviewBackground) = look { it.copy(previewBackground = value) }
    fun zoomTimeline(by: Float) = look { it.copy(pixelsPerSecond = (it.pixelsPerSecond * by).coerceIn(24f, 480f)) }

    private fun look(change: (EditorState) -> EditorState) {
        project = project?.let { it.copy(editor = change(it.editor)) }
        saveSoon()
    }

    fun select(id: String?) {
        if (id != selectedId) {
            selectedId = id
            if (panel != null && panel !in SHARED_PANELS) panel = null
        }
    }

    fun updateClip(id: String, key: Any? = null, change: (VisualClip) -> VisualClip) =
        edit(key) { p -> p.copy(clips = p.clips.map { if (it.id == id) change(it) else it }) }

    fun updateLayer(id: String, key: Any? = null, change: (Layer) -> Layer) =
        edit(key) { p -> p.copy(layers = p.layers.map { if (it.id == id) change(it) else it }) }

    fun updateAudio(id: String, key: Any? = null, change: (AudioClip) -> AudioClip) =
        edit(key) { p -> p.copy(audio = p.audio.map { if (it.id == id) change(it) else it }) }

    /** Position, size and angle of a clip or layer. */
    fun transform(id: String, key: Any? = null, change: (Transform) -> Transform) = edit(key) { p ->
        p.copy(
            clips = p.clips.map { if (it.id == id) it.copy(transform = change(it.transform)) else it },
            layers = p.layers.map { if (it.id == id) it.withTransform(change(it.transform)) else it },
        )
    }

    fun addLayer(layer: Layer) {
        edit { it.copy(layers = it.layers + layer) }
        selectedId = layer.id
    }

    fun deleteSelected() {
        val id = selectedId ?: return
        edit { p -> p.copy(clips = p.clips.filter { it.id != id }, layers = p.layers.filter { it.id != id }, audio = p.audio.filter { it.id != id }) }
        selectedId = null
        panel = null
    }

    fun duplicateSelected() {
        val id = newId()
        when (val chosen = selection) {
            is Selection.Clip -> edit { p ->
                val at = p.clips.indexOfFirst { it.id == chosen.clip.id }
                p.copy(clips = p.clips.toMutableList().apply { add(at + 1, chosen.clip.copy(id = id)) })
            }
            is Selection.Element -> edit { p ->
                val moved = chosen.layer.transform.let { it.copy(cx = (it.cx + 0.05f).coerceAtMost(1f), cy = (it.cy + 0.05f).coerceAtMost(1f)) }
                p.copy(layers = p.layers + chosen.layer.withId(id).withTransform(moved))
            }
            is Selection.Sound -> edit { p -> p.copy(audio = p.audio + chosen.clip.copy(id = id, startUs = chosen.clip.endUs)) }
            null -> return
        }
        selectedId = id
        showStart(id)
    }

    /** Moves the time to where a clip or a sound begins, so a new copy is on screen. */
    private fun showStart(id: String) {
        val p = project ?: return
        when {
            p.clips.any { it.id == id } -> seek(Timeline.clipStartUs(p, id))
            else -> p.audio.firstOrNull { it.id == id }?.let { seek(it.startUs) }
        }
    }

    fun splitSelected() {
        when (val chosen = selection) {
            is Selection.Clip -> {
                val p = project ?: return
                val local = playheadUs % Timeline.cycleUs(p) - Timeline.clipStartUs(p, chosen.clip.id)
                val parts = Timeline.split(chosen.clip, local, newId())
                if (parts == null) {
                    messages.tryEmit("Lleva el cursor al punto del clip donde quieras dividir")
                    return
                }
                edit { it.copy(clips = it.clips.flatMap { clip -> if (clip.id == chosen.clip.id) listOf(parts.first, parts.second) else listOf(clip) }) }
            }
            is Selection.Sound -> {
                val clip = chosen.clip
                val local = playheadUs - clip.startUs
                if (local < MIN_SOUND_US || clip.lengthUs - local < MIN_SOUND_US) {
                    messages.tryEmit("Lleva el cursor al punto del sonido donde quieras dividir")
                    return
                }
                val at = clip.inUs + (local * clip.speed.toDouble()).toLong()
                val second = clip.copy(id = newId(), inUs = at, startUs = clip.startUs + local, fadeInUs = 0)
                edit { p -> p.copy(audio = p.audio.flatMap { if (it.id == clip.id) listOf(clip.copy(outUs = at, fadeOutUs = 0), second) else listOf(it) }) }
            }
            else -> Unit
        }
    }

    /** Changes the order of a clip in time, or of a layer in depth. */
    fun moveSelected(by: Int) {
        val id = selectedId ?: return
        edit { p ->
            p.copy(clips = p.clips.moved(p.clips.indexOfFirst { it.id == id }, by), layers = p.layers.moved(p.layers.indexOfFirst { it.id == id }, by))
        }
        project?.let { p -> if (p.clips.any { it.id == id }) seek(Timeline.clipStartUs(p, id)) }
    }

    private fun <T> List<T>.moved(from: Int, by: Int): List<T> {
        val to = from + by
        if (from < 0 || to !in indices) return this
        return toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Puts the sound of a video on its own track. */
    fun extractAudio(clip: VisualClip, source: MediaSource) = work("Extrayendo el sonido") {
        val p = project ?: return@work
        val sound = graph.factory.extracted(source, clip, Timeline.clipStartUs(p, clip.id))
        commit(p.copy(audio = p.audio + sound))
        selectedId = sound.id
        prepare()
        messages.tryEmit("Sonido en su propia pista")
    }

    /** Prepares another part of a video; the original is complete in the project. */
    fun changeSegment(clipId: String, fromUs: Long, toUs: Long) = work("Preparando el tramo") {
        updateClip(clipId) { it.copy(windowInUs = fromUs, windowOutUs = toUs, inUs = fromUs, outUs = toUs, cuts = emptyList(), frameMasksFile = null) }
        prepare()
    }

    // ---- Playback and preview --------------------------------------------------------------------------------------

    fun seek(timeUs: Long) {
        if (playing) pause()
        playheadUs = timeUs.coerceIn(0, totalUs)
        requestFrame()
    }

    fun togglePlay() = if (playing) pause() else play()

    fun pause() {
        playing = false
        playJob?.cancel()
        player.stop()
        requestFrame()
        saveSoon()
    }

    fun play() {
        val p = project ?: return
        if (playing || busy != null) return
        playing = true
        playSide = FULL_SIDE
        playJob = viewModelScope.launch {
            val total = Timeline.totalUs(p)
            val sound = if (Timeline.audioEndUs(p) > 0) withContext(Dispatchers.Default) { mix(p, total) } else null
            if (playheadUs >= total - 60_000) playheadUs = 0
            while (isActive) {
                val from = playheadUs
                if (sound != null) player.play(sound, from) {}
                val started = SystemClock.elapsedRealtimeNanos()
                var lastFrame = -1L
                while (isActive) {
                    // The sound card is the clock when there is sound: ears notice a delay before eyes do.
                    val now = if (sound != null) player.positionUs ?: total else from + (SystemClock.elapsedRealtimeNanos() - started) / 1000
                    if (now >= total) break
                    playheadUs = now
                    val fps = project?.fps ?: 15
                    val index = now * fps / 1_000_000
                    if (index != lastFrame) {
                        lastFrame = index
                        requestFrame()
                    }
                    delay(12)
                }
                player.stop()
                playheadUs = 0
            }
        }
    }

    private fun mix(p: StickerProject, total: Long): ShortArray {
        mixed?.let { (clips, duration, samples) -> if (clips == p.audio && duration == total) return samples }
        return workspace.mix(p.audio, total).also { mixed = Triple(p.audio, total, it) }
    }

    private fun requestFrame() { requests.trySend(Unit) }

    private suspend fun renderLoop() {
        // Compose may still be drawing the previous picture, so they are used in turns.
        val pictures = arrayOfNulls<Bitmap>(3)
        var turn = 0
        for (request in requests) {
            val p = project ?: continue
            val side = if (playing) playSide else FULL_SIDE
            val scale = side / max(p.canvas.width, p.canvas.height)
            val width = (p.canvas.width * scale).roundToInt()
            val height = (p.canvas.height * scale).roundToInt()
            turn = (turn + 1) % pictures.size
            val picture = pictures[turn]?.takeIf { it.width == width && it.height == height }
                ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { pictures[turn] = it }
            val started = SystemClock.elapsedRealtime()
            val time = if (p.mode == ProjectMode.STATIC) 0 else playheadUs.coerceAtMost((Timeline.totalUs(p) - 1).coerceAtLeast(0))
            runCatching { renderer.render(p, Timeline.quantize(time, p.fps), picture) }
            frame = picture.asImageBitmap()
            if (playing) {
                // On modest phones it is better to lose some sharpness while playing than to skip frames.
                val spent = SystemClock.elapsedRealtime() - started
                if (spent > 900 / p.fps && playSide > MIN_SIDE) playSide = max(MIN_SIDE, playSide * 3 / 4)
            }
        }
    }

    // ---- Thumbnails ------------------------------------------------------------------------------------------------

    /** Small picture of a clip for the timeline. Returns null while it loads; the state change redraws it. */
    fun thumbnail(clip: VisualClip, source: MediaSource, sourceUs: Long): ImageBitmap? {
        val still = source.kind == SourceKind.IMAGE
        // Rounded so that neighboring positions share the same picture.
        val time = if (still) 0 else sourceUs / THUMBNAIL_STEP_US * THUMBNAIL_STEP_US
        val key = "${source.id}@$time"
        thumbnails[key]?.let { return it }
        prepared
        if (requestedThumbnails.add(key)) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    if (still) {
                        StillImages.load(workspace.sourceFile(source), 128)
                    } else {
                        FrameStore.open(workspace.framesFile(source, clip))?.use { it.bitmap(it.indexAt(max(time, clip.windowInUs)), 4) }
                    }
                }.getOrNull()?.let { thumbnails[key] = it.asImageBitmap() } ?: withContext(Dispatchers.Main) { requestedThumbnails.remove(key) }
            }
        }
        return null
    }

    fun openFrames(clip: VisualClip, source: MediaSource): FrameStore? = FrameStore.open(workspace.framesFile(source, clip))

    /** Whole picture of a clip or layer, without crop or transparency, to work on it. */
    suspend fun sourcePicture(id: String): Bitmap? = withContext(Dispatchers.IO) {
        val p = project ?: return@withContext null
        val clip = p.clips.firstOrNull { it.id == id }
        val source = p.source(clip?.sourceId ?: (p.layers.firstOrNull { it.id == id } as? ImageLayer)?.sourceId ?: return@withContext null)
            ?: return@withContext null
        runCatching {
            if (source.kind == SourceKind.IMAGE || clip == null) {
                StillImages.load(workspace.sourceFile(source), 1440)
            } else {
                val shown = Timeline.locate(p, playheadUs)?.takeIf { it.clip.id == id }?.sourceUs ?: clip.inUs
                openFrames(clip, source)?.use { it.bitmap(it.indexAt(shown)) }
            }
        }.getOrNull()
    }

    // ---- Background removal ----------------------------------------------------------------------------------------

    /** Original picture and current mask of a still image, to edit them. */
    suspend fun openMask(id: String): Pair<Bitmap, Mask>? = withContext(Dispatchers.IO) {
        val p = project ?: return@withContext null
        val clip = p.clips.firstOrNull { it.id == id }
        val layer = p.layers.firstOrNull { it.id == id } as? ImageLayer
        val source = p.source(clip?.sourceId ?: layer?.sourceId ?: return@withContext null) ?: return@withContext null
        val picture = StillImages.load(workspace.sourceFile(source), Masks.EDIT_SIDE)
        val saved = (clip?.maskFile ?: layer?.maskFile)?.let { runCatching { Masks.load(workspace.maskFile(it)) }.getOrNull() }
        picture to (saved?.takeIf { it.width == picture.width && it.height == picture.height }
            ?: Mask(picture.width, picture.height, ByteArray(picture.width * picture.height) { -1 }))
    }

    /** Finds the subject of a picture. Throws an exception with a readable message if there is none. */
    suspend fun findSubject(picture: Bitmap): Mask = withContext(Dispatchers.Default) {
        BackgroundRemover(context).use { it.mask(picture, Masks.EDIT_SIDE) }
    }

    fun saveMask(id: String, mask: Mask?) = viewModelScope.launch {
        // A new file each time, so undoing can go back to the previous mask.
        val name = mask?.let { "${newId()}.bsf" }
        if (name != null) withContext(Dispatchers.IO) { Masks.save(mask, workspace.maskFile(name).also { it.parentFile?.mkdirs() }) }
        edit { p ->
            p.copy(
                clips = p.clips.map { if (it.id == id) it.copy(maskFile = name) else it },
                layers = p.layers.map { if (it.id == id && it is ImageLayer) it.copy(maskFile = name) else it },
            )
        }
    }

    /** Removes the background of every frame of a video or animation. */
    fun removeBackground(clip: VisualClip, source: MediaSource) = work("Quitando el fondo") {
        val name = "${newId()}.bsf"
        withContext(mediaThread) {
            val store = FrameStore.open(workspace.framesFile(source, clip)) ?: error("El video no está preparado")
            store.use { frames ->
                BackgroundRemover(context).use { remover ->
                    val (width, height) = Masks.sizeFor(frames.width, frames.height, FRAME_MASK_SIDE)
                    FrameStore.Writer(workspace.maskFile(name).also { it.parentFile?.mkdirs() }, width, height).use { writer ->
                        // The preview's frame rate is enough: consecutive frames are almost equal.
                        val gap = 1_000_000L / max(15, project?.fps ?: 15) * 9 / 10
                        var last = Long.MIN_VALUE / 2
                        for (index in 0 until frames.count) {
                            val time = frames.timesUs[index]
                            if (time - last < gap || Timeline.isCut(clip.cuts, time)) continue
                            ensureActive()
                            last = time
                            val picture = frames.bitmap(index) ?: continue
                            writer.addMask(time, remover.frameMask(picture, FRAME_MASK_SIDE).alpha)
                            busy = Busy("Quitando el fondo", (index + 1f) / frames.count) { workJob?.cancel() }
                        }
                        writer.finish(frames.endUs)
                    }
                }
            }
        }
        updateClip(clip.id) { it.copy(frameMasksFile = name) }
        withContext(renderThread) { assets.refresh() }
        requestFrame()
    }

    // ---- Frames ----------------------------------------------------------------------------------------------------

    fun setCuts(clipId: String, cuts: List<TimeRange>) = updateClip(clipId) { it.copy(cuts = cuts) }

    fun setCrop(id: String, crop: CropSpec) = edit { p ->
        p.copy(
            clips = p.clips.map { if (it.id == id) it.copy(crop = crop) else it },
            layers = p.layers.map { if (it.id == id && it is ImageLayer) it.copy(crop = crop) else it },
        )
    }

    // ---- Recording -------------------------------------------------------------------------------------------------

    var recordingSince by mutableStateOf<Long?>(null)
        private set
    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null

    fun startRecording() {
        pause()
        val file = File(context.cacheDir, "recording-${newId()}.m4a")
        val new = if (android.os.Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            new.setAudioSource(MediaRecorder.AudioSource.MIC)
            new.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            new.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            new.setAudioSamplingRate(Pcm.SAMPLE_RATE)
            new.setAudioEncodingBitRate(160_000)
            new.setMaxDuration((StickerProject.MAX_DURATION_US / 1000).toInt())
            new.setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) stopRecording(keep = true) }
            new.setOutputFile(file)
            new.prepare()
            new.start()
            recorder = new
            recordingFile = file
            recordingSince = SystemClock.elapsedRealtime()
        } catch (e: Exception) {
            new.release()
            file.delete()
            messages.tryEmit("No se pudo usar el micrófono. Comprueba que otra app no lo esté usando.")
        }
    }

    /** Current microphone level, from 0 to 1. */
    fun recordingLevel(): Float = runCatching { (recorder?.maxAmplitude ?: 0) / 32767f }.getOrDefault(0f)

    fun stopRecording(keep: Boolean) {
        val current = recorder ?: return
        val file = recordingFile
        val valid = runCatching { current.stop() }.isSuccess
        current.release()
        recorder = null
        recordingSince = null
        if (!keep || !valid || file == null) {
            file?.delete()
            if (keep) messages.tryEmit("La grabación fue demasiado corta")
            return
        }
        panel = null
        val at = if (playheadUs < totalUs - 50_000) playheadUs else 0
        work("Guardando la grabación") {
            val source = graph.projects.addSource(id, "Grabación", "m4a") { file.copyTo(it, overwrite = true) }
            file.delete()
            val clip = graph.factory.sound(source, AudioOrigin.RECORDED, at)
            val p = project ?: return@work
            commit(p.copy(sources = p.sources + source, audio = p.audio + clip))
            selectedId = clip.id
            prepare()
        }
    }

    // ---- Saving ----------------------------------------------------------------------------------------------------

    private fun snapshot(): StickerProject? = project?.let { it.copy(editor = it.editor.copy(playheadUs = playheadUs, selectedId = selectedId)) }

    private fun saveSoon() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(600)
            snapshot()?.let { write(it) }
        }
    }

    private suspend fun write(state: StickerProject) {
        graph.projects.save(state)
        written = state
    }

    /** Saves at once, with an updated cover. Called when leaving the editor or the app. */
    fun saveNow(then: () -> Unit = {}) {
        saveJob?.cancel()
        val state = snapshot() ?: return then()
        viewModelScope.launch {
            runCatching { write(state) }
            cover(state)
            then()
        }
    }

    private suspend fun cover(state: StickerProject) {
        val picture = withContext(renderThread) {
            val scale = 256f / max(state.canvas.width, state.canvas.height)
            Bitmap.createBitmap((state.canvas.width * scale).roundToInt(), (state.canvas.height * scale).roundToInt(), Bitmap.Config.ARGB_8888)
                .also { runCatching { ProjectRenderer(assets).render(state, 0, it) } }
        }
        runCatching { graph.projects.saveThumbnail(id, picture) }
    }

    /** The export screen may have changed the project meanwhile. */
    fun returned() {
        val current = project ?: return
        viewModelScope.launch {
            val saved = runCatching { graph.projects.load(id) }.getOrNull() ?: return@launch
            project = current.copy(export = saved.export, fps = saved.fps, stickerId = saved.stickerId, name = saved.name)
        }
    }

    /** Leaves the editor. A project without any content is not worth keeping. */
    fun leave(then: () -> Unit) {
        pause()
        val p = project
        if (p != null && p.clips.isEmpty() && p.layers.isEmpty() && p.audio.isEmpty()) {
            saveJob?.cancel()
            project = null
            graph.scope.launch { graph.projects.delete(id) }
            then()
        } else {
            saveNow(then)
        }
    }

    override fun onCleared() {
        player.stop()
        runCatching { recorder?.release() }
        recordingFile?.delete()
        saveJob?.cancel()
        // Without pending edits nothing is written: the export screen may have saved a newer state.
        val state = snapshot().takeIf { it != written }
        if (state != null) graph.scope.launch { runCatching { graph.projects.save(state) } }
        renderThread.executor.execute { assets.close() }
        renderThread.close()
        mediaThread.close()
    }

    companion object {
        const val PEAKS_PER_SECOND = 50
        const val MIN_SOUND_US = 50_000L
        private const val FULL_SIDE = 640
        private const val MIN_SIDE = 256
        private const val HISTORY = 80
        private const val FRAME_MASK_SIDE = 480
        private const val THUMBNAIL_STEP_US = 200_000L
        private val SHARED_PANELS = setOf(EditorPanel.OUTLINE, EditorPanel.CANVAS, EditorPanel.ANIMATION)
    }
}
