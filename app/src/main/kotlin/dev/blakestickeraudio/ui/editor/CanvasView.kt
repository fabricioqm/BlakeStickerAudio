package dev.blakestickeraudio.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.checkerboard
import dev.blakestickeraudio.media.Extent
import dev.blakestickeraudio.media.Layout
import dev.blakestickeraudio.media.ProjectRenderer
import dev.blakestickeraudio.media.StickerFonts
import dev.blakestickeraudio.model.PreviewBackground
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.StrokePath
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.Transform
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** Brush settings while the drawing panel is open. */
class DrawingState {
    val strokes = mutableStateListOf<StrokePath>()
    var color by mutableStateOf(0xFFFF5C8A.toInt())
    var width by mutableStateOf(14f)
    var erasing by mutableStateOf(false)
    internal var current by mutableStateOf<List<Float>>(emptyList())
}

/** Preview where the elements are moved directly: drag, pinch and rotate. */
@Composable
fun CanvasView(model: EditorViewModel, drawing: DrawingState?, modifier: Modifier = Modifier) {
    val project = model.project ?: return
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var guides by remember { mutableStateOf(false to false) }
    val current by rememberUpdatedState(project)

    fun sizeOf(p: StickerProject, id: String): Pair<Extent, Transform>? {
        p.clips.firstOrNull { it.id == id }?.let { clip -> return Layout.clipSize(p, clip)?.let { it to clip.transform } }
        return p.layers.firstOrNull { it.id == id }?.let { Layout.layerSize(p, it) { font -> StickerFonts.typeface(context, font) } to it.transform }
    }

    /** The element drawn on top at a point, given as fractions of the canvas. */
    fun elementAt(p: StickerProject, x: Float, y: Float): String? {
        for (layer in Timeline.visibleLayers(p, model.playheadUs).asReversed()) {
            val (size, transform) = sizeOf(p, layer.id) ?: continue
            if (Layout.contains(p, size, transform, x, y, 10f)) return layer.id
        }
        val clip = Timeline.locate(p, model.playheadUs)?.clip ?: return null
        val (size, transform) = sizeOf(p, clip.id) ?: return null
        return clip.id.takeIf { Layout.contains(p, size, transform, x, y, 0f) }
    }

    BoxWithConstraints(modifier, Alignment.Center) {
        val ratio = project.canvas.width / project.canvas.height
        val width = min(maxWidth.value, maxHeight.value * ratio).dp
        val height = width / ratio
        val background = when (project.editor.previewBackground) {
            PreviewBackground.CHECKER -> Modifier.checkerboard(12.dp)
            PreviewBackground.LIGHT -> Modifier.background(Color.White)
            PreviewBackground.DARK -> Modifier.background(Color(0xFF0B0B0D))
            PreviewBackground.CHAT -> Modifier.background(Color(0xFF0B141A))
        }
        // Gestures cover the whole area: an element may stick out of the canvas, and so may its handle.
        Box(
            Modifier.fillMaxSize().semantics { contentDescription = "Lienzo del sticker" }
                .then(
                    if (drawing != null) {
                        Modifier.pointerInput(drawing) { draw(drawing, { current }) }
                    } else {
                        Modifier.pointerInput(model) {
                            manipulate(
                                model, { current }, ::elementAt, ::sizeOf,
                                onGuides = { new ->
                                    if (new != guides) {
                                        if (new.first && !guides.first || new.second && !guides.second) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        guides = new
                                    }
                                },
                            )
                        }
                    },
                ),
            Alignment.Center,
        ) {
            Canvas(Modifier.size(width, height).clip(MaterialTheme.shapes.medium).then(background)) {
                model.frame?.let { drawImage(it, dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Medium) }
                if (drawing != null) {
                    val unit = size.width / project.canvas.width
                    val strokes = drawing.strokes + listOfNotNull(
                        drawing.current.takeIf { it.isNotEmpty() }?.let { StrokePath(it, drawing.color, drawing.width, drawing.erasing) },
                    )
                    withTransform({ scale(unit, unit, Offset.Zero) }) { drawIntoCanvas { ProjectRenderer.drawStrokes(strokes, it.nativeCanvas) } }
                }
                if (guides.first) drawLine(Studio.VioletBright, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 1.5.dp.toPx())
                if (guides.second) drawLine(Studio.VioletBright, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.5.dp.toPx())
            }
            Canvas(Modifier.size(width, height)) {
                val id = model.selectedOnCanvas
                if (drawing == null && id != null && !model.playing) {
                    sizeOf(project, id)?.let { (extent, transform) ->
                        val unit = size.width / project.canvas.width
                        val box = Size(extent.width * transform.scale * unit, extent.height * transform.scale * unit)
                        val center = Offset(transform.cx * size.width, transform.cy * size.height)
                        rotate(transform.rotation, center) {
                            val corner = Offset(center.x - box.width / 2, center.y - box.height / 2)
                            drawRect(Color.Black.copy(alpha = 0.35f), corner, box, style = Stroke(3.5.dp.toPx()))
                            drawRect(Studio.VioletBright, corner, box, style = Stroke(2.dp.toPx()))
                            for (x in listOf(corner.x, corner.x + box.width)) for (y in listOf(corner.y, corner.y + box.height)) {
                                val main = x > center.x && y > center.y
                                drawCircle(if (main) Studio.Violet else Color.White, (if (main) 8.dp else 4.5.dp).toPx(), Offset(x, y))
                                if (main) drawCircle(Color.White, 8.dp.toPx(), Offset(x, y), style = Stroke(2.dp.toPx()))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Where the canvas is inside the area that receives the gestures. */
private fun PointerInputScope.canvasArea(project: StickerProject): Rect {
    val ratio = project.canvas.width / project.canvas.height
    val width = min(size.width.toFloat(), size.height * ratio)
    return Rect(Offset((size.width - width) / 2, (size.height - width / ratio) / 2), Size(width, width / ratio))
}

private suspend fun PointerInputScope.draw(state: DrawingState, project: () -> StickerProject) = awaitEachGesture {
    val area = canvasArea(project())
    val unit = project().canvas.width / area.width
    fun point(at: Offset) = listOf((at.x - area.left) * unit, (at.y - area.top) * unit)
    val down = awaitFirstDown()
    state.current = point(down.position)
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id } ?: break
        if (change.changedToUp() || !change.pressed) break
        for (old in change.historical) state.current += point(old.position)
        state.current += point(change.position)
        change.consume()
    }
    state.strokes += StrokePath(state.current, state.color, state.width, state.erasing)
    state.current = emptyList()
}

private suspend fun PointerInputScope.manipulate(
    model: EditorViewModel, project: () -> StickerProject, elementAt: (StickerProject, Float, Float) -> String?,
    sizeOf: (StickerProject, String) -> Pair<Extent, Transform>?, onGuides: (Pair<Boolean, Boolean>) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown()
    val p = project()
    val area = canvasArea(p)
    val touch = down.position - area.topLeft
    val x = touch.x / area.width
    val y = touch.y / area.height
    val unit = area.width / p.canvas.width

    // The violet corner of the selected element resizes and rotates it with one finger.
    val selected = model.selectedOnCanvas
    val handle = selected?.let { id -> sizeOf(p, id) }?.let { (extent, t) ->
        val angle = t.rotation * PI / 180
        val hx = extent.width * t.scale * unit / 2
        val hy = extent.height * t.scale * unit / 2
        Offset((t.cx * area.width + hx * cos(angle) - hy * sin(angle)).toFloat(), (t.cy * area.height + hx * sin(angle) + hy * cos(angle)).toFloat())
    }
    val resizing = handle != null && (handle - touch).getDistance() < 26.dp.toPx()
    // A selected element keeps the gesture even if another one is above it.
    val target = when {
        resizing -> selected
        selected != null && sizeOf(p, selected)?.let { (extent, t) -> Layout.contains(p, extent, t, x, y, 14f) } == true -> selected
        else -> elementAt(p, x, y)
    }
    val start = target?.let { sizeOf(p, it)?.second }
    var moved = false
    var cx = start?.cx ?: 0f
    var cy = start?.cy ?: 0f
    var scale = start?.scale ?: 1f
    var rotation = start?.rotation ?: 0f
    var travel = Offset.Zero
    val key = Any()

    while (true) {
        val event = awaitPointerEvent()
        if (event.changes.none { it.pressed }) break
        if (event.changes.none { it.positionChanged() }) continue
        val pan = event.calculatePan()
        travel += pan
        if (!moved && travel.getDistance() < viewConfiguration.touchSlop && event.changes.size < 2) continue
        if (target == null || start == null) continue
        if (!moved) {
            moved = true
            model.pause()
            model.select(target)
        }
        if (resizing && event.changes.size == 1) {
            val position = event.changes.first().position - area.topLeft
            val center = Offset(cx * area.width, cy * area.height)
            val from = handle!! - center
            val to = position - center
            scale = (start.scale * hypot(to.x, to.y) / hypot(from.x, from.y).coerceAtLeast(1f)).coerceIn(MIN_SCALE, MAX_SCALE)
            rotation = start.rotation + ((atan2(to.y, to.x) - atan2(from.y, from.x)) * 180 / PI).toFloat()
        } else {
            cx += pan.x / area.width
            cy += pan.y / area.height
            if (event.changes.count { it.pressed } > 1) {
                val zoom = event.calculateZoom()
                val turn = event.calculateRotation()
                scale = (scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
                rotation += turn
                // Zooms around the fingers instead of around the element's center.
                val centroid = event.calculateCentroid()
                if (centroid != Offset.Unspecified) {
                    cx += (cx - (centroid.x - area.left) / area.width) * (zoom - 1)
                    cy += (cy - (centroid.y - area.top) / area.height) * (zoom - 1)
                }
            }
        }
        val snapX = !resizing && abs(cx - 0.5f) < SNAP
        val snapY = !resizing && abs(cy - 0.5f) < SNAP
        onGuides(snapX to snapY)
        val straight = Math.round(rotation / 90f) * 90f
        val angle = if (abs(rotation - straight) < 3f) straight else rotation
        model.transform(target, key) {
            it.copy(cx = if (snapX) 0.5f else cx.coerceIn(-0.5f, 1.5f), cy = if (snapY) 0.5f else cy.coerceIn(-0.5f, 1.5f), scale = scale, rotation = angle % 360f)
        }
        event.changes.forEach { it.consume() }
    }
    onGuides(false to false)
    model.endGesture()
    if (!moved) model.select(if (target != null) elementAt(p, x, y) else null)
}

private const val SNAP = 0.012f
private const val MIN_SCALE = 0.05f
private const val MAX_SCALE = 12f
