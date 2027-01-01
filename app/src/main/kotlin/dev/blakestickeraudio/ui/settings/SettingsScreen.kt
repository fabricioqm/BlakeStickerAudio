package dev.blakestickeraudio.ui.settings

import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.blakestickeraudio.BuildConfig
import dev.blakestickeraudio.data.AppSettings
import dev.blakestickeraudio.data.Backup
import dev.blakestickeraudio.design.ActionRow
import dev.blakestickeraudio.design.ChoiceRow
import dev.blakestickeraudio.design.Hint
import dev.blakestickeraudio.design.Panel
import dev.blakestickeraudio.design.SectionTitle
import dev.blakestickeraudio.design.Sheet
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.SwitchRow
import dev.blakestickeraudio.design.TextDialog
import dev.blakestickeraudio.design.TopBar
import dev.blakestickeraudio.design.ValueSlider
import dev.blakestickeraudio.graph
import dev.blakestickeraudio.model.PreviewBackground
import dev.blakestickeraudio.model.WhatsAppRules
import dev.blakestickeraudio.ui.SMOOTH_OFF
import dev.blakestickeraudio.ui.SMOOTH_ON
import dev.blakestickeraudio.ui.SMOOTH_TITLE
import dev.blakestickeraudio.ui.SaveCopy
import dev.blakestickeraudio.ui.fileSize
import dev.blakestickeraudio.ui.friendlyDate
import kotlinx.coroutines.launch
import java.time.LocalDate

val PreviewBackground.label: String
    get() = when (this) {
        PreviewBackground.CHECKER -> "Transparente"
        PreviewBackground.LIGHT -> "Claro"
        PreviewBackground.DARK -> "Oscuro"
        PreviewBackground.CHAT -> "Chat"
    }

@Composable
fun SettingsScreen(onMessage: (String) -> Unit, onSaveCopy: (Uri) -> Unit, onRecover: () -> Unit) {
    val context = LocalContext.current
    val graph = context.graph
    val scope = rememberCoroutineScope()
    val stored by graph.settings.settings.collectAsStateWithLifecycle(null)
    val settings = stored ?: return
    var editingName by remember { mutableStateOf(false) }
    var showingLicenses by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var projectBytes by remember { mutableLongStateOf(0) }
    var stickerBytes by remember { mutableLongStateOf(0) }
    var cacheBytes by remember { mutableLongStateOf(0) }
    var copyBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(settings.copyId) { copyBytes = graph.automaticCopy.size() }
    LaunchedEffect(refresh) {
        projectBytes = graph.projects.storageBytes()
        stickerBytes = graph.library.storageBytes()
        cacheBytes = graph.projects.cacheBytes()
    }
    val place = rememberLauncherForActivityResult(SaveCopy()) { uri -> uri?.let(onSaveCopy) }
    fun change(edit: (AppSettings) -> AppSettings) { scope.launch { graph.settings.update(edit) } }

    Column(Modifier.fillMaxSize()) {
        TopBar("Ajustes")
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Studio.Edge)) {
            SectionTitle("Paquetes", Modifier.padding(top = 0.dp))
            Group {
                ActionRow(Icons.Rounded.Person, "Autor", { editingName = true }, detail = "${settings.publisher}. WhatsApp lo muestra en cada paquete nuevo.")
            }

            SectionTitle("Proyectos nuevos")
            Group {
                SwitchRow(
                    "Incluir el sonido de los videos", settings.separateAudio, { on -> change { it.copy(separateAudio = on) } },
                    detail = "También se puede quitar o añadir después en cada sticker.",
                )
                Text("Fotogramas por segundo", style = MaterialTheme.typography.titleMedium)
                ChoiceRow(listOf(10, 12, 15, 20, 24, 30), settings.fps, { "$it" }, { fps -> change { it.copy(fps = fps) } })
                SwitchRow("Borde de sticker", settings.outline, { on -> change { it.copy(outline = on) } })
                if (settings.outline) SavedSlider("Grosor del borde", settings.outlineWidth, 2f..30f, "") { width -> change { it.copy(outlineWidth = width) } }
                Text("Fondo de la vista previa", style = MaterialTheme.typography.titleMedium)
                ChoiceRow(PreviewBackground.entries, settings.previewBackground, { it.label }, { value -> change { it.copy(previewBackground = value) } })
            }

            SectionTitle("Exportación")
            Group {
                SavedSlider("Calidad de los stickers", settings.quality.toFloat(), 20f..100f, " %") { value -> change { it.copy(quality = value.toInt()) } }
                SwitchRow(SMOOTH_TITLE, settings.smooth, { on -> change { it.copy(smooth = on) } }, detail = if (settings.smooth) SMOOTH_ON else SMOOTH_OFF)
                SwitchRow(
                    "Incluir el sonido en WhatsApp", settings.includeSound, { on -> change { it.copy(includeSound = on) } },
                    detail = "Hasta 10 s por sticker. Necesita WhatsApp ${WhatsAppRules.SOUND_MIN_VERSION} o superior.",
                )
                SwitchRow(
                    "Igualar el volumen", settings.normalizeSound, { on -> change { it.copy(normalizeSound = on) } },
                    detail = "Para que ningún sticker suene mucho más fuerte que otro.",
                )
                Text("Tamaño de los videos", style = MaterialTheme.typography.titleMedium)
                ChoiceRow(listOf(480, 720, 1080), settings.videoSize, { "$it px" }, { size -> change { it.copy(videoSize = size) } })
            }

            SectionTitle("Galería")
            Group {
                Text("Columnas", style = MaterialTheme.typography.titleMedium)
                ChoiceRow(listOf(3, 4, 5), settings.galleryColumns, { "$it" }, { columns -> change { it.copy(galleryColumns = columns) } })
            }

            SectionTitle("Almacenamiento")
            Group {
                Fact("Proyectos y originales", fileSize(projectBytes))
                Fact("Stickers", fileSize(stickerBytes))
                ActionRow(Icons.Rounded.CleaningServices, "Vaciar archivos temporales", {
                    scope.launch {
                        graph.projects.clearCache()
                        refresh++
                        onMessage("Archivos temporales eliminados")
                    }
                }, detail = "${fileSize(cacheBytes)}. Se vuelven a crear al abrir un proyecto.")
            }

            SectionTitle("Copia de seguridad")
            Group {
                SwitchRow(
                    "Copia automática", settings.automaticCopy, { on -> change { it.copy(automaticCopy = on) } },
                    detail = "Al salir de la app guarda stickers, sonidos, paquetes y proyectos en Descargas/BlakeStickerAudio. Sigue ahí aunque desinstales la app.",
                )
                if (settings.automaticCopy) {
                    Fact("Última", if (settings.lastCopy > 0 && copyBytes != null) "${friendlyDate(settings.lastCopy)} · ${fileSize(copyBytes!!)}" else "Todavía ninguna")
                    if (settings.copyProblem) Hint("No hay espacio en el teléfono para la copia nueva. Se conserva la anterior.", icon = Icons.Rounded.Warning, color = Studio.Graphics)
                }
                ActionRow(Icons.Rounded.Save, "Guardar una copia ahora", {
                    scope.launch {
                        if (graph.backup.isEmpty()) onMessage("Todavía no hay nada que guardar") else place.launch("BlakeStickerAudio ${LocalDate.now()}.${Backup.EXTENSION}")
                    }
                }, detail = "Donde tú elijas: en Drive, en tu computadora… Última: ${if (settings.lastBackup > 0) friendlyDate(settings.lastBackup).replaceFirstChar { it.lowercase() } else "ninguna"}.")
                ActionRow(Icons.Rounded.SettingsBackupRestore, "Recuperar mis stickers", onRecover, detail = "Desde una copia o desde WhatsApp")
                Hint("Para actualizar no hace falta desinstalar: la versión nueva se instala encima y todo sigue en su sitio. Si la desinstalas, al volver a instalarla toca «Recuperar mis stickers». Los paquetes vuelven siendo los mismos para WhatsApp.")
            }

            SectionTitle("Límites de WhatsApp")
            Group {
                Fact("Sticker estático", "512 × 512, 100 KB")
                Fact("Sticker animado", "512 × 512, 500 KB, 10 s")
                Fact("Sonido por sticker", "256 KB, 10 s")
                Fact("Paquete", "De 3 a 30 stickers")
            }

            SectionTitle("Privacidad")
            Group {
                val online = remember {
                    context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
                        .contains(android.Manifest.permission.INTERNET)
                }
                ActionRow(
                    Icons.Rounded.Shield, if (online) "La app puede conectarse a Internet" else "Todo se queda en tu teléfono", {}, enabled = true,
                    detail = if (online) null else "La app no tiene permiso de Internet. Quitar fondos también funciona sin conexión.",
                )
                ActionRow(
                    Icons.Rounded.VerifiedUser, "Cada archivo se comprueba antes de usarlo", {}, enabled = true,
                    detail = "Las fotos se abren aparte, sin acceso a tus datos, y se guarda una copia limpia: sin nada escondido ni el lugar donde se tomaron.",
                )
            }
            SectionTitle("Acerca de")
            Group { ActionRow(Icons.Rounded.Description, "Licencias de terceros", { showingLicenses = true }, detail = "Tipografías, recorte de fondos y librerías") }
            Text(
                "BlakeStickerAudio ${BuildConfig.VERSION_NAME}. No está afiliada a WhatsApp.",
                Modifier.padding(vertical = 22.dp), style = MaterialTheme.typography.bodySmall, color = Studio.TextFaint,
            )
        }
    }
    if (showingLicenses) Licenses { showingLicenses = false }
    if (editingName) {
        TextDialog("Autor de los paquetes", settings.publisher, "Guardar", { editingName = false }, { name ->
            change { it.copy(publisher = name.trim()) }
            editingName = false
        })
    }
}

private class License(val name: String, val kind: String, val file: String)

private val LICENSES = listOf(
    License("AndroidX, Media3, Kotlin y Coil", "Apache 2.0", "U-2-Net-Apache-2.0.txt"),
    License("U²-Net, recorte rápido de fondos", "Apache 2.0", "U-2-Net-Apache-2.0.txt"),
    License("BiRefNet, recorte preciso de fondos", "MIT", "BiRefNet-MIT.txt"),
    License("ONNX Runtime", "MIT", "ONNXRuntime-MIT.txt"),
    License("Figtree", "SIL Open Font License", "figtree-OFL.txt"),
    License("Anton", "SIL Open Font License", "anton-OFL.txt"),
    License("Bangers", "SIL Open Font License", "bangers-OFL.txt"),
    License("Bebas Neue", "SIL Open Font License", "bebasneue-OFL.txt"),
    License("Fredoka", "SIL Open Font License", "fredoka-OFL.txt"),
    License("Pacifico", "SIL Open Font License", "pacifico-OFL.txt"),
)

@Composable
private fun Licenses(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf<License?>(null) }
    val chosen = open
    if (chosen == null) {
        Sheet(onDismiss, "Licencias de terceros") {
            LICENSES.forEach { ActionRow(Icons.Rounded.Description, it.name, { open = it }, detail = it.kind) }
        }
    } else {
        Sheet({ open = null }, chosen.name) {
            val text = remember(chosen) { context.assets.open(chosen.file).bufferedReader().use { it.readText() } }
            Text(text, style = MaterialTheme.typography.bodySmall, color = Studio.TextSoft)
        }
    }
}

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
    Panel(Modifier.fillMaxWidth()) { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content) }
}

@Composable
private fun Fact(name: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Studio.TextSoft)
        Text(value, style = MaterialTheme.typography.titleSmall)
    }
}

/** Moves freely and is saved once, when released. */
@Composable
private fun SavedSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, unit: String, onSave: (Float) -> Unit) {
    var current by remember(value) { mutableFloatStateOf(value) }
    ValueSlider(label, current, range, { current = it }, text = "${current.toInt()}$unit", onDone = { onSave(current) })
}
