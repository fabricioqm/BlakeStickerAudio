package dev.blakestickeraudio.ui.export

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.PlayerSurface
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import dev.blakestickeraudio.design.Badge
import dev.blakestickeraudio.design.ChoiceRow
import dev.blakestickeraudio.design.Hint
import dev.blakestickeraudio.design.MainButton
import dev.blakestickeraudio.design.Panel
import dev.blakestickeraudio.design.ProgressOverlay
import dev.blakestickeraudio.design.SectionTitle
import dev.blakestickeraudio.design.SoftButton
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.SwitchRow
import dev.blakestickeraudio.design.TopBar
import dev.blakestickeraudio.design.ValueSlider
import dev.blakestickeraudio.design.checkerboard
import dev.blakestickeraudio.graph
import dev.blakestickeraudio.model.ExportSettings
import dev.blakestickeraudio.model.ExportTarget
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.model.SteadyProgress
import dev.blakestickeraudio.model.StickerProject
import dev.blakestickeraudio.model.Timeline
import dev.blakestickeraudio.model.VideoQuality
import dev.blakestickeraudio.model.WhatsAppRules
import dev.blakestickeraudio.ui.rememberFileSaver
import dev.blakestickeraudio.ui.SMOOTH_OFF
import dev.blakestickeraudio.ui.SMOOTH_ON
import dev.blakestickeraudio.ui.SMOOTH_TITLE
import dev.blakestickeraudio.ui.Sharing
import dev.blakestickeraudio.ui.editor.ColorRow
import dev.blakestickeraudio.ui.fileSize
import dev.blakestickeraudio.ui.fittingText
import dev.blakestickeraudio.ui.frameRates
import dev.blakestickeraudio.ui.graphViewModel
import dev.blakestickeraudio.ui.library.EmojiPicker
import dev.blakestickeraudio.ui.preciseTime
import dev.blakestickeraudio.ui.rememberSoundPreview
import java.io.File

private val ExportTarget.title get() = when (this) {
    ExportTarget.STATIC_STICKER -> "Sticker estático"
    ExportTarget.ANIMATED_STICKER -> "Sticker animado para WhatsApp"
    ExportTarget.VIDEO -> "Video con sonido"
    ExportTarget.PROJECT -> "Proyecto editable"
}

private val ExportTarget.icon: ImageVector get() = when (this) {
    ExportTarget.STATIC_STICKER -> Icons.Rounded.Image
    ExportTarget.ANIMATED_STICKER -> Icons.Rounded.Animation
    ExportTarget.VIDEO -> Icons.Rounded.Movie
    ExportTarget.PROJECT -> Icons.Rounded.FolderZip
}

private val ExportTarget.use get() = when (this) {
    ExportTarget.STATIC_STICKER -> "Una imagen WebP para tus paquetes"
    ExportTarget.ANIMATED_STICKER -> "WebP animado, con tu sonido en un archivo aparte"
    ExportTarget.VIDEO -> "MP4 con aspecto de sticker. Se envía como video en cualquier app"
    ExportTarget.PROJECT -> "Todo lo necesario para seguir editando en otro teléfono"
}

private val ExportTarget.limits get() = when (this) {
    ExportTarget.STATIC_STICKER -> listOf("512 × 512", "Hasta 100 KB")
    ExportTarget.ANIMATED_STICKER -> listOf("512 × 512", "Hasta 500 KB", "Hasta 10 s", "Sonido: 256 KB, 10 s")
    ExportTarget.VIDEO -> listOf("H.264 y AAC", "Hasta 60 s", "Sin transparencia")
    ExportTarget.PROJECT -> listOf("Se puede seguir editando", "Con sus sonidos")
}

@Composable
fun ExportScreen(id: String, onBack: () -> Unit, onOpenPack: (String) -> Unit, onFinished: () -> Unit, onMessage: (String) -> Unit) {
    val model = graphViewModel("export-$id") { graph, context -> ExportViewModel(graph, context, id) }
    val project = model.project
    val view = LocalView.current
    LaunchedEffect(model) { model.messages.collect(onMessage) }
    LaunchedEffect(model.notFound) { if (model.notFound) onBack() }
    DisposableEffect(model.working) {
        view.keepScreenOn = model.working
        onDispose { view.keepScreenOn = false }
    }
    BackHandler(model.working || model.result != null) { if (model.working) model.cancel() else model.discard() }

    Box(Modifier.fillMaxSize().background(Studio.Background)) {
        if (project != null) {
            when (val result = model.result) {
                null -> Settings(model, project, onBack)
                is ExportResult.OfSticker -> StickerResult(model, project, result, onSaved = { pack ->
                    onMessage(if (pack != null) "Guardado en el paquete" else "Guardado en la biblioteca")
                    if (pack != null) onOpenPack(pack) else onFinished()
                })
                is ExportResult.OfVideo -> VideoResult(model, project, result)
                is ExportResult.OfProject -> ProjectResult(model, result, onMessage)
            }
        }
        if (model.working) {
            if (model.result == null) {
                val fitting = model.attempt > 0 && model.progress < 0
                ProgressOverlay(
                    if (fitting) "Ajustando el tamaño" else "Creando el archivo", model.progress, Modifier.fillMaxSize(), model::cancel,
                    detail = if (fitting) fittingText(model.attempt) else null,
                )
            } else {
                ProgressOverlay("Guardando", SteadyProgress.UNKNOWN, Modifier.fillMaxSize())
            }
        }
    }
}

// ---- Before exporting ------------------------------------------------------------------------------------------------

@Composable
private fun Settings(model: ExportViewModel, project: StickerProject, onBack: () -> Unit) {
    val settings = project.export
    val target = settings.target ?: return
    val animated = project.mode == ProjectMode.ANIMATED
    Column(Modifier.fillMaxSize()) {
        TopBar("Exportar", subtitle = project.name, onBack = onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Studio.Edge), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (option in ExportTarget.entries) {
                // A still project has nothing to animate.
                if (!animated && (option == ExportTarget.ANIMATED_STICKER || option == ExportTarget.VIDEO)) continue
                TargetCard(option, option == target) { model.change { it.copy(target = option) } }
            }
            if (target != ExportTarget.PROJECT) SectionTitle("Ajustes")
            when (target) {
                ExportTarget.STATIC_STICKER -> StaticSettings(model, project, settings)
                ExportTarget.ANIMATED_STICKER -> AnimatedSettings(model, project, settings)
                ExportTarget.VIDEO -> VideoSettings(model, project, settings)
                ExportTarget.PROJECT -> Hint("El archivo se abre con BlakeStickerAudio, desde Proyectos o tocándolo en el explorador de archivos.", Modifier.padding(top = 8.dp), Icons.Rounded.Info)
            }
            Box(Modifier.padding(bottom = 12.dp))
        }
        Box(Modifier.fillMaxWidth().background(Studio.Surface).navigationBarsPadding().padding(Studio.Edge)) {
            MainButton(if (target == ExportTarget.PROJECT) "Crear archivo" else "Crear y ver el resultado", { model.generate() }, Modifier.fillMaxWidth(), Icons.Rounded.AutoAwesome)
        }
    }
}

@Composable
private fun TargetCard(target: ExportTarget, selected: Boolean, onClick: () -> Unit) {
    Panel(Modifier.fillMaxWidth(), onClick, selected) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).clip(MaterialTheme.shapes.medium).background(if (selected) Studio.Violet else Studio.SurfaceHigh), Alignment.Center) {
                Icon(target.icon, null, Modifier.size(24.dp), tint = if (selected) Color.White else Studio.VioletBright)
            }
            Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(target.title, style = MaterialTheme.typography.titleMedium)
                Text(target.use, style = MaterialTheme.typography.bodySmall, color = Studio.TextSoft)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (limit in target.limits) Text(limit, style = MaterialTheme.typography.labelMedium, color = Studio.VioletBright)
                }
            }
        }
    }
}

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
    Panel(Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content) }
}

@Composable
private fun QualitySettings(model: ExportViewModel, settings: ExportSettings, limit: String) {
    ValueSlider("Calidad", settings.quality.toFloat(), 10f..100f, { value -> model.change { it.copy(quality = value.toInt()) } }, text = if (settings.quality >= 100) "Sin pérdida" else "${settings.quality} %")
    SwitchRow("Ajustar al límite de WhatsApp", settings.autoFit, { on -> model.change { it.copy(autoFit = on) } }, detail = "Baja la calidad solo si el archivo supera $limit")
}

@Composable
private fun SoundSettings(model: ExportViewModel, project: StickerProject, settings: ExportSettings) {
    val length = Timeline.audioEndUs(project)
    if (length <= 0) {
        Hint("Este proyecto no tiene sonido. Puedes añadirlo en el editor.", icon = Icons.Rounded.GraphicEq)
        return
    }
    SwitchRow("Incluir el sonido", settings.includeSound, { on -> model.change { it.copy(includeSound = on) } }, detail = "Suena al tocar el sticker en WhatsApp ${WhatsAppRules.SOUND_MIN_VERSION} o superior")
    if (settings.includeSound) {
        SwitchRow("Igualar el volumen", settings.normalizeSound, { on -> model.change { it.copy(normalizeSound = on) } }, detail = "Recomendado por WhatsApp")
        if (length > WhatsAppRules.SOUND_MAX_MS * 1000L) Hint("Tu sonido dura ${preciseTime(length)} s: se usarán los primeros 10 s.", icon = Icons.Rounded.Info, color = Studio.Graphics)
    }
}

@Composable
private fun StaticSettings(model: ExportViewModel, project: StickerProject, settings: ExportSettings) {
    Group {
        if (project.mode == ProjectMode.ANIMATED) Hint("Se usa el instante donde está el cursor del editor: ${preciseTime(project.editor.playheadUs)} s.", icon = Icons.Rounded.Info)
        QualitySettings(model, settings, "100 KB")
    }
    if (project.mode == ProjectMode.ANIMATED) Group { SoundSettings(model, project, settings) }
}

@Composable
private fun AnimatedSettings(model: ExportViewModel, project: StickerProject, settings: ExportSettings) {
    val cycle = Timeline.cycleUs(project)
    Group {
        if (Timeline.isStill(project)) {
            Hint("Nada se mueve en este proyecto: se creará un sticker estático, que también puede llevar sonido.", icon = Icons.Rounded.Info)
        } else {
            Hint("La animación dura ${preciseTime(cycle)} s y se repite sola.", icon = Icons.Rounded.Animation)
            if (cycle > WhatsAppRules.MAX_ANIMATION_MS * 1000L) Hint("WhatsApp admite hasta 10 s: se usarán los primeros 10. Para elegir otros, recorta o acelera en el editor.", icon = Icons.Rounded.Info, color = Studio.Graphics)
            Text("Fotogramas por segundo", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
            ChoiceRow(frameRates(project.fps), project.fps, { "$it" }, model::changeFps)
            SwitchRow(SMOOTH_TITLE, settings.smooth, { on -> model.change { it.copy(smooth = on) } }, detail = if (settings.smooth) SMOOTH_ON else SMOOTH_OFF, enabled = settings.autoFit)
        }
        QualitySettings(model, settings, "500 KB")
    }
    Group { SoundSettings(model, project, settings) }
}

@Composable
private fun VideoSettings(model: ExportViewModel, project: StickerProject, settings: ExportSettings) {
    Group {
        Hint("Duración: ${preciseTime(Timeline.totalUs(project))} s" + if (Timeline.audioEndUs(project) > 0) ", con sonido." else ", sin sonido.", icon = Icons.Rounded.Movie)
        Text("Dimensiones (lado corto)", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
        ChoiceRow(listOf(480, 720, 1080), settings.videoSize, { "$it px" }, { size -> model.change { it.copy(videoSize = size) } })
        Text("Fotogramas por segundo", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
        ChoiceRow(listOf(15, 24, 30, 60), settings.videoFps, { "$it" }, { fps -> model.change { it.copy(videoFps = fps) } })
        Text("Compresión", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
        ChoiceRow(VideoQuality.entries, settings.videoQuality, {
            when (it) {
                VideoQuality.COMPACT -> "Pequeño"
                VideoQuality.BALANCED -> "Equilibrada"
                VideoQuality.HIGH -> "Mejor calidad"
            }
        }, { quality -> model.change { it.copy(videoQuality = quality) } })
        if (project.canvas.background == null) {
            Text("Color detrás del sticker", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
            ColorRow(settings.videoBackground, { color -> if (color != null) model.change { it.copy(videoBackground = color) } })
        }
    }
}

// ---- Result ----------------------------------------------------------------------------------------------------------

@Composable
private fun Fact(name: String, value: String, ok: Boolean? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Studio.TextSoft)
        Text(value, style = MaterialTheme.typography.titleSmall)
        if (ok != null) {
            Icon(
                if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.Error, if (ok) "Dentro del límite" else "Supera el límite",
                Modifier.padding(start = 8.dp).size(18.dp), tint = if (ok) Studio.Good else Studio.Danger,
            )
        }
    }
}

@Composable
private fun StickerResult(model: ExportViewModel, project: StickerProject, result: ExportResult.OfSticker, onSaved: (String?) -> Unit) {
    val context = LocalContext.current
    val packs by context.graph.library.packs.collectAsStateWithLifecycle(emptyList())
    val image = result.image
    val existing = model.existing
    var emojis by rememberSaveable { mutableStateOf(existing?.emojis.orEmpty()) }
    var replace by rememberSaveable { mutableStateOf(existing != null) }
    // A sticker that already exists stays in its packs: there is nothing to choose.
    var pack by rememberSaveable { mutableStateOf(project.packId.takeIf { existing == null }) }
    var newPack by rememberSaveable { mutableStateOf<String?>(null) }
    val chosen = packs.firstOrNull { it.pack.id == pack }?.pack
    // Stickers are named after their pack. It can be changed later, in the details of the sticker.
    val name = newPack?.trim()?.ifEmpty { null } ?: chosen?.name ?: existing?.name ?: project.name
    val valid = result.problems.isEmpty()

    Column(Modifier.fillMaxSize().imePadding()) {
        TopBar("Resultado", subtitle = "Así es el archivo final", onBack = model::discard)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Studio.Edge), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StickerPreview(result)
            Group {
                val limit = if (image.animated) WhatsAppRules.ANIMATED_MAX_BYTES else WhatsAppRules.STATIC_MAX_BYTES
                Fact(if (image.animated) "Imagen animada" else "Imagen", "${fileSize(image.webp.size.toLong())} de ${fileSize(limit.toLong())}", image.webp.size <= limit)
                if (image.animated) Fact("Animación", "${preciseTime(image.durationMs * 1000L)} s, ${image.frameCount} fotogramas", image.durationMs <= WhatsAppRules.MAX_ANIMATION_MS)
                result.sound?.let {
                    Fact("Sonido", "${preciseTime(it.durationMs * 1000L)} s, ${fileSize(it.opus.size.toLong())}", it.opus.size <= WhatsAppRules.SOUND_MAX_BYTES && it.durationMs <= WhatsAppRules.SOUND_MAX_MS)
                }
                Fact("Calidad usada", if (image.quality >= 100) "Sin pérdida" else "${image.quality} %")
            }
            val smooth = project.export.smooth
            val fewer = image.animated && image.fps < project.fps
            val notes = buildList {
                if (image.quality < project.export.quality) add("La calidad bajó de ${project.export.quality} a ${image.quality} % para respetar el límite. Menos duración o fotogramas la mejoran.")
                if (fewer) add(
                    "Se usaron ${image.fps} fotogramas por segundo en vez de ${project.fps} " +
                        if (smooth) "porque no caben más, ni con menos calidad. Con menos duración sí cabrían." else "para conservar la nitidez.",
                )
                if (result.sound?.wasCut == true) add("El sonido se cortó a los 10 s que admite WhatsApp.")
                if (result.sound != null) add("La imagen y el sonido son dos archivos: WhatsApp los une al añadir el paquete. En versiones antiguas el sticker se añade sin sonido.")
            }
            notes.forEach { Hint(it, icon = Icons.Rounded.Info, color = Studio.TextSoft) }
            // The other way of fitting, to compare them without going back to the settings.
            if (valid && project.export.autoFit && image.animated && (if (smooth) image.quality < SHARP_QUALITY else fewer)) {
                SoftButton(if (smooth) "Prefiero más nitidez" else "Prefiero más fluidez", {
                    model.change { it.copy(smooth = !smooth) }
                    model.discard()
                    model.generate()
                }, Modifier.fillMaxWidth(), if (smooth) Icons.Rounded.Image else Icons.Rounded.Animation)
            }
            if (!valid) {
                Hint("WhatsApp rechazaría el paquete completo con este archivo. Activa el ajuste automático para corregirlo.", icon = Icons.Rounded.Error, color = Studio.Danger)
                SoftButton("Ajustar automáticamente", {
                    model.change { it.copy(autoFit = true) }
                    model.discard()
                    model.generate()
                }, Modifier.fillMaxWidth(), Icons.Rounded.AutoAwesome)
            } else {
                SectionTitle("Guardar en la biblioteca", Modifier.padding(top = 0.dp))
                if (existing != null) SwitchRow("Reemplazar «${existing.name}»", replace, { replace = it }, detail = "Se actualiza en todos los paquetes donde está")
                Text("Paquete", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
                ChoiceRow(listOf<String?>(null) + packs.map { it.pack.id } + NEW, if (newPack != null) NEW else chosen?.id, { option ->
                    when (option) {
                        null -> if (existing != null && replace && packs.any { pack -> pack.stickers.any { it.id == existing.id } }) "Sin cambios" else "Ninguno por ahora"
                        NEW -> "Paquete nuevo"
                        else -> packs.first { it.pack.id == option }.pack.name
                    }
                }, { option ->
                    newPack = if (option == NEW) newPack.orEmpty() else null
                    pack = option.takeIf { it != NEW }
                })
                newPack?.let { text ->
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    OutlinedTextField(text, { newPack = it.take(80) }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text("Nombre del paquete") }, singleLine = true, shape = MaterialTheme.shapes.medium)
                }
                Hint("Se llamará «$name»", icon = Icons.Rounded.Info)
                Text("Emojis, hasta 3. WhatsApp los usa para encontrar el sticker", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
                EmojiPicker(emojis) { emojis = it }
            }
            Box(Modifier.padding(bottom = 12.dp))
        }
        Row(Modifier.fillMaxWidth().background(Studio.Surface).navigationBarsPadding().padding(Studio.Edge), Arrangement.spacedBy(10.dp)) {
            SoftButton("Compartir", { share(context, result.imageFile, "$name.webp", "image/webp") }, Modifier.weight(1f), Icons.Rounded.IosShare)
            MainButton("Guardar", { model.saveSticker(name, emojis, replace, chosen?.id, newPack, onSaved) }, Modifier.weight(1.3f), Icons.Rounded.SaveAlt, enabled = valid && newPack?.isBlank() != true)
        }
    }
}

private const val NEW = "+"

/** Without the priority for the frames, the quality never goes below this one while there are frames to give up. */
private const val SHARP_QUALITY = 30

/** Behaves as in a chat: it moves by itself and its sound plays when touched. */
@Composable
private fun StickerPreview(result: ExportResult.OfSticker) {
    val sound = rememberSoundPreview()
    var round by remember { mutableIntStateOf(0) }
    var light by remember { mutableStateOf(false) }
    val playing = sound.playing != null
    Box(
        Modifier.fillMaxWidth().aspectRatio(1.35f).clip(MaterialTheme.shapes.large).then(if (light) Modifier.background(Color(0xFFEFEAE2)) else Modifier.checkerboard(12.dp))
            .clickable(enabled = result.soundFile != null) {
                sound.toggle(result, Uri.fromFile(result.soundFile))
                // The animation starts again together with the sound.
                round++
            }.semantics { contentDescription = if (result.soundFile != null) "Tocar para escuchar" else "Sticker terminado" },
        Alignment.Center,
    ) {
        key(round) { AsyncImage(ImageRequest.Builder(LocalContext.current).data(result.imageFile).memoryCacheKey("${result.imageFile.name}#$round").build(), null, Modifier.fillMaxSize().padding(16.dp)) }
        if (result.soundFile != null) {
            Badge(Modifier.align(Alignment.BottomEnd).padding(12.dp), if (playing) "Detener" else "Tócalo para escuchar", if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, Studio.Sound, Studio.SoundDeep)
        }
        Badge(Modifier.align(Alignment.TopEnd).padding(12.dp).clickable { light = !light }, if (light) "Fondo oscuro" else "Fondo claro")
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoResult(model: ExportViewModel, project: StickerProject, result: ExportResult.OfVideo) {
    val context = LocalContext.current
    val player = remember(result) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(result.file)))
            repeatMode = Player.REPEAT_MODE_ONE
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    Column(Modifier.fillMaxSize()) {
        TopBar("Resultado", subtitle = "Así es el archivo final", onBack = model::discard)
        Box(Modifier.weight(1f).fillMaxWidth().padding(Studio.Edge), Alignment.Center) {
            PlayerSurface(
                player,
                Modifier.aspectRatio(project.canvas.width / project.canvas.height).clip(MaterialTheme.shapes.large).clickable { player.playWhenReady = !player.playWhenReady }
                    .semantics { contentDescription = "Reproducir o pausar" },
            )
        }
        Column(Modifier.background(Studio.Surface).navigationBarsPadding().padding(Studio.Edge), Arrangement.spacedBy(12.dp)) {
            Fact("Video MP4", "${fileSize(result.file.length())}, ${preciseTime(Timeline.totalUs(project))} s")
            model.existing?.let { SoftButton("Guardar junto a «${it.name}»", model::attachVideo, Modifier.fillMaxWidth(), Icons.Rounded.AttachFile) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SoftButton("Compartir", { share(context, result.file, "${project.name}.mp4", "video/mp4") }, Modifier.weight(1f), Icons.Rounded.IosShare)
                MainButton("A la galería", model::saveVideoToGallery, Modifier.weight(1.2f), Icons.Rounded.SaveAlt)
            }
        }
    }
}

@Composable
private fun ProjectResult(model: ExportViewModel, result: ExportResult.OfProject, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val save = rememberFileSaver(onMessage)
    Column(Modifier.fillMaxSize()) {
        TopBar("Resultado", onBack = model::discard)
        Column(Modifier.weight(1f).fillMaxWidth().padding(Studio.Edge), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.FolderZip, null, Modifier.size(64.dp), tint = Studio.VioletBright)
            Text(result.file.name, style = MaterialTheme.typography.titleMedium)
            Text(fileSize(result.file.length()), color = Studio.TextSoft)
            Hint("Contiene tus fotos, videos y sonidos, y todas tus ediciones.", Modifier.widthIn(max = 300.dp))
        }
        Box(Modifier.fillMaxWidth().background(Studio.Surface).navigationBarsPadding().padding(Studio.Edge)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SoftButton("Compartir", { Sharing.send(context, result.file, "application/octet-stream", "Compartir el proyecto") }, Modifier.weight(1f), Icons.Rounded.IosShare)
                MainButton("Guardar", { save(result.file) }, Modifier.weight(1.2f), Icons.Rounded.SaveAlt)
            }
        }
    }
}

private fun share(context: Context, file: File, name: String, mime: String) {
    val copy = Sharing.prepare(context, name)
    file.copyTo(copy, overwrite = true)
    Sharing.send(context, copy, mime, "Compartir")
}
