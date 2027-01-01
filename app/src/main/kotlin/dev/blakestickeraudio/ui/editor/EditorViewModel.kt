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
import dev.blakestickeraudio.data.ProjectRepository
import dev.blakestickeraudio.data.newId
import dev.blakestickeraudio.media.BackgroundRemover
import dev.blakestickeraudio.media.Cutout
import dev.blakestickeraudio.media.FrameMasker
import dev.blakestickeraudio.media.FrameStore
import dev.blakestickeraudio.media.Mask
import dev.blakestickeraudio.media.Masks
import dev.blakestickeraudio.media.NoSubjectException
import dev.blakestickeraudio.media.PcmPlayer
import dev.blakestickeraudio.media.ProjectAssets
import dev.blakestickeraudio.media.ProjectRenderer
import dev.blakestickeraudio.media.SourceThumbnails
import dev.blakestickeraudio.media.StillImages
import dev.blakestickeraudio.model.AudioClip
import dev.blakestickeraudio.model.AudioOrigin
import dev.blakestickeraudio.model.CropSpec
import dev.blakestickeraudio.model.CutoutOptions
import dev.blakestickeraudio.model.EditorState
import dev.blakestickeraudio.model.FadeSpec
import dev.blakestickeraudio.model.FrameGrid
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
import dev.blakestickeraudio.model.clipOf
import dev.blakestickeraudio.model.endingAt
import dev.blakestickeraudio.model.lacksMasks
import dev.blakestickeraudio.model.startingAt
import dev.blakestickeraudio.model.withOutline
import dev.blakestickeraudio.model.withId
import dev.blakestickeraudio.model.withSoundsFollowing
import dev.blakestickeraudio.model.withTransform
import dev.blakestickeraudio.ui.Sharing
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
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What is selected in the editor. */
sealed interface Selection {
    data class Clip(val clip: VisualClip, val source: MediaSource) : Selection
    data class Element(val layer: Layer) : Selection
    data class Sound(val clip: AudioClip, val source: MediaSource) : Selection
}

enum class EditorPanel { STYLE, SHAPES, DRAW, OUTLINE, CANVAS, ANIMATION, POSITION, SPEED, VOLUME, COLOR, FADE, MOTION, DURATION, RECORD }

/** Editors that take the whole screen. */
sealed interface FullEditor {
    data class Crop(val id: String) : FullEditor
    data class Background(val id: String) : FullEditor
    data class Frames(val clipId: String) : FullEditor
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

    /** It was just started, and the user has not said whether to keep it. */
    var undecided by mutableStateOf(false)
        private set
    private var discarded = false
    var panel by mutableStateOf<EditorPanel?>(null)
    var fullEditor by mutableStateOf<FullEditor?>(null)

    /** Hides the text being typed in the panel or similar temporary changes from the canvas selection. */
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** Sound level of each source, 50 values per second. */
    val peaks = mutableStateMapOf<String, FloatArray>()
    private val thumbnails = mutableStateMapOf<String, ImageBitmap>()
    private val requestedThumbnails = HashSet<String>()

    /** Raised when new media is ready, so thumbnails that could not be read yet are tried again. */
    var prepared by mutableIntStateOf(0)
        private set

    val workspace = graph.projects.workspace(id)
    private val renderThread = Executors.newSingleThreadExecutor { Thread(it, "preview-render") }.asCoroutineDispatcher()
    private val mediaThread = Executors.newSingleThreadExecutor { Thread(it, "preview-media") }.asCoroutineDispatcher()
    private val assets = ProjectAssets(context, workspace, exporting = false)
    private val renderer = ProjectRenderer(assets)

    /** Reads the original videos: slower, but any instant of them, also outside the prepared part. */
    private val originals = ProjectAssets(context, workspace, exporting = true)
    private val originalsRenderer = ProjectRenderer(originals)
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
            undecided = loaded.stickerId == null && graph.projects.isUndecided(id)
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
        refreshAssets()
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

    fun add(picks: List<Picked>, purpose: ImportPurpose) = work("Copiando y comprobando") {
        val before = project ?: return@work
        val replacing = (selection as? Selection.Sound)?.clip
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
                var clip = graph.factory.sound(source, origin)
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
            val added = graph.factory.add(before, picks, asLayer = purpose == ImportPurpose.LAYER && before.clips.isNotEmpty())
            commit(added.project)
            added.selectedId?.let { selectedId = it }
            added.failures.firstOrNull()?.let { messages.tryEmit(it) }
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
        val after = change(before).withSoundsFollowing(before)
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
        apply(current, target.copy(export = current.export, editor = current.editor, stickerId = current.stickerId, packId = current.packId, name = current.name, sources = (current.sources + target.sources).distinctBy { it.id }))
        if (selection == null) selectedId = null
        viewModelScope.launch { prepare() }
    }

    // How the project is being looked at: saved with it, but there is nothing to undo.

    fun setPreviewBackground(value: PreviewBackground) = look { it.copy(previewBackground = value) }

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

    fun fade(id: String, key: Any? = null, change: (FadeSpec) -> FadeSpec) = edit(key) { p ->
        p.copy(
            clips = p.clips.map { if (it.id == id) it.copy(fade = change(it.fade)) else it },
            layers = p.layers.map { if (it.id == id && it is ImageLayer) it.copy(fade = change(it.fade)) else it },
        )
    }

    /** Opens the settings of the border, with the classic white one already on. */
    fun openOutline() {
        if (project?.outline?.enabled == false) edit { it.withOutline(it.outline.copy(enabled = true)) }
        panel = EditorPanel.OUTLINE
    }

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
                val next = p.copy(clips = p.clips.toMutableList().apply { add(at + 1, chosen.clip.copy(id = id)) })
                val sound = p.audio.firstOrNull { p.clipOf(it)?.id == chosen.clip.id } ?: return@edit next
                next.copy(audio = next.audio + sound.copy(id = newId(), startUs = Timeline.clipStartUs(next, id)))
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

    /** Brings back the sound of a video, for example after deleting it. */
    fun addSoundOf(clip: VisualClip, source: MediaSource) = work("Añadiendo el sonido") {
        val p = project ?: return@work
        val sound = graph.factory.extracted(source, clip, Timeline.clipStartUs(p, clip.id))
        commit(p.copy(audio = p.audio + sound))
        selectedId = sound.id
        prepare()
    }

    // ---- Choosing the part of a video or sound ---------------------------------------------------------------------

    /** The clip that the tools are for: the selected one or, if there is none, the one on screen. */
    val shownClip: Selection.Clip?
        get() {
            (selection as? Selection.Clip)?.let { return it }
            val p = project ?: return null
            val clip = Timeline.locate(p, if (isAnimated) playheadUs else 0)?.clip ?: return null
            return p.source(clip.sourceId)?.let { Selection.Clip(clip, it) }
        }

    /** While an end is dragged, the exact frame at that end is shown, not the one that the frame rate would choose. */
    @Volatile private var choosing = false

    /** Moves one end of the part of a video that is used, showing the frame that stays at that end. */
    fun chooseRange(id: String, start: Boolean, timeUs: Long) {
        if (playing) pause()
        choosing = true
        updateClip(id, "range-$id") { clip ->
            val source = project?.source(clip.sourceId) ?: return@updateClip clip
            if (start) clip.startingAt(timeUs, source) else clip.endingAt(timeUs, source)
        }
        val p = project ?: return
        val clip = p.clips.firstOrNull { it.id == id } ?: return
        playheadUs = Timeline.clipStartUs(p, id) + Timeline.localTimeAt(clip, if (start) clip.inUs else clip.outUs - 1)
        requestFrame()
    }

    /** The finger was lifted: gets ready what the new part needs, if it was not. */
    fun rangeChosen() {
        endGesture()
        choosing = false
        requestFrame()
        val p = project ?: return
        val ready = p.clips.all { clip -> p.source(clip.sourceId)?.let { it.kind == SourceKind.IMAGE || isPrepared(it, clip) } ?: true }
        if (ready && p.clips.none { it.lacksMasks }) {
            viewModelScope.launch(renderThread) { originals.close() }
            return
        }
        work("Preparando esa parte") {
            if (!ready) prepare()
            withContext(renderThread) { originals.close() }
            for (id in project?.clips.orEmpty().filter { it.lacksMasks }.map { it.id }) completeMasks(id)
        }
    }

    private fun isPrepared(source: MediaSource, clip: VisualClip) = workspace.framesFile(source, clip).exists()

    fun chooseSoundRange(id: String, start: Boolean, timeUs: Long) {
        if (playing) pause()
        updateAudio(id, "range-$id") { clip -> if (start) clip.startingAt(timeUs) else project?.source(clip.sourceId)?.let { clip.endingAt(timeUs, it) } ?: clip }
        project?.audio?.firstOrNull { it.id == id }?.let { seek(it.startUs) }
    }

    fun seekInClip(id: String, timeUs: Long) {
        val p = project ?: return
        val clip = p.clips.firstOrNull { it.id == id } ?: return
        seek(Timeline.clipStartUs(p, id) + Timeline.localTimeAt(clip, timeUs))
    }

    fun seekInSound(id: String, timeUs: Long) {
        val clip = project?.audio?.firstOrNull { it.id == id } ?: return
        seek(clip.startUs + ((timeUs - clip.inUs) / clip.speed).toLong())
    }

    /** Instant of its source that a clip or sound is showing or playing now, or null if it is not its turn. */
    fun sourceTimeOf(id: String): Long? {
        val p = project ?: return null
        p.audio.firstOrNull { it.id == id }?.let { sound ->
            return if (playheadUs in sound.startUs..sound.endUs) sound.inUs + ((playheadUs - sound.startUs) * sound.speed).toLong() else null
        }
        return Timeline.locate(p, playheadUs.coerceAtMost((totalUs - 1).coerceAtLeast(0)))?.takeIf { it.clip.id == id }?.sourceUs
    }

    /** Selects a part and goes to it. */
    fun showClip(id: String) {
        val p = project ?: return
        select(id)
        seek(Timeline.clipStartUs(p, id))
    }

    /** Reader of small pictures of a whole video or animation. Whoever asks for it closes it. */
    fun thumbnailsOf(clip: VisualClip, source: MediaSource) = SourceThumbnails(workspace.sourceFile(source), source, openFrames(clip, source))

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
                    val index = grid?.positionAt(now) ?: (now / 66_000)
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

    /** When the sticker will draw each frame: the preview shows the same ones. */
    @Volatile private var grid: FrameGrid? = null
    private var gridProject: StickerProject? = null

    private fun gridOf(p: StickerProject): FrameGrid =
        grid?.takeIf { gridProject === p } ?: assets.frameGrid(p).also {
            grid = it
            gridProject = p
        }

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
            val at = if (choosing) time else gridOf(p).at(time)
            val shown = if (choosing) Timeline.locate(p, at)?.clip else null
            runCatching {
                if (shown != null && p.source(shown.sourceId)?.let { it.kind == SourceKind.VIDEO && !isPrepared(it, shown) } == true) {
                    // Its background can only be removed once it is prepared.
                    originalsRenderer.render(p.copy(clips = p.clips.map { it.copy(frameMasksFile = null) }), at, picture)
                } else {
                    renderer.render(p, at, picture)
                }
            }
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

    /** Original picture and current mask of a still image, to edit them. Of a video, the frame on screen. */
    suspend fun openMask(id: String): Pair<Bitmap, Mask>? = withContext(Dispatchers.IO) {
        val p = project ?: return@withContext null
        val clip = p.clips.firstOrNull { it.id == id }
        val layer = p.layers.firstOrNull { it.id == id } as? ImageLayer
        val source = p.source(clip?.sourceId ?: layer?.sourceId ?: return@withContext null) ?: return@withContext null
        if (source.kind != SourceKind.IMAGE) {
            return@withContext sourcePicture(id)?.let { it to Mask(it.width, it.height, ByteArray(it.width * it.height) { -1 }) }
        }
        val picture = StillImages.load(workspace.sourceFile(source), Masks.EDIT_SIDE)
        val saved = (clip?.maskFile ?: layer?.maskFile)?.let { runCatching { Masks.load(workspace.maskFile(it)) }.getOrNull() }
        picture to (saved?.takeIf { it.width == picture.width && it.height == picture.height }
            ?: Mask(picture.width, picture.height, ByteArray(picture.width * picture.height) { -1 }))
    }

    /** Finds the subject of a picture. Throws an exception with a readable message if there is none. */
    suspend fun findSubject(picture: Bitmap): Cutout = withContext(Dispatchers.Default) {
        BackgroundRemover(context).use { it.cutout(picture, Masks.EDIT_SIDE) }
    }

    /** Transparent PNG of a still image with its background removed, ready to be saved, or null if it failed. */
    suspend fun cutoutPng(id: String, mask: Mask): File? = withContext(Dispatchers.IO) {
        try {
            val p = project ?: return@withContext null
            val source = p.source((p.clips.firstOrNull { it.id == id }?.sourceId ?: (p.layers.firstOrNull { it.id == id } as? ImageLayer)?.sourceId).orEmpty())
                ?: return@withContext null
            // Larger than the mask on purpose: the picture keeps its detail and only the outline is enlarged.
            val result = Masks.apply(StillImages.load(workspace.sourceFile(source), 2 * Masks.EDIT_SIDE), mask)
            Sharing.prepare(context, "${source.displayName.substringBeforeLast('.').ifBlank { "Imagen" }} sin fondo.png").also { file ->
                file.outputStream().use { result.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        } catch (e: IOException) {
            messages.tryEmit(e.readable("No se pudo crear el PNG"))
            null
        }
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

    /** Frame on screen of a video or animation, and what stands out in it. */
    suspend fun frameSubject(picture: Bitmap): Cutout = withContext(Dispatchers.Default) {
        BackgroundRemover(context).use { it.frameCutout(picture, max(picture.width, picture.height)) } ?: throw NoSubjectException()
    }

    /** Removes the background of the frames of a video or animation that are used, as [options] say. */
    fun removeBackground(id: String, options: CutoutOptions) = work("Quitando el fondo") {
        val masked = withMasks(id, options, complete = false) ?: return@work
        updateClip(id) { masked(it) }
        showMasks()
    }

    fun restoreBackground(id: String) = updateClip(id) { it.copy(frameMasksFile = null, masksInUs = null, masksOutUs = null) }

    /** After choosing a longer part, removes the background also from what was added. It is one step with that change. */
    private suspend fun completeMasks(id: String) {
        busy = Busy("Quitando el fondo", -1f) { workJob?.cancel() }
        try {
            val clip = project?.clips?.firstOrNull { it.id == id } ?: return
            val masked = withMasks(id, clip.cutout, complete = true) ?: return
            amend(id, masked)
            showMasks()
        } catch (e: CancellationException) {
            amend(id) { it.copy(frameMasksFile = null, masksInUs = null, masksOutUs = null) }
            messages.tryEmit("Se detuvo y se devolvió el fondo")
            throw e
        }
    }

    /** Changes a clip without adding a step to undo. */
    private fun amend(id: String, change: (VisualClip) -> VisualClip) {
        val before = project ?: return
        apply(before, before.copy(clips = before.clips.map { if (it.id == id) change(it) else it }))
    }

    private suspend fun showMasks() {
        refreshAssets()
        requestFrame()
    }

    private suspend fun refreshAssets() = withContext(renderThread) {
        assets.refresh()
        // It depends on the frames of the animations, which may have just been prepared.
        gridProject = null
    }

    /** Analyzes the frames of the part in use, or only what is missing to [complete] the masks that it already has. */
    private suspend fun withMasks(id: String, options: CutoutOptions, complete: Boolean): ((VisualClip) -> VisualClip)? {
        val p = project ?: return null
        val clip = p.clips.firstOrNull { it.id == id } ?: return null
        val source = p.source(clip.sourceId) ?: return null
        val name = "${newId()}.bsf"
        // A little more on each side, so that adjusting an end slightly needs nothing else.
        val from = max(clip.windowInUs, clip.inUs - MASK_MARGIN_US)
        val to = min(clip.windowOutUs, clip.outUs + MASK_MARGIN_US)
        withContext(mediaThread) {
            val frames = openFrames(clip, source) ?: error("El video no está preparado")
            val known = clip.frameMasksFile?.takeIf { complete }?.let { FrameStore.open(workspace.maskFile(it)) }
            frames.use {
                known.use {
                    BackgroundRemover(context).use { remover ->
                        val step = (1_000_000 / max(15, p.fps) * min(1f, clip.speed)).toLong()
                        val chosen = FrameMasker.framesToMask(frames, source.kind == SourceKind.ANIMATION, from until to, clip.inUs, step)
                        FrameMasker(remover, FRAME_MASK_SIDE).write(frames, chosen, options, known, workspace.maskFile(name), to) { progress ->
                            busy = Busy("Quitando el fondo", progress) { workJob?.cancel() }
                        }
                    }
                }
            }
        }
        return { it.copy(frameMasksFile = name, masksInUs = from, masksOutUs = to, cutout = options) }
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
        val file = File(context.cacheDir, "${ProjectRepository.RECORDING}${newId()}.m4a")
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
        work("Guardando la grabación") {
            val source = graph.projects.addSource(id, "Grabación", "m4a") { file.copyTo(it, overwrite = true) }
            file.delete()
            val clip = graph.factory.sound(source, AudioOrigin.RECORDED)
            val p = project ?: return@work
            commit(p.copy(sources = p.sources + source, audio = p.audio + clip))
            selectedId = clip.id
            prepare()
        }
    }

    // ---- Saving ----------------------------------------------------------------------------------------------------

    private fun snapshot(): StickerProject? = project?.takeIf { !discarded }?.let { it.copy(editor = it.editor.copy(playheadUs = playheadUs, selectedId = selectedId)) }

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
            undecided = undecided && saved.stickerId == null
            project = current.copy(export = saved.export, fps = saved.fps, stickerId = saved.stickerId, packId = saved.packId, name = saved.name)
        }
    }

    /** A project without any content is not worth keeping, nor asking about. */
    private val isEmpty: Boolean get() = project?.let { it.clips.isEmpty() && it.layers.isEmpty() && it.audio.isEmpty() } == true

    /** Leaving now would leave behind something the user may not want. */
    val mustAsk: Boolean get() = undecided && !isEmpty

    /** Leaves the editor, keeping the project. */
    fun leave(then: () -> Unit) {
        if (isEmpty) return discard(then)
        pause()
        graph.scope.launch { graph.projects.decided(id) }
        saveNow(then)
    }

    /** Leaves the editor without a trace of the project. */
    fun discard(then: () -> Unit) {
        pause()
        saveJob?.cancel()
        workJob?.cancel()
        discarded = true
        graph.scope.launch { graph.projects.delete(id) }
        then()
    }

    override fun onCleared() {
        player.stop()
        runCatching { recorder?.release() }
        recordingFile?.delete()
        saveJob?.cancel()
        // Without pending edits nothing is written: the export screen may have saved a newer state.
        val state = snapshot().takeIf { it != written }
        if (state != null) graph.scope.launch { runCatching { graph.projects.save(state) } }
        renderThread.executor.execute {
            assets.close()
            originals.close()
        }
        // What was being prepared may have been written after the project was deleted.
        if (discarded) mediaThread.executor.execute { workspace.workDir.deleteRecursively() }
        renderThread.close()
        mediaThread.close()
    }

    companion object {
        const val PEAKS_PER_SECOND = 50
        private const val FULL_SIDE = 640
        private const val MIN_SIDE = 256
        private const val HISTORY = 80
        private const val FRAME_MASK_SIDE = 480
        private const val MASK_MARGIN_US = 300_000L
        private const val THUMBNAIL_STEP_US = 200_000L
        private val SHARED_PANELS = setOf(EditorPanel.OUTLINE, EditorPanel.CANVAS, EditorPanel.ANIMATION)
    }
}
