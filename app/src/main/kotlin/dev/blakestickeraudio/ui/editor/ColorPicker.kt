package dev.blakestickeraudio.ui.editor

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.blakestickeraudio.design.MainButton
import dev.blakestickeraudio.design.Sheet
import dev.blakestickeraudio.design.Studio

private val PALETTE = listOf(
    0xFFFFFFFF, 0xFF000000, 0xFF8B45F7, 0xFFFF5C8A, 0xFFFF3B30, 0xFFFF9500, 0xFFFFD60A, 0xFF34C759, 0xFF00C7BE, 0xFF32ADE6, 0xFF1E5BFF, 0xFF8E8E93,
).map { it.toInt() }

/** Colors in a row, with any other color one tap away. [allowNone] adds "no color" at the start. */
@Composable
fun ColorRow(selected: Int?, onSelect: (Int?) -> Unit, modifier: Modifier = Modifier, allowNone: Boolean = false) {
    var choosing by remember { mutableStateOf(false) }
    Row(modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (allowNone) Swatch(null, selected == null, "Sin color") { onSelect(null) }
        val custom = selected != null && selected !in PALETTE
        Box(
            Modifier.size(38.dp).clip(CircleShape).background(if (custom) Color(selected!!) else Studio.SurfaceHighest)
                .then(if (custom) Modifier.border(3.dp, Studio.VioletBright, CircleShape) else Modifier)
                .clickable { choosing = true }.semantics { contentDescription = "Elegir otro color" },
            Alignment.Center,
        ) { Icon(Icons.Rounded.Colorize, null, Modifier.size(18.dp), tint = if (custom && Color(selected).isLight()) Color.Black else Color.White) }
        for (color in PALETTE) Swatch(color, color == selected, "Color %06X".format(color and 0xFFFFFF)) { onSelect(color) }
    }
    if (choosing) {
        ColorSheet(selected ?: PALETTE[2], { choosing = false }) {
            onSelect(it)
            choosing = false
        }
    }
}

private fun Color.isLight() = red * 0.3f + green * 0.59f + blue * 0.11f > 0.6f

@Composable
private fun Swatch(color: Int?, active: Boolean, description: String, onClick: () -> Unit) {
    Box(
        Modifier.size(38.dp).clip(CircleShape).background(if (color != null) Color(color) else Studio.SurfaceHigh)
            .border(if (active) 3.dp else 1.dp, if (active) Studio.VioletBright else Studio.Line, CircleShape).clickable(onClick = onClick)
            .semantics {
                contentDescription = description
                selected = active
            },
        Alignment.Center,
    ) { if (color == null) Icon(Icons.Rounded.Block, null, Modifier.size(20.dp), tint = Studio.TextSoft) }
}

@Composable
private fun ColorSheet(initial: Int, onDismiss: () -> Unit, onChoose: (Int) -> Unit) {
    val start = remember { FloatArray(3).also { AndroidColor.colorToHSV(initial, it) } }
    var hue by remember { mutableFloatStateOf(start[0]) }
    var saturation by remember { mutableFloatStateOf(start[1]) }
    var value by remember { mutableFloatStateOf(start[2]) }
    val color = AndroidColor.HSVToColor(floatArrayOf(hue, saturation, value))
    Sheet(onDismiss, "Color") {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Canvas(
                Modifier.fillMaxWidth().height(180.dp).clip(MaterialTheme.shapes.medium).semantics { contentDescription = "Intensidad y brillo" }
                    .onTouch { x, y ->
                        saturation = x
                        value = 1 - y
                    },
            ) {
                drawRect(Brush.horizontalGradient(listOf(Color.White, Color(AndroidColor.HSVToColor(floatArrayOf(hue, 1f, 1f))))))
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                val center = Offset(saturation * size.width, (1 - value) * size.height)
                drawCircle(Color.Black.copy(alpha = 0.4f), 12.dp.toPx(), center, style = Stroke(4.dp.toPx()))
                drawCircle(Color.White, 12.dp.toPx(), center, style = Stroke(2.5.dp.toPx()))
            }
            Canvas(
                Modifier.fillMaxWidth().height(34.dp).clip(CircleShape).semantics { contentDescription = "Tono" }.onTouch { x, _ -> hue = (x * 360f).coerceAtMost(359.9f) },
            ) {
                drawRect(Brush.horizontalGradient(List(7) { Color(AndroidColor.HSVToColor(floatArrayOf(it * 60f % 360f, 1f, 1f))) }))
                val x = (hue / 360f * size.width).coerceIn(size.height / 2, size.width - size.height / 2)
                drawCircle(Color.White, size.height / 2 - 4.dp.toPx(), Offset(x, size.height / 2), style = Stroke(3.dp.toPx()))
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clip(MaterialTheme.shapes.medium).background(Color(color)).border(1.dp, Studio.Line, MaterialTheme.shapes.medium))
                Text("#%06X".format(color and 0xFFFFFF), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                MainButton("Usar color", { onChoose(color) })
            }
        }
    }
}

/** Position of the finger as fractions of the area, from the first touch. */
@Composable
private fun Modifier.onTouch(onChange: (Float, Float) -> Unit): Modifier {
    val change by rememberUpdatedState(onChange)
    return pointerInput(Unit) {
        awaitEachGesture {
            fun report(at: Offset) = change((at.x / size.width).coerceIn(0f, 1f), (at.y / size.height).coerceIn(0f, 1f))
            val down = awaitFirstDown()
            down.consume()
            report(down.position)
            drag(down.id) {
                it.consume()
                report(it.position)
            }
        }
    }
}
