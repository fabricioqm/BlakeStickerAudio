package dev.blakestickeraudio.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush as ColorBrush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.waveform
import dev.blakestickeraudio.model.AudioClip
import dev.blakestickeraudio.model.AudioOrigin
import dev.blakestickeraudio.model.DrawingLayer
import dev.blakestickeraudio.model.ImageLayer
import dev.blakestickeraudio.model.Layer
import dev.blakestickeraudio.model.MediaSource
import dev.blakestickeraudio.model.ShapeLayer
import dev.blakestickeraudio.model.SourceKind
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.TextLayer
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.VisualClip
import dev.blakestickeraudio.model.withTiming
import dev.blakestickeraudio.ui.Spanish
import dev.blakestickeraudio.ui.describe
import dev.blakestickeraudio.ui.preciseTime
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val RULER = 22.dp
private val GRAPHIC = 30.dp
private val PICTURE = 54.dp
private val SOUND = 42.dp
private val HANDLE = 14.dp

/**
 * Tracks under a fixed cursor: moving the tracks moves through time. Each kind of content has its own row, color and
 * drawing: frames for pictures, a waveform for sound and plain labels for text and graphics.
 */
@Composable
fun TimelineView(model: EditorViewModel, onAddPicture: () -> Unit, onAddSound: () -> Unit, modifier: Modifier = Modifier) {
    val project = model.project ?: return
    val current by rememberUpdatedState(project)
    val density = LocalDensity.current
    val perUs = with(density) { project.editor.pixelsPerSecond.dp.toPx() } / 1_000_000f
    val scale by rememberUpdatedState(perUs)
    val total = Timeline.totalUs(project)

    BoxWithConstraints(
        modifier.background(Studio.Surface).clipToBounds().semantics { contentDescription = "Línea de tiempo" }.pointerInput(model) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var start = model.playheadUs
                var dragged = 0f
                var active = false
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.changes.none { it.pressed }) break
                    if (event.changes.count { it.pressed } > 1) {
                        val zoom = event.calculateZoom()
                        if (zoom != 1f) model.zoomTimeline(zoom)
                        event.changes.forEach { it.consume() }
                        active = false
                        dragged = 0f
                        start = model.playheadUs
                        continue
                    }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: continue
                    if (change.isConsumed && !active) {
                        // A handle or a selected element is being dragged.
                        dragged = 0f
                        continue
                    }
                    dragged += change.position.x - change.previousPosition.x
                    if (!active && abs(dragged) > viewConfiguration.touchSlop && abs(dragged) > abs(change.position.y - down.position.y)) {
                        active = true
                        dragged = 0f
                        start = model.playheadUs
                    }
                    if (active) {
                        change.consume()
                        model.seek(start - (dragged / scale).toLong())
                    }
                }
                model.endGesture()
            }
        },
    ) {
        val center = constraints.maxWidth / 2f
        Column(Modifier.fillMaxSize()) {
            Ruler(model, total, perUs, center)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (layer in project.layers.asReversed()) {
                    Track(GRAPHIC) { GraphicItem(model, layer, total, perUs, center, { current }) }
                }
                Track(PICTURE) {
                    var start = 0L
                    for (clip in project.clips) {
                        val source = project.source(clip.sourceId) ?: continue
                        PictureItem(model, clip, source, start, perUs, center)
                        start += Timeline.lengthUs(clip)
                    }
                    if (project.clips.isEmpty()) {
                        AddItem("Añadir imagen, GIF o video", Icons.Rounded.Add, Studio.VioletBright, Studio.VioletDeep, model, center, onAddPicture)
                    } else if (total > start) {
                        Repetition(model, start, total, perUs, center)
                    }
                }
                for (lane in lanes(project.audio)) {
                    Track(SOUND) {
                        for (clip in lane) project.source(clip.sourceId)?.let { SoundItem(model, clip, it, perUs, center, { current }) }
                    }
                }
                if (project.audio.isEmpty()) {
                    Track(SOUND) { AddItem("Añadir sonido", Icons.Rounded.GraphicEq, Studio.Sound, Studio.SoundDeep, model, center, onAddSound) }
                }
            }
        }
        TrackIcons(project)
        // Fixed cursor.
        Canvas(Modifier.fillMaxSize()) {
            drawLine(Color.White, Offset(center, 14.dp.toPx()), Offset(center, size.height), 2.dp.toPx())
            drawCircle(Color.White, 5.dp.toPx(), Offset(center, 14.dp.toPx()))
        }
    }
}

/** Sounds that overlap go to different rows; the rest share one. */
internal fun lanes(clips: List<AudioClip>): List<List<AudioClip>> {
    val lanes = ArrayList<ArrayList<AudioClip>>()
    for (clip in clips) {
        val free = lanes.firstOrNull { lane -> lane.none { it.startUs < clip.endUs && clip.startUs < it.endUs } }
        if (free != null) free += clip else lanes += arrayListOf(clip)
    }
    return lanes
}

@Composable
private fun Track(height: Dp, content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().height(height).background(Studio.Background.copy(alpha = 0.45f)), content = content)
}

@Composable
private fun Ruler(model: EditorViewModel, total: Long, perUs: Float, center: Float) {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelSmall.copy(color = Studio.TextFaint)
    Canvas(Modifier.fillMaxWidth().height(RULER)) {
        // Chooses a step that leaves room for every label.
        val step = listOf(100_000L, 250_000L, 500_000L, 1_000_000L, 2_000_000L, 5_000_000L, 10_000_000L).first { it * perUs > 44.dp.toPx() || it == 10_000_000L }
        val head = model.playheadUs
        val first = max(0L, ((head - center / perUs) / step).toLong()) * step
        var time = first
        while (time <= total) {
            val x = center + (time - head) * perUs
            if (x > size.width) break
            drawLine(Studio.TextFaint, Offset(x, size.height - 5.dp.toPx()), Offset(x, size.height), 1.dp.toPx())
            val text = if (step >= 1_000_000) "${time / 1_000_000}s" else preciseTime(time)
            if (abs(x - center) > 22.dp.toPx()) drawText(measurer, text, Offset(x + 4.dp.toPx(), 2.dp.toPx()), style)
            time += step
        }
        val end = center + (total - head) * perUs
        if (end < size.width) drawRect(Studio.Background.copy(alpha = 0.6f), Offset(max(0f, end), 0f), Size(size.width - end, size.height))
    }
}

/** Icons on the left edge telling what each row holds, always visible. */
@Composable
private fun TrackIcons(project: StickerProject) {
    Column(Modifier.padding(top = RULER).width(30.dp).fillMaxHeight().background(ColorBrush.horizontalGradient(listOf(Studio.Surface, Studio.Surface.copy(alpha = 0f))))) {
        // Only when nothing can scroll out of place.
        if (project.layers.size <= 1 && lanes(project.audio).size <= 2) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (project.layers.isNotEmpty()) TrackIcon(Icons.Rounded.TextFields, Studio.Graphics, GRAPHIC)
                TrackIcon(Icons.Rounded.Movie, Studio.VioletBright, PICTURE)
                repeat(max(1, lanes(project.audio).size)) { TrackIcon(Icons.Rounded.GraphicEq, Studio.Sound, SOUND) }
            }
        }
    }
}

@Composable
private fun TrackIcon(icon: ImageVector, color: Color, height: Dp) {
    Box(Modifier.width(30.dp).height(height), Alignment.Center) { Icon(icon, null, Modifier.size(17.dp), tint = color) }
}

/**
 * Places an element at its time with its whole length, which may be many screens. Only the position depends on the
 * cursor, so scrolling does not recompose or measure anything.
 */
private fun Modifier.at(model: EditorViewModel, startUs: Long, lengthUs: Long, perUs: Float, center: Float) = layout { measurable, constraints ->
    val width = (lengthUs * perUs).roundToInt().coerceAtLeast(2)
    val item = measurable.measure(Constraints.fixed(width, constraints.maxHeight))
    // The size given to the parent stays inside its limits: a larger one would be centered and shown at another time.
    layout(min(width, constraints.maxWidth), item.height) { item.place((center + (startUs - model.playheadUs) * perUs).roundToInt(), 0) }
}

@Composable
private fun AddItem(text: String, icon: ImageVector, color: Color, background: Color, model: EditorViewModel, center: Float, onClick: () -> Unit) {
    Row(
        Modifier.offset { IntOffset(center.roundToInt() + 8.dp.roundToPx(), 0) }.padding(vertical = 3.dp).fillMaxHeight()
            .clip(MaterialTheme.shapes.extraSmall).background(background).clickable(onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = color)
        Text(text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
    }
}

@Composable
private fun Repetition(model: EditorViewModel, from: Long, total: Long, perUs: Float, center: Float) {
    Box(
        Modifier.at(model, from, total - from, perUs, center).padding(horizontal = 1.dp).clip(RoundedCornerShape(8.dp)).background(Studio.VioletDeep.copy(alpha = 0.55f)),
        Alignment.CenterStart,
    ) {
        Text(
            if (model.project?.audio.isNullOrEmpty()) "Vuelta" else "Se repite", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelMedium,
            color = Studio.VioletBright.copy(alpha = 0.8f), maxLines = 1,
        )
    }
}

@Composable
private fun PictureItem(model: EditorViewModel, clip: VisualClip, source: MediaSource, startUs: Long, perUs: Float, center: Float) {
    val selected = model.selectedId == clip.id
    val length = Timeline.lengthUs(clip)
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier.at(model, startUs, length, perUs, center).padding(horizontal = 1.dp).clip(shape).background(Studio.VioletDeep)
            .pointerInput(clip.id) { detectTapGestures { model.select(if (model.selectedId == clip.id) null else clip.id) } }
            .semantics { contentDescription = "Clip ${source.describe()}, ${preciseTime(length)} segundos" },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val each = size.height * 0.9f
            // Only what is on screen is drawn, however long the clip is.
            val left = -(center + (startUs - model.playheadUs) * perUs)
            val first = max(0, (left / each).toInt() - 1)
            val last = min((size.width / each).toInt(), ((left + 2 * center) / each).toInt() + 1)
            for (i in first..last) {
                val local = ((i + 0.5f) * each / perUs).toLong().coerceIn(0, max(0, length - 1))
                val picture = model.thumbnail(clip, source, Timeline.sourceTimeAt(clip, local)) ?: continue
                val side = min(picture.width, picture.height)
                clipRect(i * each, 0f, min(size.width, (i + 1) * each), size.height) {
                    drawImage(
                        picture, IntOffset((picture.width - side) / 2, (picture.height - side) / 2), IntSize(side, side),
                        IntOffset((i * each).toInt(), ((size.height - each * 1.12f) / 2).toInt()), IntSize((each * 1.12f).toInt(), (each * 1.12f).toInt()),
                    )
                }
            }
            drawRect(ColorBrush.verticalGradient(listOf(Color.Transparent, Color(0x99000000)), startY = size.height * 0.45f))
        }
        Row(Modifier.align(Alignment.BottomStart).padding(start = if (selected) 18.dp else 8.dp, end = 8.dp, top = 3.dp, bottom = 3.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
            Icon(if (source.kind == SourceKind.IMAGE) Icons.Rounded.Image else Icons.Rounded.Movie, null, Modifier.size(12.dp), tint = Color.White)
            Text(
                "${preciseTime(length)} s" + (if (clip.speed != 1f) "  ${speedText(clip.speed)}" else "") + (if (clip.reversed) "  inverso" else ""),
                style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1,
            )
        }
        if (selected) {
            Box(Modifier.fillMaxSize().border(2.dp, Studio.VioletBright, shape))
            val still = source.kind == SourceKind.IMAGE
            if (!still) {
                Handle(Studio.VioletBright, Alignment.CenterStart, "Recortar el inicio", { model.project?.clips?.first { it.id == clip.id } ?: clip }, perUs, model::endGesture) { original, movedUs ->
                    model.updateClip(clip.id, "trim-${clip.id}") { trim(it, original, movedUs, start = true) }
                    model.showInstant(clip.id, start = true)
                }
            }
            Handle(Studio.VioletBright, Alignment.CenterEnd, if (still) "Cambiar la duración" else "Recortar el final", { model.project?.clips?.first { it.id == clip.id } ?: clip }, perUs, model::endGesture) { original, movedUs ->
                model.updateClip(clip.id, "trim-${clip.id}") {
                    if (still) {
                        val end = (original.outUs + movedUs * original.speed).toLong().coerceIn(StickerProject.MIN_CLIP_US, StickerProject.MAX_DURATION_US)
                        it.copy(outUs = end, windowOutUs = end)
                    } else {
                        trim(it, original, movedUs, start = false)
                    }
                }
            }
        }
    }
}

/** Moves one end of the clip. Played backwards, the ends of the source are swapped. */
private fun trim(clip: VisualClip, original: VisualClip, movedUs: Long, start: Boolean): VisualClip {
    val delta = (movedUs * original.speed).toLong()
    val gap = (StickerProject.MIN_CLIP_US * original.speed).toLong()
    val trimsIn = start != original.reversed
    return if (trimsIn) {
        val moved = original.inUs + if (original.reversed) -delta else delta
        clip.copy(inUs = moved.coerceIn(original.windowInUs, max(original.windowInUs, original.outUs - gap)))
    } else {
        val moved = original.outUs + if (original.reversed) -delta else delta
        clip.copy(outUs = moved.coerceIn(min(original.windowOutUs, original.inUs + gap), original.windowOutUs))
    }
}

/** Shows the frame at the end being trimmed. */
private fun EditorViewModel.showInstant(clipId: String, start: Boolean) {
    val p = project ?: return
    val from = Timeline.clipStartUs(p, clipId)
    if (start) seek(from)
}

@Composable
private fun SoundItem(model: EditorViewModel, clip: AudioClip, source: MediaSource, perUs: Float, center: Float, project: () -> StickerProject) {
    val selected = model.selectedId == clip.id
    val shape = RoundedCornerShape(10.dp)
    fun now() = project().audio.firstOrNull { it.id == clip.id } ?: clip
    Box(
        Modifier.at(model, clip.startUs, clip.lengthUs, perUs, center).padding(horizontal = 1.dp).clip(shape)
            .background(if (clip.muted) Studio.SurfaceHigh else Studio.SoundDeep)
            .pointerInput(clip.id) { detectTapGestures { model.select(if (model.selectedId == clip.id) null else clip.id) } }
            .then(
                if (!selected) Modifier else Modifier.dragInTime(clip.id, perUs, ::now, model::endGesture) { original, movedUs ->
                    model.updateAudio(clip.id, "move-${clip.id}") { it.copy(startUs = snap(model, project(), clip.id, original.startUs + movedUs, original.lengthUs, perUs)) }
                },
            )
            .semantics { contentDescription = "Sonido ${source.describe()}, ${preciseTime(clip.lengthUs)} segundos" },
    ) {
        val peaks = model.peaks[clip.sourceId]
        val color = if (clip.muted) Studio.TextFaint else Studio.Sound
        Canvas(Modifier.fillMaxSize().padding(top = 13.dp, bottom = 3.dp)) {
            if (peaks == null || size.width <= 0) return@Canvas
            val from = (clip.inUs * EditorViewModel.PEAKS_PER_SECOND / 1_000_000).toInt().coerceIn(0, peaks.size)
            val to = (clip.outUs * EditorViewModel.PEAKS_PER_SECOND / 1_000_000).toInt().coerceIn(from, peaks.size)
            if (to <= from) return@Canvas
            // Only the visible part, as with pictures.
            val left = -(center + (clip.startUs - model.playheadUs) * perUs)
            val a = (left / size.width).coerceIn(0f, 1f)
            val b = ((left + 2 * center) / size.width).coerceIn(0f, 1f)
            if (b <= a) return@Canvas
            // Bars keep their place while scrolling.
            val bar = 4.dp.toPx()
            val x0 = (a * size.width / bar).toInt() * bar
            val x1 = min(size.width, ((b * size.width / bar).toInt() + 1) * bar)
            val count = ((x1 - x0) / bar).toInt()
            val visible = FloatArray(count) { i ->
                val p0 = from + ((x0 + i * bar) / size.width * (to - from)).toInt()
                val p1 = max(p0 + 1, from + ((x0 + (i + 1) * bar) / size.width * (to - from)).toInt()).coerceAtMost(peaks.size)
                var peak = 0f
                for (p in p0 until p1) peak = max(peak, peaks[p])
                (peak * clip.volume).coerceAtMost(1f)
            }
            translate(left = x0) {
                visible.forEachIndexed { i, peak ->
                    val h = max(2.dp.toPx(), peak * size.height)
                    drawRoundRect(color, Offset(i * bar, (size.height - h) / 2), Size(2.5.dp.toPx(), h), CornerRadius(1.25.dp.toPx()))
                }
            }
        }
        Row(Modifier.padding(start = if (selected) 18.dp else 8.dp, top = 1.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            Icon(if (clip.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.Rounded.GraphicEq, null, Modifier.size(11.dp), tint = color)
            val name = if (clip.origin == AudioOrigin.EXTRACTED) "Audio de ${source.describe()}" else source.describe()
            Text(name, style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) {
            Box(Modifier.fillMaxSize().border(2.dp, Studio.Sound, shape))
            Handle(Studio.Sound, Alignment.CenterStart, "Recortar el inicio del sonido", ::now, perUs, model::endGesture) { original, movedUs ->
                model.updateAudio(clip.id, "trim-${clip.id}") {
                    val limit = original.lengthUs - EditorViewModel.MIN_SOUND_US
                    val moved = movedUs.coerceIn(-min(original.startUs, (original.inUs / original.speed).toLong()), max(0, limit))
                    it.copy(inUs = original.inUs + (moved * original.speed).toLong(), startUs = original.startUs + moved)
                }
            }
            Handle(Studio.Sound, Alignment.CenterEnd, "Recortar el final del sonido", ::now, perUs, model::endGesture) { original, movedUs ->
                model.updateAudio(clip.id, "trim-${clip.id}") {
                    val end = original.outUs + (movedUs * original.speed).toLong()
                    it.copy(outUs = end.coerceIn(original.inUs + (EditorViewModel.MIN_SOUND_US * original.speed).toLong(), max(original.outUs, source.durationUs)))
                }
            }
        }
    }
}

@Composable
private fun GraphicItem(model: EditorViewModel, layer: Layer, total: Long, perUs: Float, center: Float, project: () -> StickerProject) {
    val selected = model.selectedId == layer.id
    val shape = RoundedCornerShape(8.dp)
    fun now() = project().layers.firstOrNull { it.id == layer.id } ?: layer
    fun endOf(l: Layer) = min(l.endUs ?: total, total)
    val length = (endOf(layer) - layer.startUs).coerceAtLeast(0)
    Box(
        Modifier.at(model, layer.startUs, length, perUs, center).padding(horizontal = 1.dp).clip(shape).background(Studio.GraphicsDeep)
            .pointerInput(layer.id) { detectTapGestures { model.select(if (model.selectedId == layer.id) null else layer.id) } }
            .then(
                if (!selected) Modifier else Modifier.dragInTime(layer.id, perUs, ::now, model::endGesture) { original, movedUs ->
                    val size = endOf(original) - original.startUs
                    if (size < total) {
                        val start = snap(model, project(), layer.id, original.startUs + movedUs, size, perUs).coerceIn(0, total - size)
                        model.updateLayer(layer.id, "move-${layer.id}") { it.withTiming(start, if (start + size >= total) null else start + size) }
                    }
                },
            )
            .semantics { contentDescription = "Elemento ${layer.label()}" },
        Alignment.CenterStart,
    ) {
        Row(Modifier.padding(start = if (selected) 20.dp else 9.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Icon(layer.icon(), null, Modifier.size(14.dp), tint = Studio.Graphics)
            Text(layer.label(), style = MaterialTheme.typography.labelMedium, color = Studio.Graphics, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) {
            Box(Modifier.fillMaxSize().border(2.dp, Studio.Graphics, shape))
            Handle(Studio.Graphics, Alignment.CenterStart, "Cuándo aparece", ::now, perUs, model::endGesture) { original, movedUs ->
                model.updateLayer(layer.id, "trim-${layer.id}") {
                    it.withTiming((original.startUs + movedUs).coerceIn(0, max(0, endOf(original) - MIN_GRAPHIC_US)), original.endUs)
                }
            }
            Handle(Studio.Graphics, Alignment.CenterEnd, "Cuándo desaparece", ::now, perUs, model::endGesture) { original, movedUs ->
                model.updateLayer(layer.id, "trim-${layer.id}") {
                    val end = (endOf(original) + movedUs).coerceAtLeast(original.startUs + MIN_GRAPHIC_US)
                    it.withTiming(original.startUs, if (end >= total) null else end)
                }
            }
        }
    }
}

private const val MIN_GRAPHIC_US = 100_000L

/** Sticks to the start, to the cursor and to the limits of the other elements when close to them. */
private fun snap(model: EditorViewModel, project: StickerProject, id: String, startUs: Long, lengthUs: Long, perUs: Float): Long {
    val reach = (14 / perUs).toLong()
    val points = buildList {
        add(0L)
        add(model.playheadUs)
        var at = 0L
        for (clip in project.clips) {
            at += Timeline.lengthUs(clip)
            add(at)
        }
        for (sound in project.audio) if (sound.id != id) {
            add(sound.startUs)
            add(sound.endUs)
        }
    }
    val best = points.flatMap { listOf(it, it - lengthUs) }.minBy { abs(it - startUs) }
    return max(0, if (abs(best - startUs) < reach) best else startUs)
}

/** Moves the element with one finger once it is selected. */
@Composable
private fun <T> Modifier.dragInTime(id: String, perUs: Float, original: () -> T, onEnd: () -> Unit, onMove: (T, Long) -> Unit): Modifier {
    val scale by rememberUpdatedState(perUs)
    val move by rememberUpdatedState(onMove)
    val read by rememberUpdatedState(original)
    return pointerInput(id) {
        awaitEachGesture {
            val down = awaitFirstDown()
            var moved = 0f
            val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                change.consume()
                moved = over
            } ?: return@awaitEachGesture
            val from = read()
            move(from, (moved / scale).toLong())
            horizontalDrag(start.id) {
                moved += it.position.x - it.previousPosition.x
                it.consume()
                move(from, (moved / scale).toLong())
            }
            onEnd()
        }
    }
}

@Composable
private fun <T> BoxScope.Handle(
    color: Color, side: Alignment, description: String, original: () -> T, perUs: Float, onEnd: () -> Unit, onMove: (T, Long) -> Unit,
) {
    val scale by rememberUpdatedState(perUs)
    val move by rememberUpdatedState(onMove)
    val read by rememberUpdatedState(original)
    // The visible handle is thin, but the area that reacts to the finger is wider.
    Box(
        Modifier.align(side).width(HANDLE * 1.7f).fillMaxHeight().semantics { contentDescription = description }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val from = read()
                // Measured on the screen: the handle itself moves while it is dragged.
                var moved = 0f
                horizontalDrag(down.id) {
                    moved += it.position.x - it.previousPosition.x
                    it.consume()
                    move(from, (moved / scale).toLong())
                }
                onEnd()
            }
        },
        side,
    ) {
        Box(Modifier.width(HANDLE).fillMaxHeight().background(color), Alignment.Center) {
            Box(Modifier.width(2.dp).height(14.dp).background(Studio.Background.copy(alpha = 0.75f)))
        }
    }
}

fun Layer.icon(): ImageVector = when (this) {
    is TextLayer -> Icons.Rounded.TextFields
    is ImageLayer -> Icons.Rounded.Image
    is ShapeLayer -> Icons.Rounded.Category
    is DrawingLayer -> Icons.Rounded.Brush
}

fun Layer.label(): String = when (this) {
    is TextLayer -> text.replace('\n', ' ').ifBlank { "Texto" }
    is ImageLayer -> "Imagen"
    is ShapeLayer -> shape.label
    is DrawingLayer -> "Dibujo"
}

fun speedText(speed: Float) = String.format(Spanish, "%.2f", speed).trimEnd('0').trimEnd('.', ',') + "×"
