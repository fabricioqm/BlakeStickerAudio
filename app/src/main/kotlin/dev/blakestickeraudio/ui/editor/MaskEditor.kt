package dev.blakestickeraudio.ui.editor

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.blakestickeraudio.design.Hint
import dev.blakestickeraudio.design.ProgressOverlay
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.SwitchRow
import dev.blakestickeraudio.design.ToolButton
import dev.blakestickeraudio.design.ValueSlider
import dev.blakestickeraudio.design.checkerboard
import dev.blakestickeraudio.media.Mask
import dev.blakestickeraudio.media.Masks
import dev.blakestickeraudio.media.NoSubjectException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

private enum class MaskTool { WAND, ERASE, RESTORE }

/**
 * A picture and its transparency while it is being edited. Both are painted at the same time, so the result is seen
 * under the finger without composing the whole picture again.
 */
private class MaskCanvas(val picture: Bitmap, mask: Mask) {
    var alpha: Bitmap = Masks.toBitmap(mask).copy(Bitmap.Config.ALPHA_8, true)
        private set
    val shown: Bitmap = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
    private val history = ArrayDeque<Bitmap>()

    /** Changes with every edit, to draw again. */
    var version by mutableIntStateOf(0)
        private set
    val canUndo: Boolean get() = version >= 0 && history.isNotEmpty()

    init { compose() }

    fun remember() {
        history.addLast(alpha.copy(Bitmap.Config.ALPHA_8, true))
        while (history.size > 20) history.removeFirst()
    }

    fun undo() {
        alpha = history.removeLastOrNull() ?: return
        compose()
    }

    fun forget() { history.removeLastOrNull() }

    fun replace(mask: Mask) {
        alpha = Masks.toBitmap(mask).copy(Bitmap.Config.ALPHA_8, true)
        compose()
    }

    private fun compose() {
        Masks.compose(shown, picture, alpha)
        version++
    }

    fun paint(from: Offset, to: Offset, diameter: Float, erase: Boolean) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = diameter * 0.88f
            maskFilter = BlurMaskFilter((diameter * 0.06f).coerceAtLeast(0.5f), BlurMaskFilter.Blur.NORMAL)
        }
        // A zero-length line draws nothing on some devices.
        val x = if (from == to) to.x + 0.01f else to.x
        if (erase) {
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
            AndroidCanvas(alpha).drawLine(from.x, from.y, x, to.y, paint)
            AndroidCanvas(shown).drawLine(from.x, from.y, x, to.y, paint)
        } else {
            AndroidCanvas(alpha).drawLine(from.x, from.y, x, to.y, paint)
            paint.shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            AndroidCanvas(shown).drawLine(from.x, from.y, x, to.y, paint)
        }
        version++
    }

    fun mask(): Mask = Masks.fromBitmap(alpha)
}

/** Removes the background of a still picture: automatically, by color or by hand. */
@Composable
fun MaskEditor(model: EditorViewModel, id: String, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var canvas by remember { mutableStateOf<MaskCanvas?>(null) }
    var tool by remember { mutableStateOf(MaskTool.ERASE) }
    var brush by remember { mutableFloatStateOf(46f) }
    var tolerance by remember { mutableFloatStateOf(0.2f) }
    var everywhere by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var finger by remember { mutableStateOf<Offset?>(null) }

    fun automatic() {
        val target = canvas ?: return
        scope.launch {
            working = true
            notice = null
            try {
                val found = model.findSubject(target.picture)
                target.remember()
                target.replace(found)
            } catch (e: NoSubjectException) {
                notice = "No se distingue un elemento principal. Prueba con la varita o el borrador."
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                notice = "No se pudo analizar la imagen"
            } finally {
                working = false
            }
        }
    }

    LaunchedEffect(id) {
        val opened = runCatching { model.openMask(id) }.getOrNull()
        if (opened == null) {
            model.messages.tryEmit("No se pudo abrir la imagen")
            onClose()
            return@LaunchedEffect
        }
        val (picture, mask) = opened
        canvas = MaskCanvas(picture, mask)
        // The first time, the automatic result is what almost everyone wants.
        if (mask.alpha.all { it.toInt() == -1 }) automatic()
    }

    val current = canvas
    FullScreenTool(
        "Quitar fondo", "Con dos dedos acercas la imagen", onClose,
        onDone = {
            val mask = current!!.mask()
            model.saveMask(id, if (mask.alpha.all { it.toInt() == -1 }) null else mask)
            onClose()
        },
        canFinish = current != null && !working,
        controls = {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                ToolButton(Icons.Rounded.AutoAwesome, "Auto", ::automatic, Modifier.weight(1f), tint = Studio.VioletBright)
                ToolButton(Icons.Rounded.AutoFixHigh, "Varita", { tool = MaskTool.WAND }, Modifier.weight(1f), selected = tool == MaskTool.WAND)
                ToolButton(EraserIcon, "Borrar", { tool = MaskTool.ERASE }, Modifier.weight(1f), selected = tool == MaskTool.ERASE)
                ToolButton(Icons.Rounded.Healing, "Recuperar", { tool = MaskTool.RESTORE }, Modifier.weight(1f), selected = tool == MaskTool.RESTORE)
                ToolButton(Icons.AutoMirrored.Rounded.Undo, "Deshacer", { current?.undo() }, Modifier.weight(1f), enabled = current?.canUndo == true)
                ToolButton(Icons.Rounded.RestartAlt, "Todo", {
                    current?.let {
                        it.remember()
                        it.replace(Mask(it.picture.width, it.picture.height, ByteArray(it.picture.width * it.picture.height) { -1 }))
                    }
                }, Modifier.weight(1f))
            }
            if (tool == MaskTool.WAND) {
                ValueSlider("Tolerancia", tolerance, 0.02f..0.8f, { tolerance = it }, text = "${(tolerance * 100).toInt()} %")
                SwitchRow("Ese color en toda la imagen", everywhere, { everywhere = it })
            } else {
                ValueSlider("Tamaño del pincel", brush, 8f..140f, { brush = it })
            }
            notice?.let { Hint(it, color = Studio.Graphics) }
        },
    ) {
        if (current == null) {
            CircularProgressIndicator(color = Studio.VioletBright)
        } else {
            Canvas(
                Modifier.fillMaxSize().clipToBounds().checkerboard(12.dp).semantics { contentDescription = "Imagen, dibuja para borrar o recuperar" }.pointerInput(current) {
                    edit(
                        toPicture = { at -> toPicture(at, current.picture, zoom, pan) },
                        onZoom = { center, by, move ->
                            val next = (zoom * by).coerceIn(1f, 10f)
                            val middle = Offset(size.width / 2f, size.height / 2f)
                            // Keeps under the fingers what was under them.
                            pan = if (next == 1f) Offset.Zero else (pan + middle - center) * (next / zoom) + center - middle + move
                            zoom = next
                        },
                        onStart = {
                            notice = null
                            current.remember()
                        },
                        onCancel = { current.undo() },
                        onStroke = { from, to, scale -> if (tool != MaskTool.WAND) current.paint(from, to, brush.dp.toPx() / scale, tool == MaskTool.ERASE) },
                        onFinger = { finger = if (tool == MaskTool.WAND) null else it },
                        onTap = { at ->
                            if (tool == MaskTool.WAND && !working) {
                                scope.launch {
                                    working = true
                                    val result = withContext(Dispatchers.Default) {
                                        Masks.removeColor(current.picture, current.mask(), at.x.toInt(), at.y.toInt(), tolerance, everywhere)
                                    }
                                    current.replace(result)
                                    working = false
                                }
                            }
                        },
                    )
                },
            ) {
                current.version
                val fit = fitScale(size.width, size.height, current.picture) * zoom
                withTransform({
                    translate(size.width / 2 + pan.x - current.picture.width * fit / 2, size.height / 2 + pan.y - current.picture.height * fit / 2)
                    scale(fit, fit, Offset.Zero)
                }) { drawImage(current.shown.asImageBitmap()) }
                finger?.let {
                    drawCircle(Color.Black.copy(alpha = 0.5f), brush.dp.toPx() / 2, it, style = Stroke(3.dp.toPx()))
                    drawCircle(Color.White, brush.dp.toPx() / 2, it, style = Stroke(1.5.dp.toPx()))
                }
            }
            if (working) ProgressOverlay("Quitando el fondo", -1f, Modifier.fillMaxSize())
        }
    }
}

private fun fitScale(width: Float, height: Float, picture: Bitmap) = min(width / picture.width, height / picture.height) * 0.94f

/** Point of the picture under the finger, and how many screen pixels each of its pixels takes. */
private fun PointerInputScope.toPicture(at: Offset, picture: Bitmap, zoom: Float, pan: Offset): Pair<Offset, Float> {
    val scale = fitScale(size.width.toFloat(), size.height.toFloat(), picture) * zoom
    return Offset(
        (at.x - size.width / 2f - pan.x) / scale + picture.width / 2f,
        (at.y - size.height / 2f - pan.y) / scale + picture.height / 2f,
    ) to scale
}

/** One finger paints; two move and zoom. A stroke that turns into a pinch is discarded. */
private suspend fun PointerInputScope.edit(
    toPicture: (Offset) -> Pair<Offset, Float>, onZoom: (Offset, Float, Offset) -> Unit, onStart: () -> Unit, onCancel: () -> Unit,
    onStroke: (Offset, Offset, Float) -> Unit, onFinger: (Offset?) -> Unit, onTap: (Offset) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown()
    onStart()
    var last = down.position
    var pinching = false
    val (first, scale) = toPicture(down.position)
    onFinger(down.position)
    onStroke(first, first, scale)
    while (true) {
        val event = awaitPointerEvent()
        val pressed = event.changes.filter { it.pressed }
        if (pressed.isEmpty()) break
        if (pressed.size > 1) {
            if (!pinching) {
                pinching = true
                onFinger(null)
                onCancel()
            }
            val center = event.calculateCentroid(useCurrent = false)
            if (center != Offset.Unspecified) onZoom(center, event.calculateZoom(), event.calculatePan())
        } else if (!pinching) {
            val change = pressed.first()
            for (old in change.historical) {
                onStroke(toPicture(last).first, toPicture(old.position).first, toPicture(last).second)
                last = old.position
            }
            onStroke(toPicture(last).first, toPicture(change.position).first, toPicture(last).second)
            last = change.position
            onFinger(last)
        }
        event.changes.forEach { it.consume() }
    }
    onFinger(null)
    if (!pinching) onTap(toPicture(last).first)
}
