package dev.blakestickeraudio.model

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToLong

/** The piece of a video or sound that a range bar shows from its left end to its right end. */
data class RangeWindow(val startUs: Double, val spanUs: Double) {
    val endUs: Double get() = startUs + spanUs

    /** Where an instant falls in the bar: 0 is its left end and 1 its right end (it can be outside). */
    fun fractionOf(timeUs: Long): Float = ((timeUs - startUs) / spanUs).toFloat()

    fun timeAt(fraction: Float): Long = (startUs + spanUs * fraction).roundToLong()

    /** Moves the window along the source, never past its ends. */
    fun panned(byUs: Double, durationUs: Long): RangeWindow =
        copy(startUs = (startUs + byUs).coerceIn(0.0, (durationUs - spanUs).coerceAtLeast(0.0)))

    companion object {
        /** How much the enlarged bar shows: about 6 ms for every dp of the finger. */
        private const val ZOOM_SPAN_US = 2_000_000.0

        /** Pictures that fill the enlarged bar. */
        const val DETAIL_PICTURES = 8

        fun whole(durationUs: Long) = RangeWindow(0.0, durationUs.coerceAtLeast(1).toDouble())

        fun zoomSpan(durationUs: Long): Double = minOf(ZOOM_SPAN_US, durationUs.coerceAtLeast(1) / 2.0)

        /** Every how much time the enlarged bar has a picture. */
        fun detailStep(durationUs: Long): Double = zoomSpan(durationUs) / DETAIL_PICTURES

        /** The picture of [window] nearest to its middle that is not in [known] yet, or null. */
        fun nextDetail(window: RangeWindow, stepUs: Double, known: Set<Int>): Int? {
            val middle = (window.startUs + window.spanUs / 2) / stepUs - 0.5
            // The end of the window is outside: a picture that starts there is not seen.
            val last = ceil(window.endUs / stepUs).toInt() - 1
            return (floor(window.startUs / stepUs).toInt()..last).filter { it !in known }.minByOrNull { abs(it - middle) }
        }

        /** Window of [spanUs] that keeps an instant at [fraction] of the bar, inside the source. */
        fun around(timeUs: Long, fraction: Float, spanUs: Double, durationUs: Long): RangeWindow =
            RangeWindow(timeUs - spanUs * fraction, spanUs).panned(0.0, durationUs)

        /** Length between [from] and [to]; each step enlarges in proportion, so that it looks even. */
        fun spanBetween(from: Double, to: Double, progress: Float): Double = from * (to / from).pow(progress.toDouble())

        /**
         * How fast the enlarged bar moves when the finger pushes against one of its ends: windows per second, negative
         * towards the start. [grabbedAt] is where the handle was when the bar was enlarged: one grabbed right at an end
         * does not move by itself.
         */
        fun edgeSpeed(fraction: Float, grabbedAt: Float): Float {
            val low = minOf(EDGE, grabbedAt - EDGE_SLACK)
            val high = maxOf(1 - EDGE, grabbedAt + EDGE_SLACK)
            return when {
                fraction < low -> -((low - fraction) / EDGE).coerceAtMost(1.5f)
                fraction > high -> ((fraction - high) / EDGE).coerceAtMost(1.5f)
                else -> 0f
            }
        }

        private const val EDGE = 0.08f
        private const val EDGE_SLACK = 0.03f
    }
}

/** A mark of a ruler: [labelled] ones carry their time, the rest are dots. */
data class RulerMark(val timeUs: Long, val labelled: Boolean)

/** Marks for [window], with at most [maxLabels] round times and three dots between each two. */
fun rulerMarks(window: RangeWindow, durationUs: Long, maxLabels: Int): List<RulerMark> {
    val step = RULER_STEPS_MS.map { it * 1000 }.let { steps -> steps.firstOrNull { window.spanUs / it <= maxLabels } ?: steps.last() }
    val dot = step / 4.0
    return generateSequence(floor(window.startUs / dot).toLong()) { it + 1 }
        .map { RulerMark((it * dot).roundToLong(), labelled = it % 4 == 0L) }
        .takeWhile { it.timeUs <= window.endUs }
        .filter { it.timeUs >= window.startUs && it.timeUs <= durationUs }
        .toList()
}

private val RULER_STEPS_MS = listOf(
    100L, 200, 500, 1_000, 2_000, 5_000, 10_000, 15_000, 30_000, 60_000, 120_000, 300_000, 600_000, 1_200_000, 3_600_000,
)
