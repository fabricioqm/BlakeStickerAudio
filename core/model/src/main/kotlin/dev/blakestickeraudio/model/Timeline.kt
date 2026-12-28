package dev.blakestickeraudio.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A point of the visual track: which clip is on screen and which instant of its source it shows. */
data class ClipPosition(val index: Int, val clip: VisualClip, val sourceUs: Long, val localUs: Long)

/** Pure timeline arithmetic, shared by the preview and every exporter so that both always agree. */
object Timeline {

    // ---- Clips -----------------------------------------------------------------------------------------------------

    /** The parts of the source that are kept, in source order. */
    fun keptSegments(clip: VisualClip): List<TimeRange> {
        val result = ArrayList<TimeRange>()
        var cursor = clip.inUs
        for (cut in clip.cuts) {
            if (cut.endUs <= cursor) continue
            if (cut.startUs >= clip.outUs) break
            if (cut.startUs > cursor) result += TimeRange(cursor, cut.startUs)
            cursor = max(cursor, cut.endUs)
        }
        if (cursor < clip.outUs) result += TimeRange(cursor, clip.outUs)
        return result
    }

    /** Source time kept by the clip, before applying its speed. */
    fun contentUs(clip: VisualClip): Long = keptSegments(clip).sumOf { it.lengthUs }

    /** Time the clip takes on the timeline. */
    fun lengthUs(clip: VisualClip): Long = (contentUs(clip) / clip.speed.toDouble()).toLong()

    /** Source instant shown [localUs] after the clip starts. */
    fun sourceTimeAt(clip: VisualClip, localUs: Long): Long {
        val segments = keptSegments(clip)
        if (segments.isEmpty()) return clip.inUs
        val total = segments.sumOf { it.lengthUs }
        var offset = (localUs * clip.speed.toDouble()).toLong().coerceIn(0, total - 1)
        if (clip.reversed) offset = total - 1 - offset
        for (segment in segments) {
            if (offset < segment.lengthUs) return segment.startUs + offset
            offset -= segment.lengthUs
        }
        return segments.last().endUs - 1
    }

    /** Adds a removed range, merging it with the ones it touches. */
    fun addCut(cuts: List<TimeRange>, cut: TimeRange): List<TimeRange> {
        if (cut.lengthUs <= 0) return cuts
        val result = ArrayList<TimeRange>()
        var merged = cut
        for (other in cuts.sortedBy { it.startUs }) {
            if (other.endUs < merged.startUs || other.startUs > merged.endUs) {
                result += other
            } else {
                merged = TimeRange(min(other.startUs, merged.startUs), max(other.endUs, merged.endUs))
            }
        }
        result += merged
        return result.sortedBy { it.startUs }
    }

    /** Brings a removed range back. */
    fun removeCut(cuts: List<TimeRange>, range: TimeRange): List<TimeRange> = cuts.flatMap { cut ->
        listOf(
            TimeRange(cut.startUs, min(cut.endUs, range.startUs)),
            TimeRange(max(cut.startUs, range.endUs), cut.endUs),
        ).filter { it.lengthUs > 0 }
    }.distinct().sortedBy { it.startUs }

    fun isCut(cuts: List<TimeRange>, sourceUs: Long): Boolean = cuts.any { sourceUs >= it.startUs && sourceUs < it.endUs }

    /** Moment of the clip at which an instant of its source is shown; the nearest one if it is not part of the clip. */
    fun localTimeAt(clip: VisualClip, sourceUs: Long): Long {
        val segments = keptSegments(clip)
        val total = segments.sumOf { it.lengthUs }
        var offset = segments.sumOf { (min(sourceUs, it.endUs) - it.startUs).coerceAtLeast(0) }.coerceIn(0, max(0, total - 1))
        if (clip.reversed) offset = total - 1 - offset
        return (offset / clip.speed.toDouble()).toLong()
    }

    // ---- Whole project ---------------------------------------------------------------------------------------------

    /** One pass over the visual track, before any repetition. */
    fun passUs(project: StickerProject): Long = project.clips.sumOf { lengthUs(it) }

    /** One full animation cycle: what a WhatsApp sticker loops. */
    fun cycleUs(project: StickerProject): Long {
        val pass = passUs(project)
        val visual = if (project.loop == LoopMode.PING_PONG) pass * 2 else pass
        if (visual > 0) return visual
        // A canvas made only of text or drawings still needs a duration.
        return StickerProject.DEFAULT_STILL_US
    }

    fun audioEndUs(project: StickerProject): Long = project.audio.filter { !it.muted }.maxOfOrNull { it.endUs } ?: 0

    fun totalUs(project: StickerProject): Long {
        val cycle = cycleUs(project)
        val total = if (project.loopToAudio) max(cycle, audioEndUs(project)) else cycle
        return total.coerceAtMost(StickerProject.MAX_DURATION_US)
    }

    /** True when nothing moves, so the sticker can be a plain image. */
    fun isStill(project: StickerProject): Boolean {
        if (project.mode == ProjectMode.STATIC) return true
        if (project.layers.any { it.motion != Motion.NONE || it.startUs > 0 || it.endUs != null }) return false
        if (project.clips.size > 1) return false
        val clip = project.clips.firstOrNull() ?: return true
        return project.source(clip.sourceId)?.kind == SourceKind.IMAGE
    }

    /** What the visual track shows at [timeUs], taking loops into account. Null when there are no clips. */
    fun locate(project: StickerProject, timeUs: Long): ClipPosition? {
        val pass = passUs(project)
        if (pass <= 0) return null
        val cycle = cycleUs(project)
        var t = timeUs.coerceAtLeast(0) % cycle
        if (t >= pass) t = (cycle - 1 - t).coerceIn(0, pass - 1)
        project.clips.forEachIndexed { index, clip ->
            val length = lengthUs(clip)
            if (t < length) return ClipPosition(index, clip, sourceTimeAt(clip, t), t)
            t -= length
        }
        val last = project.clips.last()
        val lastLocal = (lengthUs(last) - 1).coerceAtLeast(0)
        return ClipPosition(project.clips.lastIndex, last, sourceTimeAt(last, lastLocal), lastLocal)
    }

    /** Start of the clip on the timeline. */
    fun clipStartUs(project: StickerProject, clipId: String): Long {
        var start = 0L
        for (clip in project.clips) {
            if (clip.id == clipId) return start
            start += lengthUs(clip)
        }
        return start
    }

    fun visibleLayers(project: StickerProject, timeUs: Long): List<Layer> = project.layers.filter {
        timeUs >= it.startUs && timeUs < (it.endUs ?: Long.MAX_VALUE)
    }

    /** Sampling instants of an export: the frame rate decides when, never which source frames exist. */
    fun frameTimes(durationUs: Long, fps: Int): LongArray {
        val count = max(1, Math.round(durationUs * fps / 1_000_000.0).toInt())
        return LongArray(count) { it * 1_000_000L / fps }
    }

    /**
     * Of [count] frames drawn at [fps], which ones to keep for a lower [rate]: the closest to each instant. Their own times
     * are still the right ones, so nothing speeds up or slows down.
     */
    fun framesAt(count: Int, fps: Int, rate: Int): List<Int> =
        List(max(1, Math.round(count * rate / fps.toDouble()).toInt())) { Math.round(it * fps / rate.toDouble()).toInt().coerceAtMost(count - 1) }.distinct()

    /**
     * Of the frames of an animation, shown at [timesUs], which ones to keep for a lower [rate]: one of every two, of every
     * three… Any other choice would leave some of them longer than others.
     */
    fun everyFew(timesUs: LongArray, durationUs: Long, rate: Int): List<Int> {
        val every = kotlin.math.ceil(timesUs.size * 1_000_000.0 / durationUs / rate - 0.05).toInt().coerceAtLeast(1)
        return timesUs.indices.filter { it % every == 0 }
    }
}

/** Offset applied to a layer by its [Motion]. Distances are in canvas units and angles in degrees. */
data class MotionFrame(
    val dx: Float = 0f,
    val dy: Float = 0f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val alpha: Float = 1f,
) {
    companion object {
        val REST = MotionFrame()

        /**
         * Every motion repeats a whole number of times per animation cycle and starts at rest, so stickers loop without a
         * jump and look right on their first frame, the one WhatsApp stops at.
         */
        fun at(motion: Motion, timeUs: Long, cycleUs: Long): MotionFrame {
            if (motion == Motion.NONE || cycleUs <= 0) return REST
            val period = when (motion) {
                Motion.SHAKE -> 300_000L
                Motion.PULSE, Motion.BOUNCE, Motion.BLINK -> 750_000L
                Motion.SPIN -> 2_000_000L
                else -> 1_500_000L
            }
            val repeats = max(1L, Math.round(cycleUs.toDouble() / period))
            val phase = ((timeUs.toDouble() * repeats / cycleUs) % 1.0)
            val wave = sin(phase * 2 * PI).toFloat()
            return when (motion) {
                Motion.NONE -> REST
                Motion.PULSE -> MotionFrame(scale = 1f + 0.12f * sin(phase * PI).toFloat())
                Motion.SHAKE -> MotionFrame(dx = 7f * wave, rotation = 3f * wave)
                Motion.BOUNCE -> MotionFrame(dy = -34f * abs(sin(phase * PI)).toFloat())
                Motion.FLOAT -> MotionFrame(dy = 12f * wave)
                Motion.SWING -> MotionFrame(rotation = 12f * wave)
                Motion.SPIN -> MotionFrame(rotation = (phase * 360).toFloat())
                Motion.BLINK -> MotionFrame(alpha = if (phase < 0.6) 1f else 0f)
            }
        }
    }
}
