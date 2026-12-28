package dev.blakestickeraudio.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.model.AudioClip
import dev.blakestickeraudio.model.AudioOrigin
import dev.blakestickeraudio.model.MediaSource
import dev.blakestickeraudio.model.RangeWindow
import dev.blakestickeraudio.model.SourceKind
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.VisualClip
import dev.blakestickeraudio.model.WhatsAppRules
import dev.blakestickeraudio.model.clipOf
import dev.blakestickeraudio.ui.exactSeconds
import dev.blakestickeraudio.ui.exactTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Time of an animated sticker, as simple as possible: one bar to choose which part of the video is used and, below, what
 * else it is made of. Sounds added by the user have their own bar when they are selected or there is no video.
 */
@Composable
fun RangeSection(model: EditorViewModel, onAddSound: () -> Unit, modifier: Modifier = Modifier) {
    val project = model.project ?: return
    // Which clip is on screen changes much less often than the time.
    val onScreen by remember(model) { derivedStateOf { model.shownClip } }
    val shown = onScreen?.takeIf { it.source.kind != SourceKind.IMAGE }
    val chosenSound = (model.selection as? Selection.Sound)?.clip ?: project.audio.firstOrNull().takeIf { shown == null }
    val sound = chosenSound?.takeIf { project.clipOf(it) == null }
    val soundSource = sound?.let { project.source(it.sourceId) }
    Column(modifier.fillMaxWidth().padding(top = 6.dp)) {
        when {
            sound != null && soundSource != null -> key(sound.id) { SoundRange(model, sound, soundSource) }
            shown != null -> key(shown.clip.id) { ClipRange(model, shown.clip, shown.source) }
        }
        if (soundSource != null || shown != null) {
            Text(
                "Mantén pulsado un extremo para afinar en milisegundos", Modifier.fillMaxWidth().padding(top = 6.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelSmall, color = Studio.TextFaint, maxLines = 1,
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp),
            Alignment.CenterVertically,
        ) {
            if (project.clips.size > 1) {
                project.clips.forEachIndexed { index, clip -> project.source(clip.sourceId)?.let { ClipTile(model, clip, it, index, clip.id == onScreen?.clip?.id) } }
            }
            for (clip in project.soundsInOrder()) {
                val chosen = model.selectedId == clip.id
                Piece(project.nameOf(clip), if (clip.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.Rounded.GraphicEq, chosen) { model.select(if (chosen) null else clip.id) }
            }
            Piece("Sonido", Icons.Rounded.Add, selected = false, description = "Añadir sonido", onClick = onAddSound)
        }
    }
}

private fun StickerProject.soundsInOrder() = audio.sortedBy { it.startUs }

/** What a sound is, never the name of its file, which is often a meaningless code. */
fun StickerProject.nameOf(sound: AudioClip): String {
    fun kind(clip: AudioClip) = when {
        clipOf(clip) != null -> "Sonido del video"
        clip.origin == AudioOrigin.RECORDED -> "Grabación"
        else -> "Audio"
    }
    val same = soundsInOrder().filter { kind(it) == kind(sound) }
    return kind(sound) + if (same.size > 1) " ${same.indexOfFirst { it.id == sound.id } + 1}" else ""
}

@Composable
private fun Piece(text: String, icon: ImageVector, selected: Boolean, description: String = text, onClick: () -> Unit) {
    val shape = MaterialTheme.shapes.medium
    Row(
        Modifier.height(40.dp).clip(shape).background(Studio.SoundDeep).then(if (selected) Modifier.border(2.dp, Studio.Sound, shape) else Modifier)
            .clickable(onClick = onClick).semantics {
                contentDescription = description
                this.selected = selected
            }.padding(horizontal = 12.dp),
        Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(17.dp), tint = Studio.Sound)
        Text(text, style = MaterialTheme.typography.labelLarge, color = Studio.Sound, maxLines = 1)
    }
}

@Composable
private fun ClipTile(model: EditorViewModel, clip: VisualClip, source: MediaSource, index: Int, shown: Boolean) {
    val shape = MaterialTheme.shapes.small
    Box(
        Modifier.size(40.dp).clip(shape).background(Studio.VioletDeep).then(if (shown) Modifier.border(2.dp, Studio.VioletBright, shape) else Modifier)
            .clickable { model.showClip(clip.id) }.semantics {
                contentDescription = "Parte ${index + 1}"
                selected = shown
            },
    ) {
        val picture = model.thumbnail(clip, source, clip.inUs)
        Canvas(Modifier.fillMaxSize().padding(if (shown) 2.dp else 0.dp).clip(shape)) { picture?.let { picture(it, 0f, size.width) } }
    }
}

@Composable
private fun ClipRange(model: EditorViewModel, clip: VisualClip, source: MediaSource) {
    val bar = remember { RangeBarState() }
    val pictures = rememberPictures(model, clip, source, bar)
    Times(bar, source.durationUs, clip.inUs, clip.outUs, Timeline.lengthUs(clip), Studio.VioletBright)
    RangeBar(
        bar, source.durationUs, clip.inUs, clip.outUs, { model.sourceTimeOf(clip.id) }, Studio.VioletBright,
        "Parte ${if (source.kind == SourceKind.ANIMATION) "de la animación" else "del video"} que se usa, arrastra los extremos",
        onMove = { target, timeUs -> if (target == RangeTarget.PLAYHEAD) model.seekInClip(clip.id, timeUs) else model.chooseRange(clip.id, target == RangeTarget.START, timeUs) },
        onDrop = { if (it == RangeTarget.PLAYHEAD) model.endGesture() else model.rangeChosen() },
    ) { window -> pictures.draw(this, window, source.durationUs) }
}

@Composable
private fun SoundRange(model: EditorViewModel, clip: AudioClip, source: MediaSource) {
    val bar = remember { RangeBarState() }
    Times(bar, source.durationUs, clip.inUs, clip.outUs, clip.lengthUs, Studio.Sound)
    RangeBar(
        bar, source.durationUs, clip.inUs, clip.outUs, { model.sourceTimeOf(clip.id) }, Studio.Sound, "Parte del sonido que se usa, arrastra los extremos",
        onMove = { target, timeUs -> if (target == RangeTarget.PLAYHEAD) model.seekInSound(clip.id, timeUs) else model.chooseSoundRange(clip.id, target == RangeTarget.START, timeUs) },
        onDrop = { model.endGesture() },
    ) { window -> model.peaks[clip.sourceId]?.let { sound(it, window) } }
}

/** Start, length and end of the chosen part. While an end is moved, the times that the bar shows. */
@Composable
private fun Times(bar: RangeBarState, durationUs: Long, startUs: Long, endUs: Long, lengthUs: Long, color: Color) {
    val height = Modifier.fillMaxWidth().height(28.dp).padding(horizontal = 14.dp)
    if (bar.draggingHandle) {
        RangeRuler(bar, durationUs, startUs, endUs, color, height)
    } else {
        Row(height, verticalAlignment = Alignment.CenterVertically) {
            val style = MaterialTheme.typography.labelMedium
            val long = lengthUs > WhatsAppRules.MAX_ANIMATION_MS * 1000L
            Text(exactTime(startUs), style = style, color = Studio.TextSoft)
            Text(
                exactSeconds(lengthUs) + if (long) ", y WhatsApp admite 10" else "", Modifier.weight(1f), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleSmall, color = if (long) Studio.Graphics else color, maxLines = 1,
            )
            Text(exactTime(endUs), style = style, color = Studio.TextSoft)
        }
    }
}

// ---- What the bars show ----------------------------------------------------------------------------------------------

/** Pictures for the bar: a few of the whole video and, enlarged, one every [stepUs]. */
@Stable
private class Pictures(private val stepUs: Double) {
    // They change only in the main thread, because drawing goes through them.
    val whole = mutableStateListOf<ImageBitmap?>()
    val detail = mutableStateMapOf<Int, ImageBitmap>()

    /** How many of [whole], from the first, are exactly the frame of their instant. */
    var exact = 0

    fun draw(scope: DrawScope, window: RangeWindow, durationUs: Long) = with(scope) {
        fun xOf(timeUs: Double) = ((timeUs - window.startUs) / window.spanUs * size.width).toFloat()
        val tile = size.width / STRIP
        whole.forEachIndexed { i, picture ->
            if (picture == null) return@forEachIndexed
            val from = xOf(durationUs.toDouble() * i / STRIP)
            val to = xOf(durationUs.toDouble() * (i + 1) / STRIP)
            // Enlarged, one picture fills a long stretch: it is repeated instead of being blown up.
            var x = from + floor((-from / tile).coerceAtLeast(0f)) * tile
            while (x < min(to, size.width) - 0.5f) {
                picture(picture, x, min(tile, to - x))
                x += tile
            }
        }
        val first = floor(window.startUs / stepUs).toInt()
        val last = floor(window.endUs / stepUs).toInt()
        // While the bar is opening or closing the window holds many more steps than there are pictures.
        if (last - first > 3 * RangeWindow.DETAIL_PICTURES || window.spanUs >= durationUs * 0.9) return@with
        for (i in first..last) detail[i]?.let { picture(it, xOf(i * stepUs), xOf((i + 1) * stepUs) - xOf(i * stepUs)) }
    }

    companion object {
        const val STRIP = 9
    }
}

@Composable
private fun rememberPictures(model: EditorViewModel, clip: VisualClip, source: MediaSource, bar: RangeBarState): Pictures {
    val step = RangeWindow.detailStep(source.durationUs)
    val pictures = remember(source.id) { Pictures(step) }
    LaunchedEffect(source.id, model.prepared) {
        if (pictures.exact == Pictures.STRIP) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            model.thumbnailsOf(clip, source).use { reader ->
                fun load(i: Int, exact: Boolean) = reader.at(source.durationUs * (2 * i + 1) / (2 * Pictures.STRIP), exact)?.asImageBitmap()
                // First what is quick to get, one by one. In some videos those are all the same frame, so the right ones follow.
                for (i in pictures.whole.size until Pictures.STRIP) {
                    val picture = load(i, exact = false)
                    withContext(Dispatchers.Main) { pictures.whole += picture }
                }
                for (i in pictures.exact until Pictures.STRIP) {
                    val picture = load(i, exact = true)
                    withContext(Dispatchers.Main) {
                        if (picture != null) pictures.whole[i] = picture
                        pictures.exact = i + 1
                    }
                }
            }
        }
    }
    LaunchedEffect(source.id) {
        snapshotFlow { bar.detail != null }.collectLatest { enlarged ->
            if (!enlarged) return@collectLatest
            withContext(Dispatchers.IO) {
                model.thumbnailsOf(clip, source).use { reader ->
                    val failed = HashSet<Int>()
                    while (isActive) {
                        val window = bar.detail ?: break
                        val next = RangeWindow.nextDetail(window, step, pictures.detail.keys + failed)
                        if (next == null) {
                            delay(40)
                            continue
                        }
                        val picture = reader.at((next * step).toLong().coerceAtMost(source.durationUs - 1), exact = true)
                        if (picture != null) withContext(Dispatchers.Main) { pictures.detail[next] = picture.asImageBitmap() } else failed += next
                    }
                }
            }
        }
    }
    return pictures
}

/** Draws a picture filling [width] and the whole height, cropped around its center. */
private fun DrawScope.picture(picture: ImageBitmap, left: Float, width: Float) {
    if (width <= 0f) return
    val scale = max(width / picture.width, size.height / picture.height)
    val source = IntSize((width / scale).roundToInt().coerceIn(1, picture.width), (size.height / scale).roundToInt().coerceIn(1, picture.height))
    drawImage(
        picture, IntOffset((picture.width - source.width) / 2, (picture.height - source.height) / 2), source,
        IntOffset(left.roundToInt(), 0), IntSize(ceil(width).toInt(), size.height.roundToInt()),
    )
}

private fun DrawScope.sound(peaks: FloatArray, window: RangeWindow) {
    val bar = 4.dp.toPx()
    val perSecond = EditorViewModel.PEAKS_PER_SECOND / 1e6
    for (i in 0 until (size.width / bar).toInt()) {
        val from = ((window.startUs + window.spanUs * i * bar / size.width) * perSecond).toInt()
        val to = max(from + 1, ((window.startUs + window.spanUs * (i + 1) * bar / size.width) * perSecond).toInt())
        var peak = 0f
        for (p in from until min(to, peaks.size)) peak = max(peak, peaks[p])
        val h = max(2.dp.toPx(), peak.coerceAtMost(1f) * size.height * 0.86f)
        drawRoundRect(Studio.Sound, Offset(i * bar, (size.height - h) / 2), Size(2.5.dp.toPx(), h), CornerRadius(1.25.dp.toPx()))
    }
}
