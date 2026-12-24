package dev.blakestickeraudio.ui.editor

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.model.RangeWindow
import dev.blakestickeraudio.model.rulerMarks
import dev.blakestickeraudio.ui.exactTime
import kotlin.math.abs

/** What a drag on a [RangeBar] moves. */
enum class RangeTarget { START, END, PLAYHEAD }

/** What the finger is doing on a [RangeBar], shared with the [RangeRuler] over it. */
@Stable
class RangeBarState {
    /** What is being dragged, or null. */
    var dragging: RangeTarget? by mutableStateOf(null)
        internal set

    /** The finger rested on a handle and the bar is enlarged around it. */
    internal var precise: Boolean by mutableStateOf(false)

    /** The piece shown while the bar is enlarged or changing size; null is everything. */
    internal var window: RangeWindow? by mutableStateOf(null)

    /** Piece that is or will be shown enlarged, whose content is needed in detail. */
    var detail: RangeWindow? by mutableStateOf(null)
        internal set

    /** Where the finger holds the handle: 0 is the left end of the bar and 1 the right one. */
    internal var finger: Float = 0f

    val draggingHandle: Boolean get() = dragging == RangeTarget.START || dragging == RangeTarget.END
}

/** Space at both sides of the bar. It answers to touches too, because the handles start next to the edge of the screen. */
private val Margin = 14.dp
private val HandleWidth = 16.dp
private val TouchRadius = 28.dp

/** Resting the finger this long on a handle enlarges the bar; moving less than the slop is resting. */
private const val HOLD_MS = 220L
private val HoldSlop = 6.dp
private const val ZOOM_ANIMATION_MS = 220

/**
 * A whole video or sound with two handles that choose the part to use: outside them it is dimmed. Dragging a handle
 * moves that end and touching anywhere else moves the playhead.
 *
 * A handle moves quickly over the whole source. When the finger rests on it, the bar enlarges around that point to about
 * two seconds, so the same movement now chooses milliseconds; pushing against an end of the bar goes on along the
 * source. Letting go shows everything again.
 *
 * @param position instant of the source that is playing, or null if it is not this one
 * @param content draws a piece of the source along the whole width
 */
@Composable
fun RangeBar(
    state: RangeBarState, durationUs: Long, startUs: Long, endUs: Long, position: () -> Long?, color: Color, description: String,
    onMove: (RangeTarget, Long) -> Unit, onDrop: (RangeTarget) -> Unit, modifier: Modifier = Modifier, content: DrawScope.(RangeWindow) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val start by rememberUpdatedState(startUs)
    val end by rememberUpdatedState(endUs)
    val duration by rememberUpdatedState(durationUs.coerceAtLeast(1))
    val latestMove by rememberUpdatedState(onMove)
    val latestDrop by rememberUpdatedState(onDrop)

    fun move(target: RangeTarget, timeUs: Long) = latestMove(target, if (target == RangeTarget.PLAYHEAD) timeUs.coerceIn(start, (end - 1).coerceAtLeast(start)) else timeUs)

    ZoomEffect(state, duration, handleUs = { if (it == RangeTarget.START) start else end }, ::move)

    Box(modifier.fillMaxWidth().height(60.dp).systemGestureExclusion().semantics { contentDescription = description }) {
        Canvas(Modifier.fillMaxSize().padding(horizontal = Margin + HandleWidth, vertical = 4.dp).clip(RoundedCornerShape(6.dp)).background(Studio.SurfaceHigh)) {
            content(state.window ?: RangeWindow.whole(duration))
        }
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    state.window = null
                    val hw = HandleWidth.toPx()
                    val left = Margin.toPx() + hw
                    val width = size.width - 2 * left
                    fun window() = state.window ?: RangeWindow.whole(duration)

                    val startX = left + width * window().fractionOf(start)
                    val endX = left + width * window().fractionOf(end)
                    val toStart = abs(down.position.x - (startX - hw / 2))
                    val toEnd = abs(down.position.x - (endX + hw / 2))
                    val touch = TouchRadius.toPx()
                    val target = when {
                        toStart <= touch && toStart <= toEnd -> RangeTarget.START
                        toEnd <= touch -> RangeTarget.END
                        else -> RangeTarget.PLAYHEAD
                    }
                    // Keeps the handle under the finger instead of jumping to it.
                    val grab = when (target) {
                        RangeTarget.START -> startX - down.position.x
                        RangeTarget.END -> endX - down.position.x
                        RangeTarget.PLAYHEAD -> 0f
                    }
                    fun follow(x: Float) { state.finger = (x + grab - left) / width }
                    fun drag(x: Float) {
                        follow(x)
                        move(target, window().timeAt(state.finger.coerceIn(0f, 1f)))
                    }
                    down.consume()
                    follow(down.position.x)
                    state.dragging = target
                    try {
                        if (target == RangeTarget.PLAYHEAD) drag(down.position.x)
                        val slop = HoldSlop.toPx()
                        var restX = down.position.x
                        var restSince = down.uptimeMillis
                        var now = down.uptimeMillis
                        while (true) {
                            val event = if (target == RangeTarget.PLAYHEAD || state.precise) {
                                awaitPointerEvent()
                            } else {
                                withTimeoutOrNull((HOLD_MS - (now - restSince)).coerceAtLeast(1)) { awaitPointerEvent() }
                            }
                            if (event == null) {
                                state.precise = true
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                continue
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            change.consume()
                            now = change.uptimeMillis
                            if (abs(change.position.x - restX) > slop) {
                                restX = change.position.x
                                restSince = now
                            }
                            // Touching a handle without moving it changes nothing.
                            if (change.position.x != change.previousPosition.x) drag(change.position.x)
                        }
                    } finally {
                        state.dragging = null
                        state.precise = false
                        latestDrop(target)
                    }
                }
            }.padding(horizontal = Margin),
        ) {
            val window = state.window ?: RangeWindow.whole(duration)
            val hw = HandleWidth.toPx()
            val width = size.width - 2 * hw
            fun xOf(timeUs: Long) = hw + width * window.fractionOf(timeUs).coerceIn(0f, 1f)
            fun shown(timeUs: Long) = window.fractionOf(timeUs) in -0.001f..1.001f
            val startX = xOf(startUs)
            val endX = xOf(endUs)
            val inset = 4.dp.toPx()
            val shade = Studio.Background.copy(alpha = 0.72f)
            drawRect(shade, Offset(hw, inset), Size(startX - hw, size.height - 2 * inset))
            drawRect(shade, Offset(endX, inset), Size(size.width - hw - endX, size.height - 2 * inset))

            val stroke = 3.dp.toPx()
            drawRect(color, Offset(startX, 0f), Size(endX - startX, stroke))
            drawRect(color, Offset(startX, size.height - stroke), Size(endX - startX, stroke))
            if (shown(startUs)) handle(color, startX - hw)
            if (shown(endUs)) handle(color, endX)

            val playing = if (state.draggingHandle) null else position()
            if (playing != null && playing in startUs..endUs && shown(playing)) {
                val w = 3.dp.toPx()
                drawRoundRect(Color.White, Offset(xOf(playing) - w / 2, 0f), Size(w, size.height), CornerRadius(w / 2))
            }
        }
    }
}

private fun DrawScope.handle(color: Color, left: Float) {
    val width = HandleWidth.toPx()
    drawRoundRect(color, Offset(left, 0f), Size(width, size.height), CornerRadius(7.dp.toPx()))
    val grip = Size(3.dp.toPx(), 18.dp.toPx())
    drawRoundRect(Studio.Background.copy(alpha = 0.85f), Offset(left + (width - grip.width) / 2, (size.height - grip.height) / 2), grip, CornerRadius(grip.width / 2))
}

/**
 * Enlarges the bar around the handle being held, moves it along the source while the finger pushes against one of its
 * ends, and brings everything back when the finger is lifted.
 */
@Composable
private fun ZoomEffect(state: RangeBarState, durationUs: Long, handleUs: (RangeTarget) -> Long, move: (RangeTarget, Long) -> Unit) {
    val latestHandle by rememberUpdatedState(handleUs)
    val latestMove by rememberUpdatedState(move)
    val held = remember { mutableStateOf(RangeTarget.END) }
    LaunchedEffect(state.precise, state.dragging, durationUs) {
        val whole = RangeWindow.whole(durationUs)
        val target = state.dragging
        when {
            target != null && state.precise -> {
                held.value = target
                val span = RangeWindow.zoomSpan(durationUs)
                val grabbedAt = whole.fractionOf(latestHandle(target))
                state.detail = RangeWindow.around(latestHandle(target), grabbedAt, span, durationUs)
                animate(0f, 1f, animationSpec = tween(ZOOM_ANIMATION_MS)) { progress, _ ->
                    val time = latestHandle(target)
                    val fraction = (state.window ?: whole).fractionOf(time)
                    state.window = RangeWindow.around(time, fraction, RangeWindow.spanBetween(whole.spanUs, span, progress), durationUs)
                }
                var last = withFrameNanos { it }
                while (true) {
                    val now = withFrameNanos { it }
                    val seconds = (now - last) / 1e9
                    last = now
                    val window = state.window ?: continue
                    val moved = window.panned(RangeWindow.edgeSpeed(state.finger, grabbedAt) * window.spanUs * seconds, durationUs)
                    if (moved != window) {
                        state.window = moved
                        state.detail = moved
                        latestMove(target, moved.timeAt(state.finger.coerceIn(0f, 1f)))
                    }
                }
            }
            target != null -> state.window = null
            else -> {
                state.detail = null
                val from = state.window ?: return@LaunchedEffect
                val time = latestHandle(held.value)
                val fraction = from.fractionOf(time).coerceIn(0f, 1f)
                animate(0f, 1f, animationSpec = tween(ZOOM_ANIMATION_MS)) { progress, _ ->
                    state.window = RangeWindow.around(
                        time, lerp(fraction, whole.fractionOf(time), progress), RangeWindow.spanBetween(from.spanUs, whole.spanUs, progress), durationUs,
                    )
                }
                state.window = null
            }
        }
    }
}

/**
 * Times over the bar while a handle is dragged: round marks for what the bar shows, and the exact time of the handle in
 * a bubble that follows it.
 */
@Composable
fun RangeRuler(state: RangeBarState, durationUs: Long, startUs: Long, endUs: Long, color: Color, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelSmall.copy(color = Studio.TextSoft, fontFeatureSettings = "tnum")
    val time = MaterialTheme.typography.labelLarge.copy(color = Studio.Background, fontFeatureSettings = "tnum")
    Canvas(modifier.fillMaxWidth()) {
        val target = state.dragging ?: return@Canvas
        val window = state.window ?: RangeWindow.whole(durationUs)
        val hw = HandleWidth.toPx()
        val width = size.width - 2 * hw
        val middle = size.height / 2
        fun xOf(timeUs: Long) = hw + width * window.fractionOf(timeUs)

        val at = if (target == RangeTarget.START) startUs else endUs
        val text = measurer.measure(exactTime(at), time)
        val padH = 10.dp.toPx()
        val bubble = Size(text.size.width + 2 * padH, size.height)
        val left = (xOf(at) - bubble.width / 2).coerceIn(0f, (size.width - bubble.width).coerceAtLeast(0f))
        val gap = 6.dp.toPx()
        val taken = mutableListOf((left - gap)..(left + bubble.width + gap))

        val marks = rulerMarks(window, durationUs, maxLabels = (width / 78.dp.toPx()).toInt().coerceAtLeast(2))
        for (mark in marks) if (mark.labelled) {
            val layout = measurer.measure(exactTime(mark.timeUs, short = true), label)
            val x = (xOf(mark.timeUs) - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width)
            val right = x + layout.size.width
            if (taken.none { x <= it.endInclusive && right >= it.start }) {
                drawText(layout, topLeft = Offset(x, middle - layout.size.height / 2f))
                taken += (x - gap)..(right + gap)
            }
        }
        for (mark in marks) if (!mark.labelled) {
            val x = xOf(mark.timeUs)
            if (taken.none { x in it }) drawCircle(Studio.TextFaint.copy(alpha = 0.6f), 1.5.dp.toPx(), Offset(x, middle))
        }
        drawRoundRect(color, Offset(left, 0f), bubble, CornerRadius(8.dp.toPx()))
        drawText(text, topLeft = Offset(left + padH, middle - text.size.height / 2f))
    }
}
