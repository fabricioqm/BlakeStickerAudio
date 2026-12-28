package dev.blakestickeraudio.ui.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.blakestickeraudio.design.MainButton
import dev.blakestickeraudio.design.Panel
import dev.blakestickeraudio.design.SectionTitle
import dev.blakestickeraudio.design.SoftButton
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.TopBar
import dev.blakestickeraudio.design.checkerboard
import dev.blakestickeraudio.design.waveform
import dev.blakestickeraudio.graph
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.ui.importer.ImportPurpose
import dev.blakestickeraudio.ui.projects.ProjectRow
import dev.blakestickeraudio.ui.readable
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sin

/** The two ways to start, clearly apart. */
@Composable
fun StudioScreen(onOpenProject: (String) -> Unit, onPick: (ImportPurpose) -> Unit, onMessage: (String) -> Unit) {
    val graph = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    val projects by graph.projects.projects.collectAsStateWithLifecycle(emptyList())

    fun blank(mode: ProjectMode) {
        scope.launch {
            runCatching { graph.factory.create(mode, emptyList()).project.id }.onSuccess(onOpenProject).onFailure { onMessage(it.readable("No se pudo crear")) }
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar("Estudio")
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Studio.Edge), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ModeCard(
                "Sticker estático", "Una o varias imágenes con fondo transparente, texto, dibujos y borde. Un GIF se convierte entero, sin editarlo.", "PNG, JPG, WebP y GIF", "Elegir imágenes",
                { onPick(ImportPurpose.STATIC) }, { blank(ProjectMode.STATIC) },
            ) { StillArt() }
            ModeCard(
                "Sticker animado y multimedia", "Con GIF, videos o varias imágenes, y el sonido que quieras.", "GIF, MP4, WebM, WebP, imágenes y audio",
                "Elegir archivos", { onPick(ImportPurpose.ANIMATED) }, { blank(ProjectMode.ANIMATED) },
            ) { TracksArt() }
            projects.firstOrNull()?.let {
                SectionTitle("Seguir editando", Modifier.padding(top = 0.dp))
                ProjectRow(it, { onOpenProject(it.id) }, null)
            }
            Box(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ModeCard(title: String, text: String, formats: String, action: String, onPick: () -> Unit, onBlank: () -> Unit, art: @Composable () -> Unit) {
    Panel(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(116.dp).background(Studio.SurfaceHigh).clickable(onClick = onPick), Alignment.Center) { art() }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = Studio.TextSoft)
            Text(formats, style = MaterialTheme.typography.bodySmall, color = Studio.TextFaint)
            Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(10.dp)) {
                MainButton(action, onPick, Modifier.weight(1.35f), compact = true)
                SoftButton("En blanco", onBlank, Modifier.weight(1f), compact = true)
            }
        }
    }
}

/** A cut-out picture surrounded by its tools. */
@Composable
private fun StillArt() {
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
        SmallTile(Icons.Rounded.TextFields, Studio.Graphics, Studio.GraphicsDeep)
        Box(Modifier.size(84.dp).clip(MaterialTheme.shapes.medium).checkerboard(8.dp, Color(0xFF3A3A46), Color(0xFF2C2C36)), Alignment.Center) {
            Icon(Icons.Rounded.Image, null, Modifier.size(42.dp), tint = Studio.VioletBright)
        }
        SmallTile(Icons.Rounded.Draw, Studio.Graphics, Studio.GraphicsDeep)
    }
}

@Composable
private fun SmallTile(icon: ImageVector, color: Color, background: Color) {
    Box(Modifier.size(46.dp).clip(MaterialTheme.shapes.small).background(background), Alignment.Center) { Icon(icon, null, Modifier.size(24.dp), tint = color) }
}

/** The editor's separate tracks, in miniature: picture above, sound below. */
@Composable
private fun TracksArt() {
    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Movie, null, Modifier.size(22.dp), tint = Studio.VioletBright)
            for (weight in listOf(1.6f, 1f, 1.3f)) {
                Box(Modifier.weight(weight).height(38.dp).clip(MaterialTheme.shapes.extraSmall).background(Studio.Violet.copy(alpha = 0.35f + weight / 5)))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.GraphicEq, null, Modifier.size(22.dp), tint = Studio.Sound)
            Box(Modifier.weight(1f).height(38.dp).clip(MaterialTheme.shapes.extraSmall).background(Studio.SoundDeep).padding(horizontal = 6.dp)) {
                val peaks = FloatArray(90) { 0.15f + 0.8f * abs(sin(it * 0.31f) * sin(it * 0.083f + 0.6f)) }
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) { waveform(peaks, Studio.Sound) }
            }
        }
    }
}
