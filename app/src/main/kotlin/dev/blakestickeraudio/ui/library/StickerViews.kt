package dev.blakestickeraudio.ui.library

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import dev.blakestickeraudio.data.PackWithStickers
import dev.blakestickeraudio.data.Sticker
import dev.blakestickeraudio.data.StickerType
import dev.blakestickeraudio.design.ActionRow
import dev.blakestickeraudio.design.Badge
import dev.blakestickeraudio.design.MainButton
import dev.blakestickeraudio.design.Sheet
import dev.blakestickeraudio.design.SoftButton
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.checkerboard
import dev.blakestickeraudio.graph
import dev.blakestickeraudio.ui.Sharing
import dev.blakestickeraudio.ui.Spanish
import dev.blakestickeraudio.ui.count
import dev.blakestickeraudio.ui.fileSize
import dev.blakestickeraudio.ui.friendlyDate
import dev.blakestickeraudio.ui.rememberSoundPreview
import java.io.File

val StickerType.label: String
    get() = when (this) {
        StickerType.IMAGE -> "Imagen"
        StickerType.ANIMATED -> "Animado"
        StickerType.MULTIMEDIA -> "Multimedia"
    }

/** The sticker itself, moving if it is animated. */
@Composable
fun StickerImage(sticker: Sticker, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val file = remember(sticker.id) { context.graph.library.image(sticker.id) }
    // The version is part of the key so an edited sticker replaces the old picture.
    val key = "${sticker.id}-${sticker.updatedAt}"
    AsyncImage(
        remember(key) { ImageRequest.Builder(context).data(file).memoryCacheKey(if (sticker.animated) null else key).build() }, null, modifier,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StickerCell(sticker: Sticker, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null) {
    val shape = MaterialTheme.shapes.medium
    Box(
        modifier.aspectRatio(1f).clip(shape).background(if (selected) Studio.VioletDeep else Studio.Surface)
            .then(if (selected) Modifier.border(BorderStroke(2.dp, Studio.VioletBright), shape) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .semantics { contentDescription = "${sticker.name}, ${sticker.type.label}" },
    ) {
        StickerImage(sticker, Modifier.fillMaxSize().padding(9.dp))
        if (sticker.hasSound || sticker.hasVideo) {
            Badge(Modifier.align(Alignment.BottomEnd).padding(6.dp), icon = Icons.Rounded.GraphicEq, color = Studio.Sound, background = Studio.SoundDeep)
        }
        if (selected) {
            Box(Modifier.padding(6.dp).size(22.dp).clip(CircleShape).background(Studio.Violet).align(Alignment.TopStart), Alignment.Center) {
                Icon(Icons.Rounded.Check, null, Modifier.size(15.dp), tint = Color.White)
            }
        }
    }
}

/** Everything about one sticker, with its actions. */
@Composable
fun StickerSheet(
    sticker: Sticker, packs: List<PackWithStickers>, onDismiss: () -> Unit, onEdit: () -> Unit, onDetails: () -> Unit, onAddToPack: () -> Unit,
    onDuplicate: () -> Unit, onDelete: () -> Unit, onRemoveFromPack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val library = context.graph.library
    val sound = rememberSoundPreview()
    val playing = sound.playing != null
    Sheet({ sound.stop(); onDismiss() }) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(136.dp).clip(MaterialTheme.shapes.large).checkerboard().clickable(enabled = sticker.hasSound) {
                    sound.toggle(sticker.id, Uri.fromFile(library.sound(sticker.id)))
                },
            ) {
                StickerImage(sticker, Modifier.fillMaxSize().padding(8.dp))
                if (sticker.hasSound) {
                    Badge(
                        Modifier.align(Alignment.BottomEnd).padding(8.dp), if (playing) "Detener" else "Escuchar",
                        if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, Studio.Sound, Studio.SoundDeep,
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(sticker.name, style = MaterialTheme.typography.titleLarge, maxLines = 2)
                Text(sticker.type.label + if (sticker.emojis.isNotEmpty()) "  " + sticker.emojis.replace(",", " ") else "", color = Studio.VioletBright, style = MaterialTheme.typography.titleSmall)
                val lines = buildList {
                    add("512 × 512, ${fileSize(sticker.sizeBytes)}")
                    if (sticker.animated) add(String.format(Spanish, "%.1f s, %d fotogramas", sticker.durationMs / 1000f, sticker.frameCount))
                    if (sticker.hasSound) add(String.format(Spanish, "Sonido de %.1f s, %s", sticker.soundMs / 1000f, fileSize(sticker.soundBytes)))
                    add(packs.filter { pack -> pack.stickers.any { it.id == sticker.id } }.let { if (it.isEmpty()) "Sin paquete" else "En " + it.joinToString { p -> p.pack.name } })
                    add(friendlyDate(sticker.updatedAt))
                }
                lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Studio.TextSoft) }
            }
        }
        Column(Modifier.padding(top = 14.dp)) {
            ActionRow(Icons.Rounded.Edit, "Editar en el estudio", onEdit)
            ActionRow(Icons.AutoMirrored.Rounded.PlaylistAdd, "Añadir a un paquete", onAddToPack)
            ActionRow(Icons.Rounded.IosShare, "Compartir imagen", {
                share(context, library.image(sticker.id), sticker.name, "webp", "image/webp")
            }, detail = if (sticker.hasSound) "El archivo WebP no lleva sonido" else null)
            if (sticker.hasVideo) {
                ActionRow(Icons.Rounded.Movie, "Compartir video con sonido", { share(context, library.video(sticker.id), sticker.name, "mp4", "video/mp4") })
            }
            ActionRow(Icons.Rounded.Sell, "Nombre y emojis", onDetails, detail = "WhatsApp usa los emojis para buscar el sticker")
            ActionRow(Icons.Rounded.ContentCopy, "Duplicar", onDuplicate)
            if (onRemoveFromPack != null) ActionRow(Icons.Rounded.DeleteOutline, "Quitar del paquete", onRemoveFromPack)
            ActionRow(Icons.Rounded.DeleteOutline, "Eliminar sticker", onDelete, danger = true)
        }
    }
}

private fun share(context: android.content.Context, file: File, name: String, extension: String, mime: String) {
    val copy = Sharing.prepare(context, "$name.$extension")
    file.copyTo(copy, overwrite = true)
    Sharing.send(context, copy, mime, "Compartir")
}

private val EMOJIS = listOf(
    "😀", "😂", "🤣", "😍", "🥰", "😘", "😎", "🤔", "😴", "😭", "😡", "😱", "🥳", "😅", "🙄", "😏", "🤯", "🥺",
    "👍", "👎", "👏", "🙏", "💪", "👋", "❤️", "💔", "🔥", "✨", "🎉", "🎵", "🐱", "🐶", "🍕", "☕", "⚽", "💯",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EmojiPicker(selected: String, onChange: (String) -> Unit) {
    val chosen = selected.split(',').filter { it.isNotEmpty() }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Emojis from imported packs may not be in the list.
        for (emoji in (chosen + EMOJIS).distinct()) {
            val active = emoji in chosen
            Box(
                Modifier.size(42.dp).clip(MaterialTheme.shapes.small).background(if (active) Studio.Violet else Studio.SurfaceHigh).clickable {
                    onChange((if (active) chosen - emoji else (chosen + emoji).takeLast(3)).joinToString(","))
                },
                Alignment.Center,
            ) { Text(emoji, fontSize = 20.sp) }
        }
    }
}

@Composable
fun StickerDetailsSheet(sticker: Sticker, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var name by remember { mutableStateOf(sticker.name) }
    var emojis by remember { mutableStateOf(sticker.emojis) }
    Sheet(onDismiss, "Nombre y emojis") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            OutlinedTextField(name, { name = it.take(80) }, Modifier.fillMaxWidth(), label = { Text("Nombre") }, singleLine = true, shape = MaterialTheme.shapes.medium)
            Text("Hasta 3 emojis", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
            EmojiPicker(emojis) { emojis = it }
            MainButton("Guardar", { onSave(name, emojis) }, Modifier.fillMaxWidth(), enabled = name.isNotBlank())
        }
    }
}

@Composable
fun ChoosePackSheet(packs: List<PackWithStickers>, onDismiss: () -> Unit, onNew: () -> Unit, onChoose: (String) -> Unit) {
    Sheet(onDismiss, "Añadir a un paquete") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (pack in packs) {
                Row(
                    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { onChoose(pack.pack.id) }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PackCover(pack, Modifier.size(52.dp))
                    Column(Modifier.padding(start = 14.dp)) {
                        Text(pack.pack.name, style = MaterialTheme.typography.titleMedium)
                        Text(count(pack.stickers.size, "sticker", "stickers"), style = MaterialTheme.typography.bodySmall, color = Studio.TextFaint)
                    }
                }
            }
            SoftButton("Paquete nuevo", onNew, Modifier.fillMaxWidth().padding(top = 6.dp), Icons.AutoMirrored.Rounded.PlaylistAdd)
        }
    }
}

@Composable
fun PackCover(pack: PackWithStickers, modifier: Modifier = Modifier) {
    Box(modifier.clip(MaterialTheme.shapes.medium).background(Studio.SurfaceHigh), Alignment.Center) {
        pack.cover?.let { StickerImage(it, Modifier.fillMaxSize().padding(6.dp)) }
    }
}
