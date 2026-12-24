package dev.blakestickeraudio.ui.editor

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.blakestickeraudio.data.GalleryKind
import dev.blakestickeraudio.design.ChoiceRow
import dev.blakestickeraudio.design.MainButton
import dev.blakestickeraudio.design.SoftButton
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.TopBar
import dev.blakestickeraudio.design.checkerboard
import dev.blakestickeraudio.model.CropShape
import dev.blakestickeraudio.model.CropSpec
import dev.blakestickeraudio.model.ImageLayer
import dev.blakestickeraudio.model.MediaSource
import dev.blakestickeraudio.model.TimeRange
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.VisualClip
import dev.blakestickeraudio.ui.count
import dev.blakestickeraudio.ui.importer.Choice
import dev.blakestickeraudio.ui.importer.SegmentPicker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Tools that need the whole screen to work comfortably. */
@Composable
fun FullEditorHost(model: EditorViewModel, editor: FullEditor) {
    val project = model.project ?: return
    val close = { model.fullEditor = null }
    BackHandler(onBack = close)
    when (editor) {
        is FullEditor.Crop -> {
            val clip = project.clips.firstOrNull { it.id == editor.id }
            val crop = clip?.crop ?: (project.layers.firstOrNull { it.id == editor.id } as? ImageLayer)?.crop
            if (crop != null) {
                CropEditor(model, editor.id, crop, close) {
                    model.setCrop(editor.id, it)
                    close()
                }
            }
        }
        is FullEditor.Background -> MaskEditor(model, editor.id, close)
        is FullEditor.Frames -> {
            val clip = project.clips.firstOrNull { it.id == editor.clipId }
            val source = clip?.let { project.source(it.sourceId) }
            if (clip != null && source != null) {
                FramesEditor(model, clip, source, close) {
                    model.setCuts(clip.id, it)
                    close()
                }
            }
        }
        is FullEditor.Segment -> {
            val clip = project.clips.firstOrNull { it.id == editor.clipId }
            val source = clip?.let { project.source(it.sourceId) }
            if (clip != null && source != null) {
                SegmentPicker(
                    Choice(Uri.fromFile(model.workspace.sourceFile(source)), source.displayName, GalleryKind.VIDEO, source.durationUs / 1000), close,
                    { from, to ->
                        close()
                        model.changeSegment(clip.id, from, to)
                    },
                    clip.windowInUs, clip.windowOutUs,
                )
            }
        }
    }
}

@Composable
internal fun FullScreenTool(title: String, subtitle: String?, onCancel: () -> Unit, onDone: () -> Unit, canFinish: Boolean = true, controls: @Composable ColumnScope.() -> Unit, content: @Composable () -> Unit) {
    // The empty click stops touches from reaching the editor behind.
    Column(Modifier.fillMaxSize().background(Studio.Background).clickable(enabled = false) {}) {
        TopBar(title, subtitle = subtitle, onBack = onCancel) { MainButton("Listo", onDone, Modifier.padding(end = 4.dp), enabled = canFinish, compact = true) }
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { content() }
        Column(Modifier.fillMaxWidth().background(Studio.Surface).navigationBarsPadding().padding(Studio.Edge), verticalArrangement = Arrangement.spacedBy(12.dp), content = controls)
    }
}

// ---- Crop ------------------------------------------------------------------------------------------------------------

private enum class CropRatio(val label: String, val value: Float?) { FREE("Libre", null), SQUARE("1:1", 1f), PORTRAIT("4:5", 0.8f), STORY("9:16", 9f / 16), WIDE("16:9", 16f / 9) }

private val CropShape.label get() = when (this) {
    CropShape.RECTANGLE -> "Rectángulo"
    CropShape.ROUNDED -> "Redondeado"
    CropShape.CIRCLE -> "Círculo"
}

@Composable
private fun CropEditor(model: EditorViewModel, id: String, initial: CropSpec, onCancel: () -> Unit, onDone: (CropSpec) -> Unit) {
    val picture by produceState<ImageBitmap?>(null, id) { value = model.sourcePicture(id)?.asImageBitmap() }
    var crop by remember { mutableStateOf(initial) }
    var ratio by remember { mutableStateOf(CropRatio.FREE) }
    val image = picture
    val pictureRatio = image?.let { it.width.toFloat() / it.height } ?: 1f

    fun applyRatio(new: CropRatio) {
        ratio = new
        val wanted = (new.value ?: return) / pictureRatio
        // Largest area with those proportions around the current center.
        val width = min(1f, wanted)
        val height = width / wanted
        val left = ((crop.left + crop.right) / 2 - width / 2).coerceIn(0f, 1 - width)
        val top = ((crop.top + crop.bottom) / 2 - height / 2).coerceIn(0f, 1 - height)
        crop = crop.copy(left = left, top = top, right = left + width, bottom = top + height)
    }

    FullScreenTool(
        "Recortar", "La imagen original no cambia", onCancel, { onDone(crop) }, image != null,
        controls = {
            ChoiceRow(CropRatio.entries, ratio, { it.label }, ::applyRatio)
            ChoiceRow(CropShape.entries, crop.shape, { it.label }, { crop = crop.copy(shape = it) })
            SoftButton("Imagen completa", {
                ratio = CropRatio.FREE
                crop = CropSpec.FULL
            }, enabled = !crop.isFull, compact = true)
        },
    ) {
        if (image == null) {
            CircularProgressIndicator(color = Studio.VioletBright)
        } else {
            val current by rememberUpdatedState(crop)
            val locked by rememberUpdatedState(ratio.value?.let { it / pictureRatio })
            BoxWithConstraints(Modifier.fillMaxSize().padding(26.dp), Alignment.Center) {
                val width = min(maxWidth.value, maxHeight.value * pictureRatio).dp
                Canvas(
                    // The touch area is larger than the picture so the corners at its edge can be grabbed.
                    Modifier.size(width, width / pictureRatio).semantics { contentDescription = "Zona que se conserva, arrastra sus bordes" }.pointerInput(image) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val start = current
                            val reach = 30.dp.toPx()
                            fun near(a: Float, b: Float) = abs(a - b) < reach
                            val x = down.position.x
                            val y = down.position.y
                            val insideX = x > start.left * size.width - reach && x < start.right * size.width + reach
                            val insideY = y > start.top * size.height - reach && y < start.bottom * size.height + reach
                            val left = insideY && near(x, start.left * size.width)
                            val right = insideY && near(x, start.right * size.width) && !left
                            val top = insideX && near(y, start.top * size.height)
                            val bottom = insideX && near(y, start.bottom * size.height) && !top
                            val move = !left && !right && !top && !bottom
                            if (move && !(insideX && insideY)) return@awaitEachGesture
                            drag(down.id) { change ->
                                change.consume()
                                val dx = (change.position.x - x) / size.width
                                val dy = (change.position.y - y) / size.height
                                crop = if (move) {
                                    val mx = dx.coerceIn(-start.left, 1 - start.right)
                                    val my = dy.coerceIn(-start.top, 1 - start.bottom)
                                    start.copy(left = start.left + mx, right = start.right + mx, top = start.top + my, bottom = start.bottom + my)
                                } else {
                                    resize(start, dx, dy, left, top, right, bottom, locked)
                                }
                            }
                        }
                    },
                ) {
                    drawImage(image, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
                    val area = Rect(crop.left * size.width, crop.top * size.height, crop.right * size.width, crop.bottom * size.height)
                    val shape = Path().apply {
                        when (crop.shape) {
                            CropShape.RECTANGLE -> addRect(area)
                            CropShape.ROUNDED -> addRoundRect(RoundRect(area, CornerRadius(min(area.width, area.height) * 0.16f)))
                            CropShape.CIRCLE -> addOval(area)
                        }
                    }
                    val outside = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(Offset.Zero, size))
                        addPath(shape)
                    }
                    drawPath(outside, Studio.Background.copy(alpha = 0.72f))
                    for (i in 1..2) {
                        val gx = area.left + area.width * i / 3
                        val gy = area.top + area.height * i / 3
                        drawLine(Color.White.copy(alpha = 0.35f), Offset(gx, area.top), Offset(gx, area.bottom), 1.dp.toPx())
                        drawLine(Color.White.copy(alpha = 0.35f), Offset(area.left, gy), Offset(area.right, gy), 1.dp.toPx())
                    }
                    drawRect(Color.White, area.topLeft, area.size, style = Stroke(1.5.dp.toPx()))
                    if (crop.shape != CropShape.RECTANGLE) drawPath(shape, Studio.VioletBright, style = Stroke(2.dp.toPx()))
                    val arm = 20.dp.toPx()
                    val thick = 4.dp.toPx()
                    for (cx in listOf(area.left, area.right)) for (cy in listOf(area.top, area.bottom)) {
                        val sx = if (cx == area.left) 1 else -1
                        val sy = if (cy == area.top) 1 else -1
                        drawLine(Studio.VioletBright, Offset(cx - sx * thick / 2, cy), Offset(cx + sx * arm, cy), thick)
                        drawLine(Studio.VioletBright, Offset(cx, cy - sy * thick / 2), Offset(cx, cy + sy * arm), thick)
                    }
                }
            }
        }
    }
}

private const val MIN_CROP = 0.05f

/** Moves the grabbed sides. With [ratio] (width / height, in fractions of the picture) the proportions are kept. */
private fun resize(start: CropSpec, dx: Float, dy: Float, left: Boolean, top: Boolean, right: Boolean, bottom: Boolean, ratio: Float?): CropSpec {
    var l = if (left) (start.left + dx).coerceIn(0f, start.right - MIN_CROP) else start.left
    var r = if (right) (start.right + dx).coerceIn(start.left + MIN_CROP, 1f) else start.right
    var t = if (top) (start.top + dy).coerceIn(0f, start.bottom - MIN_CROP) else start.top
    var b = if (bottom) (start.bottom + dy).coerceIn(start.top + MIN_CROP, 1f) else start.bottom
    if (ratio == null) return start.copy(left = l, top = t, right = r, bottom = b)
    // The side opposite to the finger stays still.
    val roomX = if (left) start.right else 1 - start.left
    val roomY = if (top) start.bottom else 1 - start.top
    var width = if (left || right) r - l else (b - t) * ratio
    width = width.coerceIn(MIN_CROP, min(roomX, roomY * ratio).coerceAtLeast(MIN_CROP))
    val height = width / ratio
    if (left) l = start.right - width else r = start.left + width
    if (top) t = start.bottom - height else b = start.top + height
    l = l.coerceAtLeast(0f)
    t = t.coerceAtLeast(0f)
    r = r.coerceAtMost(1f)
    b = b.coerceAtMost(1f)
    return start.copy(left = l, top = t, right = r, bottom = b)
}

// ---- Frames ----------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
private fun FramesEditor(model: EditorViewModel, clip: VisualClip, source: MediaSource, onCancel: () -> Unit, onDone: (List<TimeRange>) -> Unit) {
    val store = remember { model.openFrames(clip, source) }
    DisposableEffect(store) { onDispose { store?.close() } }
    val reading: CoroutineDispatcher = remember { Dispatchers.IO.limitedParallelism(1) }
    var cuts by remember { mutableStateOf(clip.cuts) }
    if (store == null) {
        LaunchedEffect(Unit) { onCancel() }
        return
    }
    // Only the frames between the trimmed ends of this clip.
    val frames = remember { (0 until store.count).filter { store.timesUs[it] >= clip.inUs && store.timesUs[it] < clip.outUs }.ifEmpty { listOf(store.indexAt(clip.inUs)) } }
    fun range(index: Int) = store.rangeOf(index).let { TimeRange(max(it.startUs, clip.inUs), min(it.endUs, clip.outUs)) }
    val kept = frames.count { !Timeline.isCut(cuts, range(it).startUs) }

    FullScreenTool(
        "Fotogramas", "$kept de ${count(frames.size, "fotograma", "fotogramas")}", onCancel, { onDone(cuts) }, kept > 0,
        controls = {
            Text("Toca un fotograma para quitarlo o recuperarlo.", style = MaterialTheme.typography.bodySmall, color = Studio.TextSoft)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftButton("Quitar 1 de cada 2", {
                    var new = cuts
                    frames.filter { !Timeline.isCut(cuts, range(it).startUs) }.forEachIndexed { i, index -> if (i % 2 == 1) new = Timeline.addCut(new, range(index)) }
                    cuts = new
                }, enabled = kept > 1, compact = true)
                SoftButton("Recuperar todos", { cuts = emptyList() }, enabled = cuts.isNotEmpty(), compact = true)
            }
        },
    ) {
        LazyVerticalGrid(GridCells.Fixed(4), Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(frames.size, { frames[it] }) { position ->
                val index = frames[position]
                val removed = Timeline.isCut(cuts, range(index).startUs)
                val picture by produceState<ImageBitmap?>(null, index) { value = withContext(reading) { runCatching { store.bitmap(index, 2)?.asImageBitmap() }.getOrNull() } }
                Box(
                    Modifier.aspectRatio(1f).clip(MaterialTheme.shapes.small).checkerboard(6.dp)
                        .then(if (removed) Modifier else Modifier.border(1.dp, Studio.Line, MaterialTheme.shapes.small))
                        .clickable { cuts = if (removed) Timeline.removeCut(cuts, range(index)) else Timeline.addCut(cuts, range(index)) }
                        .semantics { contentDescription = "Fotograma ${position + 1}" + if (removed) ", quitado" else "" },
                    Alignment.Center,
                ) {
                    picture?.let { image ->
                        Canvas(Modifier.fillMaxSize()) {
                            val scale = min(size.width / image.width, size.height / image.height)
                            val drawn = Size(image.width * scale, image.height * scale)
                            drawImage(
                                image, dstOffset = IntOffset(((size.width - drawn.width) / 2).toInt(), ((size.height - drawn.height) / 2).toInt()),
                                dstSize = IntSize(drawn.width.toInt(), drawn.height.toInt()), alpha = if (removed) 0.2f else 1f,
                            )
                        }
                    }
                    if (removed) Icon(Icons.Rounded.VisibilityOff, null, Modifier.size(24.dp), tint = Studio.TextSoft)
                    Text("${position + 1}", Modifier.align(Alignment.BottomStart).padding(5.dp), style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
            }
        }
    }
}
