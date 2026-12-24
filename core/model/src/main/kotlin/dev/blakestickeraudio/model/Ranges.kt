package dev.blakestickeraudio.model

import kotlin.math.max
import kotlin.math.min

/** Videos up to this long are prepared whole, so that choosing any part of them is immediate. */
private const val WHOLE_US = 15_000_000L

/** From a longer video, only the chosen part and this much on each side. */
private const val MARGIN_US = 3_000_000L

private const val MIN_SOUND_US = 50_000L

/** Which part of a source must be ready to edit when the one between two instants is used. */
fun MediaSource.partToPrepare(fromUs: Long, toUs: Long): TimeRange =
    if (kind != SourceKind.VIDEO || durationUs <= WHOLE_US) TimeRange(0, durationUs) else TimeRange(max(0, fromUs - MARGIN_US), min(durationUs, toUs + MARGIN_US))

/** Uses another part of the source, starting as near as possible to [timeUs]. */
fun VisualClip.startingAt(timeUs: Long, source: MediaSource): VisualClip {
    val from = timeUs.coerceIn(0, max(0, outUs - shortestUs))
    return using(from, min(outUs, from + StickerProject.MAX_DURATION_US), source)
}

/** Uses another part of the source, ending as near as possible to [timeUs]. */
fun VisualClip.endingAt(timeUs: Long, source: MediaSource): VisualClip {
    val to = timeUs.coerceIn(min(inUs + shortestUs, source.durationUs), source.durationUs)
    return using(max(inUs, to - StickerProject.MAX_DURATION_US), to, source)
}

private val VisualClip.shortestUs get() = (StickerProject.MIN_CLIP_US * speed).toLong()

private fun VisualClip.using(fromUs: Long, toUs: Long, source: MediaSource): VisualClip {
    val moved = copy(inUs = fromUs, outUs = toUs)
    return when {
        // Every frame there was removed by hand.
        Timeline.lengthUs(moved) < StickerProject.MIN_CLIP_US / 2 -> this
        fromUs >= windowInUs && toUs <= windowOutUs -> moved
        else -> source.partToPrepare(fromUs, toUs).let {
            moved.copy(windowInUs = it.startUs, windowOutUs = it.endUs, masksInUs = masksInUs ?: windowInUs, masksOutUs = masksOutUs ?: windowOutUs)
        }
    }
}

/** Whether the background was removed, but not from all of the part that is used now. */
val VisualClip.lacksMasks: Boolean
    get() = frameMasksFile != null && (inUs < (masksInUs ?: windowInUs) || outUs > (masksOutUs ?: windowOutUs))

fun AudioClip.startingAt(timeUs: Long): AudioClip {
    val from = timeUs.coerceIn(0, max(0, outUs - shortestUs))
    return copy(inUs = from, outUs = min(outUs, from + StickerProject.MAX_DURATION_US))
}

fun AudioClip.endingAt(timeUs: Long, source: MediaSource): AudioClip {
    val to = timeUs.coerceIn(min(inUs + shortestUs, source.durationUs), source.durationUs)
    return copy(inUs = max(inUs, to - StickerProject.MAX_DURATION_US), outUs = to)
}

private val AudioClip.shortestUs get() = (MIN_SOUND_US * speed).toLong()

/** The clip a sound was taken from, or null if it is not there or cannot be known. */
fun StickerProject.clipOf(sound: AudioClip): VisualClip? {
    if (sound.origin != AudioOrigin.EXTRACTED) return null
    val same = clips.filter { it.sourceId == sound.sourceId }
    return same.firstOrNull { it.inUs == sound.inUs && it.outUs == sound.outUs && it.speed == sound.speed && Timeline.clipStartUs(this, it.id) == sound.startUs }
        ?: same.singleOrNull()
}

/**
 * Keeps the sound of each video together with it after a change: it uses the same part, at the same speed and at the
 * same moment, and goes away with it. Sounds changed at the same time are left as they are.
 */
fun StickerProject.withSoundsFollowing(before: StickerProject): StickerProject {
    if (audio.isEmpty() || clips == before.clips) return this
    val next = audio.mapNotNull { sound ->
        val old = if (sound in before.audio) before.clipOf(sound) else null
        val new = clips.firstOrNull { it.id == old?.id }
        when {
            old == null -> sound
            new == null -> null
            new.inUs == old.inUs && new.outUs == old.outUs && new.speed == old.speed && Timeline.clipStartUs(this, new.id) == Timeline.clipStartUs(before, old.id) -> sound
            else -> sound.copy(inUs = new.inUs, outUs = new.outUs, speed = new.speed, startUs = Timeline.clipStartUs(this, new.id))
        }
    }
    return if (next == audio) this else copy(audio = next)
}
