package dev.blakestickeraudio.ui.editor

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BorderStyle
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FlipToBack
import androidx.compose.material.icons.rounded.FlipToFront
import androidx.compose.material.icons.rounded.FormatColorText
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowLeft
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowRight
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.blakestickeraudio.data.newId
import dev.blakestickeraudio.design.ActionRow
import dev.blakestickeraudio.design.EmptyState
import dev.blakestickeraudio.design.MainButton
import dev.blakestickeraudio.design.ProgressOverlay
import dev.blakestickeraudio.design.RoundAction
import dev.blakestickeraudio.design.Sheet
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.TextDialog
import dev.blakestickeraudio.design.ToolButton
import dev.blakestickeraudio.design.checkerboard
import dev.blakestickeraudio.model.FadeSpec
import dev.blakestickeraudio.model.DrawingLayer
import dev.blakestickeraudio.model.ImageLayer
import dev.blakestickeraudio.model.PreviewBackground
import dev.blakestickeraudio.model.SourceKind
import dev.blakestickeraudio.model.TextLayer
import dev.blakestickeraudio.model.Transform
import dev.blakestickeraudio.model.clipOf
import dev.blakestickeraudio.ui.LeaveSheet
import dev.blakestickeraudio.ui.graphViewModel
import dev.blakestickeraudio.ui.importer.ImportPurpose
import dev.blakestickeraudio.ui.importer.Picked
import dev.blakestickeraudio.ui.preciseTime
import dev.blakestickeraudio.ui.settings.label

@Composable
fun EditorScreen(
    id: String, picked: List<Picked>?, pickedFor: ImportPurpose?, onPickedHandled: () -> Unit, onPick: (ImportPurpose) -> Unit,
    onExport: (String) -> Unit, onBack: () -> Unit, onMessage: (String) -> Unit,
) {
    val model = graphViewModel("editor-$id") { graph, context -> EditorViewModel(graph, context, id) }
    val project = model.project
    var exporting by rememberSaveable { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var choosingSound by remember { mutableStateOf(false) }
    val drawing = remember(model.panel == EditorPanel.DRAW) { if (model.panel == EditorPanel.DRAW) DrawingState() else null }
    val context = LocalContext.current
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) model.panel = EditorPanel.RECORD else onMessage("Sin permiso de micrófono no se puede grabar")
    }

    LaunchedEffect(model) { model.messages.collect(onMessage) }
    LaunchedEffect(model.notFound) {
        if (model.notFound) {
            onMessage("El proyecto ya no existe")
            onBack()
        }
    }
    LaunchedEffect(picked, project != null) {
        if (picked != null && project != null) {
            onPickedHandled()
            model.add(picked, pickedFor ?: ImportPurpose.VISUAL)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        model.stopRecording(keep = true)
        model.pause()
        if (!leaving) model.saveNow()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (exporting) {
            exporting = false
            model.returned()
        }
    }
    fun leave(how: (then: () -> Unit) -> Unit) {
        asking = false
        if (!leaving) {
            leaving = true
            how(onBack)
        }
    }
    val close = { if (model.mustAsk) asking = true else leave(model::leave) }
    BackHandler(model.fullEditor == null) {
        when {
            model.recordingSince != null -> model.stopRecording(keep = false)
            model.panel != null -> model.panel = null
            model.selectedId != null -> model.select(null)
            else -> close()
        }
    }

    Box(Modifier.fillMaxSize().background(Studio.Background)) {
        if (project != null) {
            Column(Modifier.fillMaxSize().imePadding()) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().height(58.dp).padding(start = 6.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoundAction(Icons.AutoMirrored.Rounded.ArrowBack, if (model.mustAsk) "Salir" else "Guardar y salir", close)
                    Text(
                        project.name, Modifier.weight(1f).clip(MaterialTheme.shapes.small).clickable { renaming = true }.padding(horizontal = 6.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    RoundAction(Icons.AutoMirrored.Rounded.Undo, "Deshacer", { model.undo() }, enabled = model.undoCount > 0)
                    RoundAction(Icons.AutoMirrored.Rounded.Redo, "Rehacer", { model.redo() }, enabled = model.redoCount > 0)
                    val hasContent = project.clips.isNotEmpty() || project.layers.isNotEmpty()
                    MainButton("Exportar", {
                        model.pause()
                        exporting = true
                        model.saveNow { onExport(id) }
                    }, Modifier.padding(start = 6.dp), enabled = hasContent, compact = true)
                }
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().padding(horizontal = 14.dp, vertical = 6.dp)) {
                    CanvasView(model, drawing, Modifier.fillMaxSize())
                    if (project.clips.isEmpty() && project.layers.isEmpty() && model.panel == null) {
                        EmptyState(Icons.Rounded.AddPhotoAlternate, "Empieza por una imagen", "También puedes escribir un texto o dibujar sobre el lienzo vacío.", Modifier.align(Alignment.Center)) {
                            MainButton("Elegir de la galería", { onPick(if (model.isAnimated) ImportPurpose.VISUAL else ImportPurpose.LAYER) })
                        }
                    }
                }
                Transport(model)
                AnimatedContent(
                    model.panel, Modifier.fillMaxWidth(), label = "panel",
                    transitionSpec = { (fadeIn(tween(160)) + slideInVertically(tween(200)) { it / 8 }) togetherWith fadeOut(tween(90)) },
                ) { panel ->
                    if (panel != null) {
                        PanelHost(model, panel, drawing)
                    } else {
                        Column(Modifier.background(Studio.Surface).navigationBarsPadding()) {
                            if (model.isAnimated) {
                                RangeSection(model, { choosingSound = true })
                            }
                            Tools(model, onPick)
                        }
                    }
                }
            }
        }
        model.fullEditor?.let { FullEditorHost(model, it) }
        model.busy?.let { ProgressOverlay(it.title, it.progress, Modifier.fillMaxSize(), it.cancel) }
    }

    if (asking) LeaveSheet({ asking = false }, { leave(model::discard) }, { leave(model::leave) })
    if (renaming && project != null) {
        TextDialog("Nombre del proyecto", project.name, "Guardar", { renaming = false }, { name ->
            model.edit { it.copy(name = name.trim()) }
            renaming = false
        })
    }
    if (choosingSound) {
        Sheet({ choosingSound = false }, "Añadir sonido") {
            val shown = model.shownClip?.takeIf { it.source.hasAudio && it.source.kind == SourceKind.VIDEO }
            if (shown != null && project?.audio?.none { project.clipOf(it)?.id == shown.clip.id } == true) {
                ActionRow(Icons.Rounded.Movie, "El del video", {
                    choosingSound = false
                    model.addSoundOf(shown.clip, shown.source)
                }, detail = "Sigue siempre a la parte que elijas")
            }
            ActionRow(Icons.Rounded.LibraryMusic, "De tu teléfono", {
                choosingSound = false
                onPick(ImportPurpose.AUDIO)
            }, detail = "Una canción, una nota de voz o el sonido de otro video")
            ActionRow(Icons.Rounded.Mic, "Grabar con el micrófono", {
                choosingSound = false
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    model.panel = EditorPanel.RECORD
                } else {
                    microphone.launch(Manifest.permission.RECORD_AUDIO)
                }
            }, detail = "Tu voz o cualquier sonido de alrededor")
        }
    }
}

/** Play, time and the background used to check the sticker. */
@Composable
private fun Transport(model: EditorViewModel) {
    val project = model.project ?: return
    Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            if (model.isAnimated) {
                Text("${preciseTime(model.playheadUs)} / ${preciseTime(model.totalUs)} s", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft, maxLines = 1)
            } else {
                Text("Vista previa", style = MaterialTheme.typography.titleSmall, color = Studio.TextSoft)
            }
        }
        if (model.isAnimated) {
            val enabled = project.clips.isNotEmpty() || project.layers.isNotEmpty() || project.audio.isNotEmpty()
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(if (enabled) Studio.Text else Studio.SurfaceHighest).clickable(enabled = enabled) { model.togglePlay() }
                    .semantics { contentDescription = if (model.playing) "Pausar" else "Reproducir" },
                Alignment.Center,
            ) { Icon(if (model.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(27.dp), tint = Studio.Background) }
        }
        Row(Modifier.weight(1f), Arrangement.spacedBy(6.dp, Alignment.End), Alignment.CenterVertically) {
            for (option in PreviewBackground.entries) {
                val active = option == project.editor.previewBackground
                Box(
                    Modifier.size(28.dp).clip(CircleShape).clickable { model.setPreviewBackground(option) }.semantics {
                        contentDescription = "Ver sobre fondo: ${option.label}"
                        selected = active
                    },
                    Alignment.Center,
                ) {
                    val fill = when (option) {
                        PreviewBackground.CHECKER -> Modifier.checkerboard(5.dp, Color(0xFF8A8798), Color(0xFF4A4856))
                        PreviewBackground.LIGHT -> Modifier.background(Color.White)
                        PreviewBackground.DARK -> Modifier.background(Color.Black)
                        PreviewBackground.CHAT -> Modifier.background(Color(0xFF12544A))
                    }
                    Box(Modifier.size(22.dp).clip(CircleShape).then(fill).border(if (active) 2.dp else 1.dp, if (active) Studio.VioletBright else Studio.Line, CircleShape))
                }
            }
        }
    }
}

private class Tool(val icon: ImageVector, val label: String, val tint: Color = Studio.Text, val enabled: Boolean = true, val onClick: () -> Unit)

/** Tools for what is selected. With nothing selected, those for the whole sticker. */
@Composable
private fun Tools(model: EditorViewModel, onPick: (ImportPurpose) -> Unit) {
    val project = model.project ?: return
    val animated = model.isAnimated
    fun open(panel: EditorPanel): () -> Unit = { model.panel = panel }
    val delete = Tool(Icons.Rounded.DeleteOutline, "Eliminar", Studio.Danger) { model.deleteSelected() }
    val duplicate = Tool(Icons.Rounded.ContentCopy, "Duplicar") { model.duplicateSelected() }
    val position = Tool(Icons.Rounded.OpenWith, "Posición", onClick = open(EditorPanel.POSITION))
    val border = Tool(Icons.Rounded.BorderStyle, "Borde", if (project.outline.enabled) Studio.VioletBright else Studio.Text) { model.openOutline() }
    fun fade(id: String, fade: FadeSpec) = Tool(Icons.Rounded.Gradient, "Desvanecer", if (fade.amount > 0f) Studio.VioletBright else Studio.Text) {
        model.select(id)
        model.panel = EditorPanel.FADE
    }
    fun background(id: String, removed: Boolean) = Tool(Icons.Rounded.AutoFixHigh, "Quitar fondo", if (removed) Studio.VioletBright else Studio.Text) {
        model.pause()
        model.fullEditor = FullEditor.Background(id)
    }
    fun crop(id: String) = Tool(Icons.Rounded.Crop, "Recortar") { model.fullEditor = FullEditor.Crop(id) }
    val onScreen by remember(model) { derivedStateOf { model.shownClip?.clip } }

    val chosen = model.selection
    val tools: List<Tool> = when (chosen) {
        null -> buildList {
            // The picture has its tools at hand without having to guess that it must be touched first.
            onScreen?.let {
                add(background(it.id, it.maskFile != null || it.frameMasksFile != null))
                add(crop(it.id))
                add(fade(it.id, it.fade))
                add(border)
            }
            if (animated) add(Tool(Icons.Rounded.AddPhotoAlternate, "Añadir", Studio.VioletBright) { onPick(ImportPurpose.VISUAL) })
            add(Tool(Icons.Rounded.TextFields, "Texto", Studio.Graphics) {
                model.addLayer(TextLayer(newId(), "Texto", Transform(cy = 0.8f)))
                model.panel = EditorPanel.STYLE
            })
            if (project.clips.isNotEmpty() || !animated) {
                add(Tool(Icons.Rounded.FlipToFront, if (project.clips.isEmpty()) "Imagen" else "Superponer", Studio.Graphics) { onPick(ImportPurpose.LAYER) })
            }
            add(Tool(Icons.Rounded.Category, "Elementos", Studio.Graphics, onClick = open(EditorPanel.SHAPES)))
            add(Tool(Icons.Rounded.Brush, "Dibujar", Studio.Graphics, onClick = open(EditorPanel.DRAW)))
            if (onScreen == null) add(border)
            if (animated) add(Tool(Icons.Rounded.Repeat, "Bucle y FPS", onClick = open(EditorPanel.ANIMATION)))
            add(Tool(Icons.Rounded.AspectRatio, "Lienzo", onClick = open(EditorPanel.CANVAS)))
        }

        is Selection.Clip -> buildList {
            val clip = chosen.clip
            val still = chosen.source.kind == SourceKind.IMAGE
            add(background(clip.id, clip.maskFile != null || clip.frameMasksFile != null))
            add(crop(clip.id))
            add(fade(clip.id, clip.fade))
            add(border)
            if (animated) add(if (still) Tool(Icons.Rounded.Timer, "Duración", onClick = open(EditorPanel.DURATION)) else Tool(Icons.Rounded.Speed, "Velocidad", onClick = open(EditorPanel.SPEED)))
            add(position)
            add(Tool(Icons.Rounded.Tune, "Ajustes", onClick = open(EditorPanel.COLOR)))
            if (animated) {
                if (!still) {
                    add(Tool(Icons.Rounded.SwapHoriz, "Invertir", if (clip.reversed) Studio.VioletBright else Studio.Text) { model.updateClip(clip.id) { it.copy(reversed = !it.reversed) } })
                    add(Tool(Icons.Rounded.GridView, "Fotogramas") { model.fullEditor = FullEditor.Frames(clip.id) })
                }
                if (project.clips.size > 1) {
                    val index = project.clips.indexOfFirst { it.id == clip.id }
                    add(Tool(Icons.Rounded.KeyboardDoubleArrowLeft, "Antes", enabled = index > 0) { model.moveSelected(-1) })
                    add(Tool(Icons.Rounded.KeyboardDoubleArrowRight, "Después", enabled = index < project.clips.lastIndex) { model.moveSelected(1) })
                }
                add(duplicate)
            }
            add(delete)
        }

        is Selection.Element -> buildList {
            val layer = chosen.layer
            if (layer is TextLayer) add(Tool(Icons.Rounded.FormatColorText, "Editar", Studio.Graphics, onClick = open(EditorPanel.STYLE)))
            if (layer is ImageLayer) {
                add(background(layer.id, layer.maskFile != null))
                add(crop(layer.id))
                add(fade(layer.id, layer.fade))
                add(border)
            } else if (layer !is TextLayer) {
                add(Tool(Icons.Rounded.Brush, if (layer is DrawingLayer) "Color" else "Estilo", Studio.Graphics, onClick = open(EditorPanel.STYLE)))
            }
            add(position)
            if (animated) add(Tool(Icons.Rounded.Animation, "Movimiento", onClick = open(EditorPanel.MOTION)))
            if (project.layers.size > 1) {
                val index = project.layers.indexOfFirst { it.id == layer.id }
                add(Tool(Icons.Rounded.FlipToFront, "Adelante", enabled = index < project.layers.lastIndex) { model.moveSelected(1) })
                add(Tool(Icons.Rounded.FlipToBack, "Atrás", enabled = index > 0) { model.moveSelected(-1) })
            }
            add(duplicate)
            add(delete)
        }

        is Selection.Sound -> buildList {
            val clip = chosen.clip
            add(Tool(Icons.AutoMirrored.Rounded.VolumeUp, "Volumen", onClick = open(EditorPanel.VOLUME)))
            add(Tool(Icons.AutoMirrored.Rounded.VolumeOff, if (clip.muted) "Activar" else "Silenciar", if (clip.muted) Studio.Sound else Studio.Text) { model.updateAudio(clip.id) { it.copy(muted = !it.muted) } })
            // The sound of the video goes at its speed.
            if (project.clipOf(clip) == null) add(Tool(Icons.Rounded.Speed, "Velocidad", onClick = open(EditorPanel.SPEED)))
            add(Tool(Icons.Rounded.SwapVert, "Reemplazar") { onPick(ImportPurpose.REPLACE_AUDIO) })
            add(delete)
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 74.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (chosen != null) {
            Box(
                Modifier.padding(start = 8.dp).width(40.dp).height(60.dp).clip(MaterialTheme.shapes.medium).background(Studio.SurfaceHigh).clickable { model.select(null) }
                    .semantics { contentDescription = "Quitar la selección" },
                Alignment.Center,
            ) { Icon(Icons.Rounded.KeyboardArrowDown, null, tint = Studio.TextSoft) }
        }
        // Each kind of selection starts at the beginning of its own list.
        val scroll = remember(chosen?.let { it::class }) { ScrollState(0) }
        Row(Modifier.weight(1f).horizontalScroll(scroll).padding(horizontal = 6.dp), Arrangement.spacedBy(2.dp)) {
            for (tool in tools) ToolButton(tool.icon, tool.label, tool.onClick, enabled = tool.enabled, tint = tool.tint)
        }
    }
}
