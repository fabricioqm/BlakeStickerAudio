package dev.blakestickeraudio.ui.importer

import android.net.Uri
import dev.blakestickeraudio.data.ProjectRepository
import dev.blakestickeraudio.data.SettingsRepository
import dev.blakestickeraudio.data.newId
import dev.blakestickeraudio.model.AudioClip
import dev.blakestickeraudio.model.AudioOrigin
import dev.blakestickeraudio.model.ImageLayer
import dev.blakestickeraudio.model.MediaSource
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.model.SourceKind
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.Transform
import dev.blakestickeraudio.model.VisualClip
import dev.blakestickeraudio.ui.readable
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.math.min

/** A file chosen by the user and, for long videos, the part of it to edit. */
@Serializable
data class Picked(val uri: String, val fromUs: Long = 0, val toUs: Long = 0) {
    companion object {
        fun encode(items: List<Picked>): String = Json.encodeToString(ListSerializer(serializer()), items)
        fun decode(text: String): List<Picked> = Json.decodeFromString(ListSerializer(serializer()), text)
    }
}

/** What happened when adding files to a project. */
class Added(val project: StickerProject, val selectedId: String?, val separatedAudio: Boolean, val failures: List<String>)

/** Turns chosen files into clips, layers and sounds. */
class ProjectFactory(private val projects: ProjectRepository, private val settings: SettingsRepository) {

    suspend fun create(mode: ProjectMode, picks: List<Picked>, onProgress: (Float) -> Unit = {}): Added {
        val empty = projects.create(mode, defaultName())
        try {
            val added = add(empty, picks, asLayer = false, atUs = 0, onProgress)
            if (picks.isNotEmpty() && added.failures.size == picks.size) throw IllegalArgumentException(added.failures.first())
            projects.save(added.project)
            return added
        } catch (e: Throwable) {
            projects.delete(empty.id)
            throw e
        }
    }

    private fun defaultName(): String {
        val now = java.time.LocalDateTime.now()
        return "Sticker " + now.format(java.time.format.DateTimeFormatter.ofPattern("d MMM, HH:mm", java.util.Locale.forLanguageTag("es")))
    }

    suspend fun add(
        base: StickerProject, picks: List<Picked>, asLayer: Boolean, atUs: Long, onProgress: (Float) -> Unit = {},
    ): Added {
        var project = base
        var selected: String? = null
        var separated = false
        val failures = ArrayList<String>()
        val separate = settings.current().separateAudio
        // Several images at once are the frames of an animation; a single one is a scene.
        val stillUs = if (picks.size > 1) SLIDE_US else StickerProject.DEFAULT_STILL_US
        picks.forEachIndexed { index, pick ->
            val source = try {
                projects.addSource(project.id, Uri.parse(pick.uri))
            } catch (e: Exception) {
                failures += e.readable("No se pudo abrir un archivo")
                return@forEachIndexed
            }
            onProgress((index + 1f) / picks.size)
            project = project.copy(sources = project.sources + source)
            when {
                source.kind == SourceKind.AUDIO -> {
                    if (project.mode == ProjectMode.STATIC) {
                        failures += "Un sticker estático no lleva sonido"
                    } else {
                        val clip = sound(source, AudioOrigin.IMPORTED, atUs)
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
                    val clip = visual(source, pick, stillUs)
                    project = project.copy(clips = project.clips + clip)
                    selected = clip.id
                    if (source.kind == SourceKind.VIDEO && source.hasAudio && separate) {
                        project = project.copy(audio = project.audio + extracted(source, clip, start))
                        separated = true
                    }
                }
            }
        }
        return Added(project.copy(updatedAt = System.currentTimeMillis()), selected, separated, failures)
    }

    fun visual(source: MediaSource, pick: Picked, stillUs: Long): VisualClip {
        val end = when (source.kind) {
            SourceKind.IMAGE -> stillUs
            SourceKind.VIDEO -> if (pick.toUs > 0) min(pick.toUs, source.durationUs) else min(source.durationUs, pick.fromUs + StickerProject.MAX_DURATION_US)
            else -> min(source.durationUs, StickerProject.MAX_DURATION_US)
        }
        val start = if (source.kind == SourceKind.VIDEO) pick.fromUs.coerceIn(0, end - 1) else 0
        return VisualClip(id = newId(), sourceId = source.id, windowInUs = start, windowOutUs = end, inUs = start, outUs = end)
    }

    /** The sound of a video clip as an independent element, in sync with it. */
    fun extracted(source: MediaSource, clip: VisualClip, startUs: Long) = AudioClip(
        id = newId(), sourceId = source.id, origin = AudioOrigin.EXTRACTED, inUs = clip.inUs, outUs = clip.outUs, startUs = startUs, speed = clip.speed,
    )

    fun sound(source: MediaSource, origin: AudioOrigin, atUs: Long) = AudioClip(
        id = newId(), sourceId = source.id, origin = origin, outUs = min(source.durationUs, StickerProject.MAX_DURATION_US), startUs = atUs,
    )

    companion object {
        const val SLIDE_US = 500_000L
    }
}
