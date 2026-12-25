package dev.blakestickeraudio.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max

// ---- Buttons ---------------------------------------------------------------------------------------------------------

/** The main action of a screen: there is never more than one in sight. */
@Composable
fun MainButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, compact: Boolean = false,
) {
    val shape = MaterialTheme.shapes.medium
    Row(
        modifier
            .clip(shape)
            .then(if (enabled) Modifier.background(Studio.Action) else Modifier.background(Studio.SurfaceHighest))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = if (compact) 40.dp else 52.dp)
            .padding(horizontal = if (compact) 16.dp else 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = if (enabled) Color.White else Studio.TextFaint
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = color)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = color, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun SoftButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true,
    danger: Boolean = false, compact: Boolean = false,
) {
    Row(
        modifier
            .clip(MaterialTheme.shapes.medium)
            .background(Studio.SurfaceHigh)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = if (compact) 40.dp else 52.dp)
            .padding(horizontal = if (compact) 14.dp else 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = when {
            !enabled -> Studio.TextFaint
            danger -> Studio.Danger
            else -> Studio.Text
        }
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = color)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = color, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Editor tool: icon above, name below, always both. */
@Composable
fun ToolButton(
    icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false,
    enabled: Boolean = true, tint: Color = Studio.Text,
) {
    val background by animateColorAsState(if (selected) Studio.VioletDeep else Color.Transparent, label = "tool")
    Column(
        modifier
            .clip(MaterialTheme.shapes.medium)
            .background(background)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.38f)
            .defaultMinSize(minWidth = 68.dp, minHeight = 60.dp)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, Modifier.size(23.dp), tint = if (selected) Studio.VioletBright else tint)
        Text(
            label, style = MaterialTheme.typography.labelSmall, color = if (selected) Studio.VioletBright else Studio.TextSoft,
            maxLines = 1, textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun RoundAction(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = Studio.Text) {
    IconButton(onClick, modifier.size(44.dp), enabled = enabled) {
        Icon(icon, description, Modifier.size(23.dp), tint = if (enabled) tint else Studio.TextFaint.copy(alpha = 0.5f))
    }
}

/** Option among several: filters, proportions, fonts… */
@Composable
fun Choice(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val background by animateColorAsState(if (selected) Studio.Violet else Studio.SurfaceHigh, label = "choice")
    Row(
        modifier
            .clip(MaterialTheme.shapes.small)
            .background(background)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 38.dp)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = if (selected) Color.White else Studio.TextSoft
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp), tint = color)
            Spacer(Modifier.width(7.dp))
        }
        Text(text, style = MaterialTheme.typography.titleSmall, color = color, maxLines = 1)
    }
}

@Composable
fun <T> ChoiceRow(
    options: List<T>, selected: T?, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(0.dp), icon: (T) -> ImageVector? = { null },
) {
    Row(modifier.horizontalScroll(rememberScrollState()).padding(padding), horizontalArrangement = Arrangement.spacedBy(Studio.Gap)) {
        options.forEach { Choice(label(it), it == selected, { onSelect(it) }, icon = icon(it)) }
    }
}

// ---- Containers ------------------------------------------------------------------------------------------------------

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, selected: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val shape = MaterialTheme.shapes.large
    Column(
        modifier
            .clip(shape)
            .background(Studio.Surface)
            .then(if (selected) Modifier.border(BorderStroke(2.dp, Studio.VioletBright), shape) else Modifier)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        content = content,
    )
}

/** Header shared by every screen. */
@Composable
fun TopBar(
    title: String, modifier: Modifier = Modifier, subtitle: String? = null, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 60.dp).padding(start = if (onBack != null) 6.dp else Studio.Edge, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) RoundAction(Icons.AutoMirrored.Rounded.ArrowBack, "Volver", onBack)
        Column(Modifier.weight(1f).padding(start = if (onBack != null) 4.dp else 0.dp)) {
            Text(
                title, style = if (onBack != null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Studio.TextFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        actions()
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(top = 22.dp, bottom = 10.dp), style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
}

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, Modifier.size(44.dp), tint = Studio.VioletBright)
        Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Studio.TextSoft, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        action()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onDismiss: () -> Unit, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Studio.Surface, contentColor = Studio.Text,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = Studio.Edge).padding(bottom = 20.dp),
        ) {
            if (title != null) Text(title, Modifier.padding(bottom = 14.dp), style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

/** Row of a menu or a settings list. */
@Composable
fun ActionRow(
    icon: ImageVector, title: String, onClick: () -> Unit, modifier: Modifier = Modifier, detail: String? = null, danger: Boolean = false,
    enabled: Boolean = true, trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else 0.45f)
            .heightIn(min = 54.dp).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(23.dp), tint = if (danger) Studio.Danger else Studio.VioletBright)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (danger) Studio.Danger else Studio.Text)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Studio.TextFaint)
        }
        trailing()
    }
}

@Composable
fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, detail: String? = null, enabled: Boolean = true) {
    Row(
        modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(enabled = enabled, role = Role.Switch) { onChange(!checked) }
            .alpha(if (enabled) 1f else 0.45f).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Studio.TextFaint)
        }
        Switch(
            checked, null, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Studio.Violet, checkedThumbColor = Color.White, uncheckedTrackColor = Studio.SurfaceHighest,
                uncheckedThumbColor = Studio.TextFaint, uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/**
 * Slider with its name and value. [onDone] is called when the finger is lifted, so a whole gesture is a single step for
 * undo.
 */
@Composable
fun ValueSlider(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit, modifier: Modifier = Modifier,
    text: String = value.toInt().toString(), steps: Int = 0, color: Color = Studio.Violet, onDone: () -> Unit = {},
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
            Text(text, style = MaterialTheme.typography.titleSmall)
        }
        Slider(
            value.coerceIn(range), onChange, Modifier.height(36.dp).semantics { contentDescription = "$label: $text" },
            valueRange = range, steps = steps, onValueChangeFinished = onDone,
            colors = SliderDefaults.colors(
                thumbColor = Color.White, activeTrackColor = color, inactiveTrackColor = Studio.SurfaceHighest,
                activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
            ),
        )
    }
}

// ---- Dialogs ---------------------------------------------------------------------------------------------------------

@Composable
fun TextDialog(
    title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit, label: String = "Nombre",
    singleLine: Boolean = true, maxLength: Int = 80,
) {
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Studio.SurfaceHigh, shape = MaterialTheme.shapes.extraLarge,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value, { if (it.text.length <= maxLength) value = it }, Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text(label) }, singleLine = singleLine, shape = MaterialTheme.shapes.medium,
            )
        },
        confirmButton = {
            TextButton({ onConfirm(value.text) }, enabled = value.text.isNotBlank()) { Text(confirm, color = if (value.text.isNotBlank()) Studio.VioletBright else Studio.TextFaint) }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar", color = Studio.TextSoft) } },
    )
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit, danger: Boolean = true) {
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Studio.SurfaceHigh, shape = MaterialTheme.shapes.extraLarge,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = { Text(text, color = Studio.TextSoft) },
        confirmButton = { TextButton(onConfirm) { Text(confirm, color = if (danger) Studio.Danger else Studio.VioletBright) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancelar", color = Studio.TextSoft) } },
    )
}

/** Blocks the screen during a job. [progress] below zero means it is not known. */
@Composable
fun ProgressOverlay(title: String, progress: Float, modifier: Modifier = Modifier, onCancel: (() -> Unit)? = null, detail: String? = null) {
    Box(
        modifier.background(Studio.Background.copy(alpha = 0.86f)).clickable(remember { MutableInteractionSource() }, null) {},
        contentAlignment = Alignment.Center,
    ) {
        Surface(color = Studio.SurfaceHigh, shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.widthIn(min = 260.dp, max = 320.dp).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (progress >= 0) Text("${(progress * 100).toInt()} %", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
                }
                if (progress >= 0) {
                    LinearProgressIndicator({ progress }, Modifier.fillMaxWidth(), color = Studio.VioletBright, trackColor = Studio.SurfaceHighest, drawStopIndicator = {})
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Studio.VioletBright, trackColor = Studio.SurfaceHighest)
                }
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Studio.TextSoft)
                if (onCancel != null) TextButton(onCancel, Modifier.align(Alignment.End)) { Text("Cancelar", color = Studio.TextSoft) }
            }
        }
    }
}

// ---- Content ---------------------------------------------------------------------------------------------------------

/** Small label over a thumbnail. */
@Composable
fun Badge(modifier: Modifier = Modifier, text: String? = null, icon: ImageVector? = null, color: Color = Color.White, background: Color = Color(0xCC0E0E12)) {
    Row(
        modifier.clip(CircleShape).background(background).padding(horizontal = if (text == null) 5.dp else 8.dp, vertical = if (text == null) 5.dp else 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(13.dp), tint = color)
        if (text != null) Text(text, style = MaterialTheme.typography.labelSmall, color = if (icon != null) Color.White else color)
    }
}

/** The pattern that means "transparent" in any image editor. */
fun Modifier.checkerboard(cell: Dp = 10.dp, light: Color = Color(0xFF2A2A33), dark: Color = Color(0xFF202027)): Modifier = drawBehind { checker(cell.toPx(), light, dark) }

private fun DrawScope.checker(cell: Float, light: Color, dark: Color) {
    drawRect(dark)
    val columns = (size.width / cell).toInt() + 1
    val rows = (size.height / cell).toInt() + 1
    for (y in 0 until rows) for (x in (y % 2) until columns step 2) {
        drawRect(light, Offset(x * cell, y * cell), Size(minOf(cell, size.width - x * cell).coerceAtLeast(0f), minOf(cell, size.height - y * cell).coerceAtLeast(0f)))
    }
}

/** Sound is always drawn as rounded bars, never as a thumbnail: it cannot be mistaken for video. */
@Composable
fun Waveform(peaks: FloatArray, modifier: Modifier = Modifier, color: Color = Studio.Sound, played: Float = -1f) {
    Canvas(modifier) { waveform(peaks, color, played) }
}

fun DrawScope.waveform(peaks: FloatArray, color: Color, played: Float = -1f, barWidth: Float = 2.5.dp.toPx(), gap: Float = 1.5.dp.toPx()) {
    if (peaks.isEmpty() || size.width <= 0) return
    val count = (size.width / (barWidth + gap)).toInt().coerceAtLeast(1)
    for (i in 0 until count) {
        val from = i * peaks.size / count
        val to = max(from + 1, (i + 1) * peaks.size / count).coerceAtMost(peaks.size)
        var peak = 0f
        for (j in from until to) peak = max(peak, peaks[j])
        val height = max(barWidth, peak * size.height * 0.92f)
        val x = i * (barWidth + gap)
        val dimmed = played in 0f..1f && x / size.width > played
        drawRoundRect(
            if (dimmed) color.copy(alpha = 0.35f) else color, Offset(x, (size.height - height) / 2), Size(barWidth, height), CornerRadius(barWidth / 2),
        )
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, color: Color = Studio.TextFaint) {
    Row(modifier, verticalAlignment = Alignment.Top) {
        if (icon != null) {
            Icon(icon, null, Modifier.padding(top = 1.dp).size(16.dp), tint = if (color == Studio.TextFaint) LocalContentColor.current.copy(alpha = 0.6f) else color)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.bodySmall, color = color)
    }
}
