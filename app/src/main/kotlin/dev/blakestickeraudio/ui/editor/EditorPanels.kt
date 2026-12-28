package dev.blakestickeraudio.ui.editor

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.blakestickeraudio.data.newId
import dev.blakestickeraudio.design.ChoiceRow
import dev.blakestickeraudio.design.Hint
import dev.blakestickeraudio.design.RoundAction
import dev.blakestickeraudio.design.SoftButton
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.SwitchRow
import dev.blakestickeraudio.design.ToolButton
import dev.blakestickeraudio.design.ValueSlider
import dev.blakestickeraudio.design.Waveform
import dev.blakestickeraudio.media.Layout
import dev.blakestickeraudio.media.Shapes
import dev.blakestickeraudio.media.StickerFonts
import dev.blakestickeraudio.model.CanvasAspect
import dev.blakestickeraudio.model.ColorAdjust
import dev.blakestickeraudio.model.DrawingLayer
import dev.blakestickeraudio.model.FadeSide
import dev.blakestickeraudio.model.FadeSpec
import dev.blakestickeraudio.model.ImageLayer
import dev.blakestickeraudio.model.LoopMode
import dev.blakestickeraudio.model.Motion
import dev.blakestickeraudio.model.ShapeKind
import dev.blakestickeraudio.model.ShapeLayer
import dev.blakestickeraudio.model.SourceKind
import dev.blakestickeraudio.model.StickerFont
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.TextLayer
import dev.blakestickeraudio.model.Transform
import dev.blakestickeraudio.model.WhatsAppRules
import dev.blakestickeraudio.model.clipOf
import dev.blakestickeraudio.model.withMotion
import dev.blakestickeraudio.model.withOpacity
import dev.blakestickeraudio.model.withOutline
import dev.blakestickeraudio.ui.Spanish
import dev.blakestickeraudio.ui.frameRates
import dev.blakestickeraudio.ui.preciseTime
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

val ShapeKind.label: String
    get() = when (this) {
        ShapeKind.HEART -> "Corazón"
        ShapeKind.STAR -> "Estrella"
        ShapeKind.BUBBLE -> "Globo"
        ShapeKind.CIRCLE -> "Círculo"
        ShapeKind.SQUARE -> "Cuadrado"
        ShapeKind.ARROW -> "Flecha"
        ShapeKind.BURST -> "Explosión"
        ShapeKind.LIGHTNING -> "Rayo"
    }

private val Motion.label: String
    get() = when (this) {
        Motion.NONE -> "Quieto"
        Motion.PULSE -> "Latido"
        Motion.SHAKE -> "Temblor"
        Motion.BOUNCE -> "Rebote"
        Motion.FLOAT -> "Flotar"
        Motion.SWING -> "Balanceo"
        Motion.SPIN -> "Giro"
        Motion.BLINK -> "Parpadeo"
    }

private val StickerFont.label: String
    get() = when (this) {
        StickerFont.FIGTREE -> "Clásica"
        StickerFont.ANTON -> "Impacto"
        StickerFont.BANGERS -> "Cómic"
        StickerFont.FREDOKA -> "Redonda"
        StickerFont.PACIFICO -> "Pincel"
        StickerFont.BEBAS -> "Cartel"
    }

private val EditorPanel.title: String
    get() = when (this) {
        EditorPanel.STYLE -> "Estilo"
        EditorPanel.SHAPES -> "Elementos"
        EditorPanel.DRAW -> "Dibujar"
        EditorPanel.OUTLINE -> "Borde de sticker"
        EditorPanel.CANVAS -> "Lienzo"
        EditorPanel.ANIMATION -> "Bucle y fotogramas"
        EditorPanel.POSITION -> "Posición"
        EditorPanel.SPEED -> "Velocidad"
        EditorPanel.VOLUME -> "Volumen"
        EditorPanel.COLOR -> "Ajustes de imagen"
        EditorPanel.FADE -> "Desvanecer"
        EditorPanel.MOTION -> "Movimiento"
        EditorPanel.DURATION -> "Duración"
        EditorPanel.RECORD -> "Grabar"
    }

/** Settings below the canvas, which stays in sight so every change is seen as it happens. */
@Composable
fun PanelHost(model: EditorViewModel, panel: EditorPanel, drawing: DrawingState?) {
    val project = model.project ?: return
    val chosen = model.selection
    Column(Modifier.fillMaxWidth().background(Studio.Surface).navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = if (panel == EditorPanel.DRAW) 6.dp else Studio.Edge, end = 6.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (panel == EditorPanel.DRAW) RoundAction(Icons.Rounded.Close, "Descartar el dibujo", { model.panel = null })
            Text(panel.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (panel == EditorPanel.DRAW && drawing != null) {
                RoundAction(Icons.AutoMirrored.Rounded.Undo, "Quitar el último trazo", { drawing.strokes.removeLastOrNull() }, enabled = drawing.strokes.isNotEmpty())
            }
            RoundAction(Icons.Rounded.Check, "Listo", {
                if (panel == EditorPanel.DRAW && drawing != null) model.addDrawing(drawing)
                if (panel == EditorPanel.RECORD) model.stopRecording(keep = true)
                model.panel = null
            }, tint = Studio.VioletBright)
        }
        Column(
            Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(horizontal = Studio.Edge).padding(top = 4.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (panel) {
                EditorPanel.STYLE -> when (val layer = (chosen as? Selection.Element)?.layer) {
                    is TextLayer -> TextStyle(model, layer)
                    is ShapeLayer -> ShapeStyle(model, layer)
                    is DrawingLayer -> ColorRow(layer.strokes.firstOrNull { !it.eraser }?.color, { color ->
                        if (color != null) model.updateLayer(layer.id) { (it as DrawingLayer).copy(strokes = it.strokes.map { stroke -> stroke.copy(color = color) }) }
                    })
                    else -> Unit
                }
                EditorPanel.SHAPES -> ShapeGrid(model)
                EditorPanel.DRAW -> drawing?.let { DrawTools(it) }
                EditorPanel.OUTLINE -> OutlineSettings(model, project)
                EditorPanel.CANVAS -> CanvasSettings(model, project)
                EditorPanel.ANIMATION -> AnimationSettings(model, project)
                EditorPanel.POSITION -> PositionSettings(model, project, chosen)
                EditorPanel.SPEED -> SpeedSettings(model, project, chosen)
                EditorPanel.VOLUME -> (chosen as? Selection.Sound)?.let { VolumeSettings(model, it) }
                EditorPanel.COLOR -> (chosen as? Selection.Clip)?.let { ColorSettings(model, it) }
                EditorPanel.FADE -> when (chosen) {
                    is Selection.Clip -> FadeSettings(model, chosen.clip.id, chosen.clip.fade)
                    is Selection.Element -> (chosen.layer as? ImageLayer)?.let { FadeSettings(model, it.id, it.fade) }
                    else -> Unit
                }
                EditorPanel.MOTION -> (chosen as? Selection.Element)?.let { element ->
                    ChoiceRow(Motion.entries, element.layer.motion, { it.label }, { motion -> model.updateLayer(element.layer.id) { it.withMotion(motion) } })
                    Hint("Pulsa reproducir para verlo. El movimiento encaja con la duración para que el bucle no dé saltos.")
                }
                EditorPanel.DURATION -> (chosen as? Selection.Clip)?.let { DurationSettings(model, project, it) }
                EditorPanel.RECORD -> Recorder(model)
            }
        }
    }
}

private fun speedText(speed: Float) = String.format(Spanish, "%.2f", speed).trimEnd('0').trimEnd('.', ',') + "×"

private fun percent(value: Float) = "${(value * 100).roundToInt()} %"

// ---- Text and graphics -----------------------------------------------------------------------------------------------

private enum class TextTab(val label: String) { FONT("Letra"), COLOR("Color"), STROKE("Contorno"), BOX("Fondo") }

@Composable
private fun TextStyle(model: EditorViewModel, layer: TextLayer) {
    val context = LocalContext.current
    var tab by remember { mutableStateOf(TextTab.FONT) }
    // The example text starts selected, so typing replaces it.
    var value by remember(layer.id) { mutableStateOf(TextFieldValue(layer.text, if (layer.text == "Texto") TextRange(0, layer.text.length) else TextRange(layer.text.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(layer.id) { if (layer.text == "Texto") focus.requestFocus() }
    LaunchedEffect(layer.text) { if (layer.text != value.text && value.text.isNotEmpty()) value = TextFieldValue(layer.text, TextRange(layer.text.length)) }
    fun change(key: String?, edit: (TextLayer) -> TextLayer) = model.updateLayer(layer.id, key) { edit(it as TextLayer) }

    OutlinedTextField(
        value,
        { new ->
            if (new.text.length <= 200) {
                value = new
                if (new.text.isNotEmpty()) change("text-${layer.id}") { it.copy(text = new.text) }
            }
        },
        Modifier.fillMaxWidth().focusRequester(focus), label = { Text("Texto") }, maxLines = 3, shape = MaterialTheme.shapes.medium,
    )
    ChoiceRow(TextTab.entries, tab, { it.label }, { tab = it })
    when (tab) {
        TextTab.FONT -> {
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                for (font in StickerFont.entries) {
                    val active = font == layer.font
                    Box(
                        Modifier.clip(MaterialTheme.shapes.small).background(if (active) Studio.Violet else Studio.SurfaceHigh).clickable { change(null) { it.copy(font = font) } }
                            .heightIn(min = 46.dp).padding(horizontal = 16.dp),
                        Alignment.Center,
                    ) {
                        Text(font.label, fontFamily = remember(font) { FontFamily(StickerFonts.typeface(context, font)) }, fontSize = 19.sp, color = if (active) Color.White else Studio.Text)
                    }
                }
            }
            ValueSlider("Tamaño", layer.size, 24f..200f, { size -> change("size") { it.copy(size = size) } }, onDone = model::endGesture)
        }
        TextTab.COLOR -> {
            ColorRow(layer.color, { color -> if (color != null) change(null) { it.copy(color = color) } })
            ValueSlider("Opacidad", layer.opacity, 0.1f..1f, { opacity -> change("opacity") { it.copy(opacity = opacity) } }, text = percent(layer.opacity), onDone = model::endGesture)
        }
        TextTab.STROKE -> {
            ColorRow(layer.strokeColor, { color -> if (color != null) change(null) { it.copy(strokeColor = color, strokeWidth = if (it.strokeWidth == 0f) 8f else it.strokeWidth) } })
            ValueSlider("Grosor", layer.strokeWidth, 0f..24f, { width -> change("stroke") { it.copy(strokeWidth = width) } }, onDone = model::endGesture)
        }
        TextTab.BOX -> ColorRow(layer.boxColor, { color -> change(null) { it.copy(boxColor = color) } }, allowNone = true)
    }
}

@Composable
private fun ShapeStyle(model: EditorViewModel, layer: ShapeLayer) {
    fun change(key: String?, edit: (ShapeLayer) -> ShapeLayer) = model.updateLayer(layer.id, key) { edit(it as ShapeLayer) }
    Text("Relleno", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
    ColorRow(layer.color, { color -> if (color != null) change(null) { it.copy(color = color) } })
    Text("Contorno", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
    ColorRow(layer.strokeColor, { color -> if (color != null) change(null) { it.copy(strokeColor = color, strokeWidth = if (it.strokeWidth == 0f) 8f else it.strokeWidth) } })
    ValueSlider("Grosor del contorno", layer.strokeWidth, 0f..30f, { width -> change("stroke") { it.copy(strokeWidth = width) } }, onDone = model::endGesture)
}

@Composable
private fun ShapeGrid(model: EditorViewModel) {
    for (row in ShapeKind.entries.chunked(4)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            for (kind in row) {
                Box(
                    Modifier.weight(1f).aspectRatio(1.15f).clip(MaterialTheme.shapes.medium).background(Studio.SurfaceHigh).clickable {
                        model.addLayer(ShapeLayer(newId(), kind))
                        model.panel = EditorPanel.STYLE
                    }.semantics { contentDescription = kind.label },
                    Alignment.Center,
                ) {
                    Canvas(Modifier.size(42.dp)) {
                        val path = Shapes.path(kind, size.minDimension).asComposePath()
                        translate(size.width / 2, size.height / 2) { drawPath(path, Studio.Graphics) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawTools(drawing: DrawingState) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        ChoiceRow(listOf(false, true), drawing.erasing, { if (it) "Borrador" else "Pincel" }, { drawing.erasing = it })
    }
    if (!drawing.erasing) ColorRow(drawing.color, { if (it != null) drawing.color = it })
    ValueSlider("Grosor", drawing.width, 3f..70f, { drawing.width = it })
}

/** The strokes become one more element, centered on what was drawn so it can be moved and turned naturally. */
private fun EditorViewModel.addDrawing(drawing: DrawingState) {
    val project = project ?: return
    val visible = drawing.strokes.filter { !it.eraser }
    if (visible.isEmpty()) return
    var left = Float.MAX_VALUE
    var top = Float.MAX_VALUE
    var right = -Float.MAX_VALUE
    var bottom = -Float.MAX_VALUE
    for (stroke in visible) for (i in stroke.points.indices step 2) {
        left = min(left, stroke.points[i])
        right = max(right, stroke.points[i])
        top = min(top, stroke.points[i + 1])
        bottom = max(bottom, stroke.points[i + 1])
    }
    val x = (left + right) / 2
    val y = (top + bottom) / 2
    val strokes = drawing.strokes.map { stroke -> stroke.copy(points = stroke.points.mapIndexed { i, value -> value - if (i % 2 == 0) x else y }) }
    addLayer(DrawingLayer(newId(), strokes, Transform(cx = x / project.canvas.width, cy = y / project.canvas.height)))
}

// ---- Whole sticker ---------------------------------------------------------------------------------------------------

@Composable
private fun OutlineSettings(model: EditorViewModel, project: StickerProject) {
    val outline = project.outline
    SwitchRow("Contorno alrededor del sticker", outline.enabled, { on -> model.edit { it.withOutline(it.outline.copy(enabled = on)) } }, detail = "Sigue la forma de todo lo que no es transparente")
    if (outline.enabled) {
        ValueSlider("Grosor", outline.width, 2f..40f, { width -> model.edit("outline") { it.withOutline(it.outline.copy(width = width)) } }, onDone = model::endGesture)
        ColorRow(outline.color, { color -> if (color != null) model.edit { it.copy(outline = it.outline.copy(color = color)) } })
    }
}

@Composable
private fun CanvasSettings(model: EditorViewModel, project: StickerProject) {
    Text("Formato", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
    ChoiceRow(CanvasAspect.entries, project.canvas.aspect, { it.label }, { aspect -> model.edit { it.copy(canvas = it.canvas.copy(aspect = aspect)) } })
    if (project.canvas.aspect != CanvasAspect.SQUARE) Hint("Los stickers son cuadrados: los lados que sobren quedarán transparentes. El video sí conserva este formato.")
    Text("Color de fondo", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
    ColorRow(project.canvas.background, { color -> model.edit { it.copy(canvas = it.canvas.copy(background = color)) } }, allowNone = true)
}

@Composable
private fun AnimationSettings(model: EditorViewModel, project: StickerProject) {
    Text("Fotogramas por segundo", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
    ChoiceRow(frameRates(project.fps), project.fps, { "$it" }, { fps -> model.edit { it.copy(fps = fps) } })
    Text("Bucle", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
    ChoiceRow(LoopMode.entries, project.loop, { if (it == LoopMode.FORWARD) "Normal" else "Ida y vuelta" }, { loop -> model.edit { it.copy(loop = loop) } })
    SwitchRow(
        "Repetir hasta que acabe el sonido", project.loopToAudio, { on -> model.edit { it.copy(loopToAudio = on) } },
        detail = "Si el sonido dura más que la animación. Afecta al video exportado y a esta vista previa.",
    )
}

// ---- Selected element ------------------------------------------------------------------------------------------------

@Composable
private fun PositionSettings(model: EditorViewModel, project: StickerProject, chosen: Selection?) {
    val id = model.selectedId ?: return
    val transform = when (chosen) {
        is Selection.Clip -> chosen.clip.transform
        is Selection.Element -> chosen.layer.transform
        else -> return
    }
    val opacity = if (chosen is Selection.Clip) chosen.clip.opacity else (chosen as Selection.Element).layer.opacity
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        ToolButton(Icons.Rounded.RestartAlt, "Centrar", { model.transform(id) { it.copy(cx = 0.5f, cy = 0.5f, rotation = 0f) } })
        if (chosen is Selection.Clip) {
            ToolButton(Icons.Rounded.FitScreen, "Encajar", { model.transform(id) { it.copy(cx = 0.5f, cy = 0.5f, scale = 1f, rotation = 0f) } })
            ToolButton(Icons.Rounded.Fullscreen, "Llenar", { model.transform(id) { it.copy(cx = 0.5f, cy = 0.5f, scale = Layout.fillScale(project, chosen.clip), rotation = 0f) } })
        }
        ToolButton(Icons.Rounded.Flip, "Espejo", { model.transform(id) { it.copy(flipH = !it.flipH) } }, selected = transform.flipH)
        ToolButton(Icons.Rounded.Flip, "Voltear", { model.transform(id) { it.copy(flipV = !it.flipV) } }, selected = transform.flipV)
    }
    ValueSlider("Tamaño", transform.scale, 0.1f..4f, { scale -> model.transform(id, "scale") { it.copy(scale = scale) } }, text = percent(transform.scale), onDone = model::endGesture)
    val angle = ((transform.rotation + 180f) % 360f + 360f) % 360f - 180f
    ValueSlider("Rotación", angle, -180f..180f, { turn -> model.transform(id, "rotation") { it.copy(rotation = turn.roundToInt().toFloat()) } }, text = "${angle.roundToInt()}°", onDone = model::endGesture)
    ValueSlider(
        "Opacidad", opacity, 0.05f..1f,
        { value -> if (chosen is Selection.Clip) model.updateClip(id, "opacity") { it.copy(opacity = value) } else model.updateLayer(id, "opacity") { it.withOpacity(value) } },
        text = percent(opacity), onDone = model::endGesture,
    )
}

@Composable
private fun SpeedSettings(model: EditorViewModel, project: StickerProject, chosen: Selection?) {
    val speed = when (chosen) {
        is Selection.Clip -> chosen.clip.speed
        is Selection.Sound -> chosen.clip.speed
        else -> return
    }
    val id = model.selectedId ?: return
    fun set(value: Float, key: String?) {
        val rounded = (value * 20).roundToInt() / 20f
        if (chosen is Selection.Clip) model.updateClip(id, key) { it.copy(speed = rounded) } else model.updateAudio(id, key) { it.copy(speed = rounded) }
    }
    ChoiceRow(listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f), speed, { speedText(it) }, { set(it, null) })
    ValueSlider(
        "Velocidad", speed, 0.25f..4f, { set(it, "speed") }, text = speedText(speed), color = if (chosen is Selection.Sound) Studio.Sound else Studio.Violet, onDone = model::endGesture,
    )
    if (chosen is Selection.Sound) {
        Hint("Más rápido suena más agudo y más lento, más grave.")
    } else if (project.audio.any { project.clipOf(it)?.id == id }) {
        Hint("Su sonido cambia con él: más rápido suena más agudo y más lento, más grave.")
    }
}

@Composable
private fun VolumeSettings(model: EditorViewModel, chosen: Selection.Sound) {
    val clip = chosen.clip
    ValueSlider(
        "Volumen", clip.volume, 0f..2f, { value -> model.updateAudio(clip.id, "volume") { it.copy(volume = value) } }, text = percent(clip.volume), color = Studio.Sound,
        onDone = model::endGesture,
    )
    val longest = (clip.lengthUs / 2f).coerceIn(100_000f, 5_000_000f)
    ValueSlider(
        "Aparición gradual", clip.fadeInUs.toFloat(), 0f..longest, { value -> model.updateAudio(clip.id, "fade-in") { it.copy(fadeInUs = value.toLong()) } },
        text = "${preciseTime(clip.fadeInUs)} s", color = Studio.Sound, onDone = model::endGesture,
    )
    ValueSlider(
        "Desvanecimiento", clip.fadeOutUs.toFloat(), 0f..longest, { value -> model.updateAudio(clip.id, "fade-out") { it.copy(fadeOutUs = value.toLong()) } },
        text = "${preciseTime(clip.fadeOutUs)} s", color = Studio.Sound, onDone = model::endGesture,
    )
}

private val FadeSide.label: String
    get() = when (this) {
        FadeSide.ALL -> "Todo el borde"
        FadeSide.TOP -> "Arriba"
        FadeSide.BOTTOM -> "Abajo"
        FadeSide.LEFT -> "Izquierda"
        FadeSide.RIGHT -> "Derecha"
    }

@Composable
private fun FadeSettings(model: EditorViewModel, id: String, fade: FadeSpec) {
    ValueSlider("Degradado", fade.amount, 0f..1f, { value -> model.fade(id, "fade") { it.copy(amount = value) } }, text = percent(fade.amount), onDone = model::endGesture)
    // Choosing a side shows it at once, even if the bar was at zero.
    ChoiceRow(FadeSide.entries, fade.side, { it.label }, { side -> model.fade(id) { FadeSpec(if (it.amount == 0f) 0.4f else it.amount, side) } })
}

@Composable
private fun ColorSettings(model: EditorViewModel, chosen: Selection.Clip) {
    val id = chosen.clip.id
    val adjust = chosen.clip.adjust
    fun signed(value: Float) = (value * 100).roundToInt().let { if (it > 0) "+$it" else "$it" }
    ValueSlider("Brillo", adjust.brightness, -1f..1f, { value -> model.updateClip(id, "brightness") { it.copy(adjust = it.adjust.copy(brightness = value)) } }, text = signed(adjust.brightness), onDone = model::endGesture)
    ValueSlider("Contraste", adjust.contrast, -1f..1f, { value -> model.updateClip(id, "contrast") { it.copy(adjust = it.adjust.copy(contrast = value)) } }, text = signed(adjust.contrast), onDone = model::endGesture)
    ValueSlider("Saturación", adjust.saturation, -1f..1f, { value -> model.updateClip(id, "saturation") { it.copy(adjust = it.adjust.copy(saturation = value)) } }, text = signed(adjust.saturation), onDone = model::endGesture)
    SoftButton("Restablecer", { model.updateClip(id) { it.copy(adjust = ColorAdjust()) } }, enabled = !adjust.isNeutral, compact = true)
}

@Composable
private fun DurationSettings(model: EditorViewModel, project: StickerProject, chosen: Selection.Clip) {
    val clip = chosen.clip
    val length = clip.outUs - clip.inUs
    ValueSlider(
        "Tiempo en pantalla", length / 1_000_000f, 0.05f..10f,
        { value ->
            val us = ((value * 20).roundToInt() * 50_000L).coerceAtLeast(StickerProject.MIN_CLIP_US)
            model.updateClip(clip.id, "duration") { it.copy(inUs = 0, windowInUs = 0, outUs = us, windowOutUs = us) }
        },
        text = "${preciseTime(length)} s", onDone = model::endGesture,
    )
    val stills = project.clips.filter { project.source(it.sourceId)?.kind == SourceKind.IMAGE }
    if (stills.size > 1) {
        SoftButton("Aplicar a las ${stills.size} imágenes", {
            val ids = stills.map { it.id }.toSet()
            model.edit { p -> p.copy(clips = p.clips.map { if (it.id in ids) it.copy(inUs = 0, windowInUs = 0, outUs = length, windowOutUs = length) else it }) }
        }, compact = true)
    }
}

// ---- Microphone ------------------------------------------------------------------------------------------------------

@Composable
private fun ColumnScope.Recorder(model: EditorViewModel) {
    val since = model.recordingSince
    val levels = remember(since) { mutableStateListOf<Float>() }
    var elapsed by remember(since) { mutableLongStateOf(0L) }
    LaunchedEffect(since) {
        while (since != null) {
            elapsed = SystemClock.elapsedRealtime() - since
            levels += model.recordingLevel()
            if (levels.size > 80) levels.removeAt(0)
            delay(60)
        }
    }
    Box(Modifier.fillMaxWidth().height(52.dp).clip(MaterialTheme.shapes.medium).background(Studio.SoundDeep), Alignment.Center) {
        if (since == null) {
            Text("Hasta ${WhatsAppRules.SOUND_MAX_MS / 1000} s entran en un sticker de WhatsApp", style = MaterialTheme.typography.bodySmall, color = Studio.Sound, textAlign = TextAlign.Center)
        } else {
            Waveform(FloatArray(80) { i -> levels.getOrElse(levels.size - 80 + i) { 0f } }, Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp))
        }
    }
    Text(
        String.format(Spanish, "%.1f s", elapsed / 1000f), Modifier.align(Alignment.CenterHorizontally), style = MaterialTheme.typography.headlineSmall,
        color = if (elapsed > WhatsAppRules.SOUND_MAX_MS) Studio.Graphics else Studio.Text,
    )
    Box(
        Modifier.align(Alignment.CenterHorizontally).size(68.dp).clip(CircleShape).background(if (since == null) Studio.Sound else Studio.Danger)
            .clickable { if (since == null) model.startRecording() else model.stopRecording(keep = true) }
            .semantics { contentDescription = if (since == null) "Empezar a grabar" else "Terminar y añadir" },
        Alignment.Center,
    ) { Icon(if (since == null) Icons.Rounded.Mic else Icons.Rounded.Stop, null, Modifier.size(32.dp), tint = Studio.Background) }
}
