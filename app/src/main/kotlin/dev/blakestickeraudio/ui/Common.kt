package dev.blakestickeraudio.ui

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.blakestickeraudio.Graph
import dev.blakestickeraudio.MainActivity
import dev.blakestickeraudio.graph
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val Spanish: Locale = Locale.forLanguageTag("es")

/** "0:07" for lists. */
fun shortTime(ms: Long): String {
    val seconds = (ms + 500) / 1000
    val s = seconds % 60
    val m = seconds / 60 % 60
    val h = seconds / 3600
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** "07,35" for the editor, where hundredths matter. */
fun preciseTime(us: Long): String {
    val hundredths = (us + 5_000) / 10_000
    val minutes = hundredths / 6000
    return if (minutes > 0) "%d:%02d,%02d".format(minutes, hundredths / 100 % 60, hundredths % 100) else "%d,%02d".format(hundredths / 100, hundredths % 100)
}

/** "0:03,250", to the millisecond. [short] leaves out the decimals that are zero, as in "0:03,5". */
fun exactTime(us: Long, short: Boolean = false): String {
    val ms = (us + 500) / 1000
    val whole = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)
    val rest = "%03d".format(ms % 1000)
    return if (!short) "$whole,$rest" else if (ms % 1000 == 0L) whole else "$whole," + rest.trimEnd('0')
}

/** "1,250 s". */
fun exactSeconds(us: Long): String = ((us + 500) / 1000).let { "%d,%03d s".format(it / 1000, it % 1000) }

fun fileSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${(bytes + 512) / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> String.format(Spanish, "%.1f MB", bytes / 1048576.0)
    else -> String.format(Spanish, "%.2f GB", bytes / 1073741824.0)
}

fun localDate(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

private val dayAndTime = DateTimeFormatter.ofPattern("d 'de' MMMM, HH:mm", Spanish)
private val dayAndYear = DateTimeFormatter.ofPattern("d MMM yyyy", Spanish)

fun friendlyDate(ms: Long): String {
    val moment = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    val today = LocalDate.now()
    return when (moment.toLocalDate()) {
        today -> "Hoy, " + moment.format(DateTimeFormatter.ofPattern("HH:mm"))
        today.minusDays(1) -> "Ayer, " + moment.format(DateTimeFormatter.ofPattern("HH:mm"))
        else -> if (moment.year == today.year) moment.format(dayAndTime) else moment.format(dayAndYear)
    }
}

fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

@Composable
inline fun <reified VM : ViewModel> graphViewModel(key: String? = null, crossinline create: (Graph, Context) -> VM): VM {
    val context = LocalContext.current.applicationContext
    val factory: ViewModelProvider.Factory = remember(key) { viewModelFactory { initializer { create(context.graph, context) } } }
    return viewModel(key = key, factory = factory)
}

object Sharing {
    fun uri(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    /** Place for files that will be handed to another app. Old ones are removed. */
    fun prepare(context: Context, name: String): File {
        val folder = File(context.cacheDir, "shared").apply { mkdirs() }
        val limit = System.currentTimeMillis() - 24 * 3600_000
        folder.listFiles()?.filter { it.lastModified() < limit }?.forEach { it.delete() }
        return File(folder, name.replace(':', '.').replace(Regex("[^\\p{L}\\p{N} ,._()-]"), "_").take(80))
    }

    fun send(context: Context, file: File, mimeType: String, title: String) {
        val uri = uri(context, file)
        val intent = Intent(Intent.ACTION_SEND).setType(mimeType).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri(null, uri)
        val chooser = Intent.createChooser(intent, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // This app also receives files, but not its own.
        chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MainActivity::class.java)))
        context.startActivity(chooser)
    }
}

/** Asks where to keep a file and copies it there, for phones without an app that accepts it. */
@Composable
fun rememberFileSaver(onMessage: (String) -> Unit, mimeType: String = "application/octet-stream"): (File) -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    // The path survives if Android closes the app while the place is being chosen.
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mimeType)) { uri ->
        val file = pending?.let(::File)
        pending = null
        if (uri != null && file != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No se pudo escribir en ese lugar")
                    output.use { target -> file.inputStream().use { it.copyTo(target) } }
                }
                onMessage("Archivo guardado")
            } catch (e: Exception) {
                onMessage(e.readable("No se pudo guardar el archivo"))
            }
        }
    }
    return { file ->
        pending = file.path
        launcher.launch(file.name)
    }
}

/** Plays one sound at a time, for previews outside the editor. */
class SoundPreview(private val context: Context) {
    var playing by mutableStateOf<Any?>(null)
        private set
    private var player: MediaPlayer? = null

    fun toggle(key: Any, uri: Uri) {
        if (playing == key) {
            stop()
            return
        }
        stop()
        player = runCatching {
            MediaPlayer().apply {
                setDataSource(context, uri)
                setOnPreparedListener { it.start() }
                setOnCompletionListener { stop() }
                setOnErrorListener { _, _, _ -> stop(); true }
                prepareAsync()
            }
        }.getOrNull()
        playing = if (player != null) key else null
    }

    fun stop() {
        player?.release()
        player = null
        playing = null
    }
}

@Composable
fun rememberSoundPreview(): SoundPreview {
    val context = LocalContext.current
    val preview = remember { SoundPreview(context) }
    DisposableEffect(preview) { onDispose { preview.stop() } }
    return preview
}

/** Text of an error for the user. Errors of the system or the code itself are not written for people: [default] is shown. */
fun Throwable.readable(default: String): String {
    val text = message.orEmpty()
    return when {
        "ENOSPC" in text -> "No queda espacio en el teléfono"
        this !is IOException && this !is IllegalArgumentException -> default
        text.isEmpty() || '/' in text || "Exception" in text || Regex("\\bE[A-Z]{3,}\\b") in text -> default
        else -> text
    }
}

/** Rates to choose from, with the one in use: that of a GIF can be any. */
fun frameRates(current: Int): List<Int> = (listOf(8, 10, 12, 15, 20, 24, 30) + current).distinct().sorted()

/** What to give up when an animation takes more than WhatsApp admits. The same words wherever it can be chosen. */
const val SMOOTH_TITLE = "Priorizar la fluidez"
const val SMOOTH_ON = "Si pesa de más, baja la calidad de la imagen y conserva los fotogramas"
const val SMOOTH_OFF = "Si pesa de más, quita fotogramas para que la imagen se vea nítida"

/** What is happening while an animation is fitted to the size that WhatsApp admits. */
fun fittingText(attempt: Int): String =
    if (attempt <= 1) "Buscando la mejor calidad que admite WhatsApp" else "Intento $attempt: todavía pesa más de lo que admite WhatsApp"
