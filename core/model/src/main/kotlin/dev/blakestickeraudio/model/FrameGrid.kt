package dev.blakestickeraudio.model

import kotlin.math.max

/**
 * Instants at which a sticker draws a new frame. Animations keep their own: sampled at any other rate, some of their
 * frames would stay longer than others, and the movement would tremble.
 */
class FrameGrid internal constructor(
    val timesUs: LongArray, val cycleUs: Long,
    /** Whether the frames are those of an animation, instead of one every so often. */
    val followsAnimation: Boolean,
) {
    private fun indexIn(cycleTimeUs: Long): Int = timesUs.binarySearch(cycleTimeUs).let { if (it >= 0) it else -it - 2 }.coerceAtLeast(0)

    /** Changes every time there is a new frame to see. */
    fun positionAt(timeUs: Long): Long = timeUs / cycleUs * timesUs.size + indexIn(timeUs % cycleUs)

    /** Start of the frame that is seen at [timeUs]. */
    fun at(timeUs: Long): Long = timeUs / cycleUs * cycleUs + timesUs[indexIn(timeUs % cycleUs)]

    companion object {
        /** Frames of an animation can be this much closer than the chosen rate asks: a GIF of 20 per second is not cut to 10 for asking for 15. */
        private const val TOLERANCE = 0.7

        private class Piece(val startUs: Long, val moves: Boolean, val opensClip: Boolean)

        /**
         * @param changes source instants at which each frame of a clip starts, or null if it is not an animation
         */
        fun of(project: StickerProject, changes: (VisualClip) -> LongArray?): FrameGrid {
            val fps = project.fps.coerceIn(1, 60)
            val cycle = Timeline.cycleUs(project)
            val pass = Timeline.passUs(project)
            var followsAnimation = false
            val pieces = ArrayList<Piece>()
            var start = 0L
            for (clip in project.clips) {
                val length = Timeline.lengthUs(clip)
                if (length <= 0) continue
                val own = changes(clip)
                val video = project.source(clip.sourceId)?.kind == SourceKind.VIDEO
                if (own != null) followsAnimation = true
                for (at in own?.let { framesOf(clip, it) } ?: longArrayOf(0)) if (at < length) pieces += Piece(start + at, video, opensClip = at == 0L)
                start += length
            }
            if (pieces.isEmpty()) pieces += Piece(0, moves = false, opensClip = true)
            if (project.loop == LoopMode.PING_PONG && pass > 0) {
                // On the way back, each piece starts where it ended.
                val forward = pieces.toList()
                for (i in forward.indices.reversed()) pieces += Piece(cycle - (forward.getOrNull(i + 1)?.startUs ?: pass), forward[i].moves, opensClip = false)
            }

            val nearest = (TOLERANCE * 1_000_000 / fps).toLong()
            val kept = ArrayList<Piece>()
            var keptUs = 0L
            pieces.forEachIndexed { index, piece ->
                val length = (pieces.getOrNull(index + 1)?.startUs ?: cycle) - piece.startUs
                if (piece.opensClip || kept.isEmpty() || piece.startUs - kept.last().startUs >= nearest) {
                    kept += piece
                    keptUs = length
                } else if (length > keptUs * 3 / 2) {
                    // Too close, but the one that hardly has time to be seen is the other.
                    if (!kept.last().opensClip) kept.removeAt(kept.lastIndex)
                    kept += piece
                    keptUs = length
                }
            }
            val layersMove = project.layers.any { it.motion != Motion.NONE || it.startUs > 0 || it.endUs != null }
            val times = ArrayList<Long>()
            kept.forEachIndexed { index, piece ->
                val length = (if (index + 1 < kept.size) kept[index + 1].startUs else cycle) - piece.startUs
                val steps = if (piece.moves || layersMove) max(1, Math.round(length * fps / 1_000_000.0).toInt()) else 1
                for (step in 0 until steps) times += piece.startUs + length * step / steps
            }
            return FrameGrid(times.toLongArray(), cycle, followsAnimation)
        }

        /** Moments of a clip, from its start, at which another frame of its source appears. */
        private fun framesOf(clip: VisualClip, changes: LongArray): LongArray {
            val starts = ArrayList<Long>()
            var before = 0L
            for (segment in Timeline.keptSegments(clip)) {
                starts += before
                for (change in changes) if (change > segment.startUs && change < segment.endUs) starts += before + change - segment.startUs
                before += segment.lengthUs
            }
            // Played backwards, each frame starts where it ended.
            val offsets = if (clip.reversed) starts.indices.reversed().map { before - (starts.getOrNull(it + 1) ?: before) } else starts
            return LongArray(offsets.size) { index ->
                var local = (offsets[index] / clip.speed.toDouble()).toLong()
                while ((local * clip.speed.toDouble()).toLong() < offsets[index]) local++
                local
            }
        }
    }
}
