package dev.blakestickeraudio.ui.importer

import android.net.Uri
import dev.blakestickeraudio.data.Pack
import dev.blakestickeraudio.data.ProjectRepository
import dev.blakestickeraudio.data.SettingsRepository
import dev.blakestickeraudio.data.newId
import dev.blakestickeraudio.model.AudioClip
import dev.blakestickeraudio.model.AutomaticName
import dev.blakestickeraudio.model.AudioOrigin
import dev.blakestickeraudio.model.ImageLayer
import dev.blakestickeraudio.model.MediaSource
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.model.SourceKind
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.TimeRange
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.Transform
import dev.blakestickeraudio.model.VisualClip
import dev.blakestickeraudio.model.WhatsAppRules
import dev.blakestickeraudio.model.partToPrepare
import dev.blakestickeraudio.ui.readable
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.LocalDateTime
import kotlin.math.max
import kotlin.math.min

/** A file chosen by the user. */
@Serializable
data class Picked(val uri: String) {
    constructor(uri: Uri) : this(uri.toString())

    companion object {
        fun encode(items: List<Picked>): String = Json.encodeToString(ListSerializer(serializer()), items)
        fun decode(text: String): List<Picked> = Json.decodeFromString(ListSerializer(serializer()), text)
    }
}

/** What happened when adding files to a project. */
class Added(val project: StickerProject, val selectedId: String?, val failures: List<String>)

/** Turns chosen files into clips, layers and sounds. */
class ProjectFactory(private val projects: ProjectRepository, private val settings: SettingsRepository) {

    /**
     * @param mode null to decide it from the only file there is: still if it is a picture, and animated if it is a GIF
     * @param pack where the sticker will be saved, if it was started from one: it also takes its name
     * @param finished it already was a sticker: nothing of what the user has set for the new ones is added to it
     * @param smooth to fit in WhatsApp, give up sharpness rather than frames. Null for what the settings say
     */
    suspend fun create(
        mode: ProjectMode?, picks: List<Picked>, pack: Pack? = null, finished: Boolean = false, smooth: Boolean? = null, onProgress: (Float) -> Unit = {},
    ): Added {
        val new = projects.create(mode ?: ProjectMode.ANIMATED, pack?.name ?: AutomaticName.at(LocalDateTime.now())).copy(packId = pack?.id)
        // What becomes a sticker by itself does not go through the editor, where it could be left halfway.
        if (mode != null) projects.started(new.id)
        val empty = if (finished) new.copy(outline = new.outline.copy(enabled = false), export = new.export.copy(quality = FINISHED_QUALITY, smooth = true)) else new.copy(export = new.export.copy(smooth = smooth ?: new.export.smooth))
        try {
            var added = add(empty, picks, asLayer = false, onProgress)
            if (picks.isNotEmpty() && added.failures.size == picks.size) throw IllegalArgumentException(added.failures.first())
            if (mode == null) when (added.project.sources.single().kind) {
                SourceKind.IMAGE -> added = Added(added.project.copy(mode = ProjectMode.STATIC), added.selectedId, added.failures)
                SourceKind.ANIMATION -> Unit
                else -> throw IllegalArgumentException("Un video o un sonido necesita pasar por el estudio")
            }
            projects.save(added.project)
            return added
        } catch (e: Throwable) {
            // Also when it was cancelled, and then nothing that can wait would run.
            withContext(NonCancellable) { projects.delete(empty.id) }
            throw e
        }
    }

    suspend fun add(
        base: StickerProject, picks: List<Picked>, asLayer: Boolean, onProgress: (Float) -> Unit = {},
    ): Added {
        var project = base
        var selected: String? = null
        val failures = ArrayList<String>()
        val separate = settings.current().separateAudio
        // Several images at once are the frames of an animation; a single one is a scene.
        val stillUs = if (picks.size > 1) SLIDE_US else StickerProject.DEFAULT_STILL_US
        picks.forEachIndexed { index, pick ->
            // How long a single file takes cannot be known.
            if (picks.size > 1) onProgress(index / picks.size.toFloat())
            val source = try {
                projects.addSource(project.id, Uri.parse(pick.uri))
            } catch (e: Exception) {
                failures += e.readable("No se pudo abrir un archivo")
                return@forEachIndexed
            }
            project = project.copy(sources = project.sources + source)
            when {
                source.kind == SourceKind.AUDIO -> {
                    if (project.mode == ProjectMode.STATIC) {
                        failures += "Un sticker estático no lleva sonido"
                    } else {
                        val clip = sound(source, AudioOrigin.IMPORTED)
                        project = project.copy(audio = project.audio + clip)
                        selected = clip.id
                    }
                }

                project.mode == ProjectMode.STATIC && source.kind != SourceKind.IMAGE -> failures += "Para videos y GIF crea un sticker animado"

                asLayer || project.mode == ProjectMode.STATIC && project.clips.isNotEmpty() -> {
                    if (source.kind != SourceKind.IMAGE) {
                        failures += "Solo se pueden superponer imágenes"
                    } else {
                        val layer = ImageLayer(newId(), source.id, Transform(scale = 0.45f))
                        project = project.copy(layers = project.layers + layer)
                        selected = layer.id
                    }
                }

                else -> {
                    val start = Timeline.passUs(project)
                    val clip = visual(source, stillUs).copy(transform = Transform(scale = project.outline.roomIn(project.canvas)))
                    // A GIF keeps its rhythm, even if it is quicker than what the settings say.
                    project = project.copy(clips = project.clips + clip, fps = max(project.fps, min(source.framesPerSecond, MAX_FPS)))
                    selected = clip.id
                    if (source.kind == SourceKind.VIDEO && source.hasAudio && separate) {
                        project = project.copy(audio = project.audio + extracted(source, clip, start))
                    }
                }
            }
        }
        return Added(project.copy(updatedAt = System.currentTimeMillis()), selected, failures)
    }

    fun visual(source: MediaSource, stillUs: Long): VisualClip {
        val end = if (source.kind == SourceKind.IMAGE) stillUs else min(source.durationUs, FIRST_PART_US)
        val ready = if (source.kind == SourceKind.IMAGE) TimeRange(0, end) else source.partToPrepare(0, end)
        return VisualClip(id = newId(), sourceId = source.id, windowInUs = ready.startUs, windowOutUs = ready.endUs, outUs = end)
    }

    /** The sound of a video clip as an independent element, in sync with it. */
    fun extracted(source: MediaSource, clip: VisualClip, startUs: Long) = AudioClip(
        id = newId(), sourceId = source.id, origin = AudioOrigin.EXTRACTED, inUs = clip.inUs, outUs = clip.outUs, startUs = startUs, speed = clip.speed,
    )

    /** A recording was made for the sticker and is used whole; of a song, what a sticker admits. */
    fun sound(source: MediaSource, origin: AudioOrigin) = AudioClip(
        id = newId(), sourceId = source.id, origin = origin,
        outUs = min(source.durationUs, if (origin == AudioOrigin.RECORDED) StickerProject.MAX_DURATION_US else FIRST_PART_US),
    )

    companion object {
        const val SLIDE_US = 500_000L
        private const val MAX_FPS = 30

        /** It has already lost quality once. */
        private const val FINISHED_QUALITY = 95

        /** Part of a video or sound chosen at first: the longest that WhatsApp admits in a sticker. */
        private const val FIRST_PART_US = WhatsAppRules.MAX_ANIMATION_MS * 1000L
    }
}
