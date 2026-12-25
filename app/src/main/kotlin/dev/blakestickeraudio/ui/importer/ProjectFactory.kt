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
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.LocalDateTime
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

    /**  pack where the sticker will be saved, if it was started from one: it also takes its name */
    suspend fun create(mode: ProjectMode, picks: List<Picked>, pack: Pack? = null, onProgress: (Float) -> Unit = {}): Added {
        val empty = projects.create(mode, pack?.name ?: AutomaticName.at(LocalDateTime.now())).copy(packId = pack?.id)
        try {
            val added = add(empty, picks, asLayer = false, onProgress)
            if (picks.isNotEmpty() && added.failures.size == picks.size) throw IllegalArgumentException(added.failures.first())
            projects.save(added.project)
            return added
        } catch (e: Throwable) {
            projects.delete(empty.id)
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
                    project = project.copy(clips = project.clips + clip)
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

        /** Part of a video or sound chosen at first: the longest that WhatsApp admits in a sticker. */
        private const val FIRST_PART_US = WhatsAppRules.MAX_ANIMATION_MS * 1000L
    }
}
