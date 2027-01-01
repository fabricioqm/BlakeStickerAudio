package dev.blakestickeraudio.ui.importer

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesomeMotion
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Gif
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.blakestickeraudio.data.GalleryItem
import dev.blakestickeraudio.data.GalleryKind
import dev.blakestickeraudio.design.ActionRow
import dev.blakestickeraudio.design.Badge
import dev.blakestickeraudio.design.ChoiceRow
import dev.blakestickeraudio.design.EmptyState
import dev.blakestickeraudio.design.MainButton
import dev.blakestickeraudio.design.ProgressOverlay
import dev.blakestickeraudio.design.RoundAction
import dev.blakestickeraudio.design.Sheet
import dev.blakestickeraudio.design.SoftButton
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.design.SwitchRow
import dev.blakestickeraudio.design.TopBar
import dev.blakestickeraudio.model.ProjectMode
import dev.blakestickeraudio.ui.SMOOTH_OFF
import dev.blakestickeraudio.ui.SMOOTH_ON
import dev.blakestickeraudio.ui.SMOOTH_TITLE
import dev.blakestickeraudio.ui.Spanish
import dev.blakestickeraudio.ui.count
import dev.blakestickeraudio.ui.friendlyDate
import dev.blakestickeraudio.ui.graphViewModel
import dev.blakestickeraudio.ui.rememberSoundPreview
import dev.blakestickeraudio.ui.shortTime
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.TextStyle
import kotlin.math.roundToInt

private enum class Access { NONE, PARTIAL, FULL }

private fun permissionsFor(sounds: Boolean): Array<String> = when {
    Build.VERSION.SDK_INT < 33 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    sounds -> arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
    Build.VERSION.SDK_INT >= 34 -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    else -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
}

private fun accessTo(context: Context, sounds: Boolean): Access {
    fun granted(name: String) = ContextCompat.checkSelfPermission(context, name) == PackageManager.PERMISSION_GRANTED
    return when {
        Build.VERSION.SDK_INT < 33 -> if (granted(Manifest.permission.READ_EXTERNAL_STORAGE)) Access.FULL else Access.NONE
        sounds -> if (granted(Manifest.permission.READ_MEDIA_AUDIO)) Access.FULL else Access.NONE
        granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO) -> Access.FULL
        Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> Access.PARTIAL
        else -> Access.NONE
    }
}

/**
 * Gallery to start a sticker or to add files to the open project.
 *
 * @param onPicked receives the files when they are for an existing project
 */
@Composable
fun ImportScreen(
    purpose: ImportPurpose, columns: Int, onOpenProject: (String) -> Unit, onPicked: (List<Picked>) -> Unit, onMessage: (String) -> Unit,
    modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, incoming: List<Uri> = emptyList(), onIncomingHandled: () -> Unit = {},
    /** Pack for the sticker that will be created. */
    packId: String? = null,
    /** Receives the stickers already finished, when one was made from each picture. */
    onStickers: (List<String>) -> Unit = {},
) {
    val model = graphViewModel("import-$purpose-$packId") { graph, context -> ImportViewModel(graph, context, purpose, packId) }
    val context = LocalContext.current
    val filter by model.filter.collectAsStateWithLifecycle()
    val entries by model.entries.collectAsStateWithLifecycle()
    val selection by model.selection.collectAsStateWithLifecycle()
    val work by model.work.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    val toDecide by model.toDecide.collectAsStateWithLifecycle()
    val sounds = filter == GalleryFilter.SOUNDS
    var access by remember(sounds) { mutableStateOf(accessTo(context, sounds)) }
    var asked by remember { mutableStateOf(false) }

    LifecycleResumeEffect(sounds) {
        access = accessTo(context, sounds)
        model.permissionsChanged(access != Access.NONE)
        onPauseOrDispose {}
    }
    LaunchedEffect(message) {
        message?.let {
            onMessage(it)
            model.message.value = null
        }
    }

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        access = accessTo(context, sounds)
        model.permissionsChanged(access != Access.NONE)
    }

    /** Leaving this screen before it has shown its message would lose it. */
    fun leave(then: () -> Unit) {
        model.message.getAndUpdate { null }?.let(onMessage)
        then()
    }
    val openProject: (String) -> Unit = { id -> leave { onOpenProject(id) } }

    fun use(choices: List<Choice>) = if (purpose.createsProject) model.decide(choices, openProject) else onPicked(choices.map { Picked(it.uri) })

    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val chosen = uris.take(if (purpose.multiple) ImportViewModel.MAX_FILES else 1)
            if (purpose.createsProject) model.decideFiles(chosen, typesOf(context, chosen), openProject) else onPicked(chosen.map(::Picked))
        }
    }
    LaunchedEffect(incoming) {
        if (incoming.isNotEmpty()) {
            model.decideFiles(incoming, typesOf(context, incoming), openProject)
            onIncomingHandled()
        }
    }
    BackHandler(selection.isNotEmpty()) { model.clearSelection() }

    Box(modifier.fillMaxSize().background(Studio.Background)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(if (packId != null) "Añadir al paquete" else purpose.title, onBack = onBack) {
                RoundAction(Icons.Rounded.FolderOpen, "Buscar en archivos", { files.launch(mimeTypes(purpose)) })
            }
            if (purpose.filters.size > 1) {
                ChoiceRow(
                    purpose.filters, filter, { it.label }, { model.filter.value = it }, Modifier.padding(bottom = 6.dp),
                    PaddingValues(horizontal = Studio.Edge),
                )
            }
            when {
                access == Access.NONE -> EmptyState(
                    if (sounds) Icons.Rounded.GraphicEq else Icons.Rounded.PhotoLibrary,
                    if (sounds) "Tus sonidos" else "Tus fotos y videos",
                    "Permite el acceso para verlos aquí. Nada sale de tu teléfono: la app no tiene conexión a Internet.",
                    Modifier.padding(top = 40.dp),
                ) {
                    MainButton(if (asked) "Abrir ajustes del permiso" else "Permitir acceso", {
                        if (asked) {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                        } else {
                            ask.launch(permissionsFor(sounds))
                        }
                    }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    SoftButton("Elegir archivos sueltos", { files.launch(mimeTypes(purpose)) }, Modifier.fillMaxWidth(), Icons.Rounded.FolderOpen)
                }

                entries == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = Studio.VioletBright) }

                entries!!.isEmpty() -> EmptyState(
                    if (sounds) Icons.Rounded.GraphicEq else Icons.Rounded.PhotoLibrary, "Aquí no hay nada todavía",
                    if (access == Access.PARTIAL) "Solo diste acceso a algunos archivos." else "Prueba con otro filtro o busca en tus carpetas.",
                    Modifier.padding(top = 40.dp),
                ) {
                    SoftButton(
                        if (access == Access.PARTIAL) "Elegir más" else "Buscar en archivos",
                        { if (access == Access.PARTIAL) ask.launch(permissionsFor(false)) else files.launch(mimeTypes(purpose)) }, icon = Icons.Rounded.FolderOpen,
                    )
                }

                sounds -> SoundList(entries!!, selection, model::toggle)

                else -> PhotoGrid(entries!!, selection, columns, onTap = { model.toggle(it) }) {
                    if (access == Access.PARTIAL) {
                        Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Acceso solo a algunos archivos", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Studio.TextFaint)
                            SoftButton("Elegir más", { ask.launch(permissionsFor(false)) }, compact = true)
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            selection.isNotEmpty(), Modifier.align(Alignment.BottomCenter), enter = slideInVertically { it }, exit = slideOutVertically { it },
        ) {
            Row(
                Modifier.fillMaxWidth().background(Studio.Surface).then(if (onBack != null) Modifier.navigationBarsPadding() else Modifier)
                    .padding(start = 8.dp, end = Studio.Edge, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundAction(Icons.Rounded.Close, "Quitar selección", model::clearSelection)
                Text(count(selection.size, "elegido", "elegidos"), Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleMedium)
                MainButton(if (purpose.createsProject) "Crear sticker" else "Añadir", { use(selection) }, compact = true)
            }
        }

        work?.let { ProgressOverlay(it.title, it.progress, Modifier.fillMaxSize(), onCancel = model::cancelWork, detail = it.detail) }
    }

    toDecide?.let { decision ->
        val picks = decision.picks
        val gifs = decision.gifs > 0
        val title = when {
            gifs && picks.size == 1 -> "¿Cómo lo convertimos en sticker?"
            gifs -> "¿Qué hacemos con los ${picks.size} archivos?"
            ImportViewModel.Outcome.ANIMATED in decision.outcomes -> "¿Qué quieres crear?"
            else -> "¿Qué hacemos con las ${picks.size} imágenes?"
        }
        val preferred by model.smooth.collectAsStateWithLifecycle(false)
        var changed by remember(decision) { mutableStateOf<Boolean?>(null) }
        val smooth = changed ?: preferred
        Sheet({ model.toDecide.value = null }, title) {
            for (outcome in decision.outcomes) when (outcome) {
                ImportViewModel.Outcome.EACH -> ActionRow(
                    if (picks.size == 1) Icons.Rounded.Gif else Icons.Rounded.GridView,
                    if (picks.size == 1) "Convertirlo tal cual" else if (gifs) "Un sticker por archivo" else "Un sticker por imagen",
                    { model.createEach(picks, smooth) { made -> leave { onStickers(made) } } },
                    detail = when {
                        picks.size == 1 -> "Entero, sin recortar ni añadir nada"
                        gifs -> "Crea ${picks.size} stickers. Los GIF, enteros y tal como son."
                        else -> "Crea ${picks.size} stickers${if (packId != null) " en este paquete" else ""}. Después puedes editar cada uno."
                    },
                )

                ImportViewModel.Outcome.STILL -> ActionRow(
                    Icons.Rounded.Image, if (picks.size > 1) "Juntarlas en un solo sticker" else "Sticker estático", { model.create(ProjectMode.STATIC, picks, openProject) },
                    detail = if (picks.size == 1) "Una imagen fija, sin sonido" else "Abre el estudio con las ${picks.size} imágenes para colocarlas",
                )

                ImportViewModel.Outcome.ANIMATED -> ActionRow(
                    if (gifs && picks.size == 1) Icons.Rounded.Edit else Icons.Rounded.AutoAwesomeMotion,
                    if (!gifs) "Sticker animado y multimedia" else if (picks.size == 1) "Editarlo en el estudio" else "Juntarlos en un solo sticker animado",
                    { model.create(ProjectMode.ANIMATED, picks, openProject) },
                    detail = when {
                        gifs && picks.size == 1 -> "Para elegir una parte, quitar el fondo o añadir texto y sonido"
                        gifs -> "Abre el estudio con los ${picks.size}, uno detrás de otro"
                        picks.size == 1 -> "Con movimiento, texto animado o sonido"
                        else -> "Una animación con las ${picks.size} imágenes, y sonido si quieres"
                    },
                )
            }
            if (gifs) SwitchRow(SMOOTH_TITLE, smooth, { changed = it }, Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp), detail = if (smooth) SMOOTH_ON else SMOOTH_OFF)
        }
    }
}

private fun typesOf(context: Context, uris: List<Uri>) = uris.map { context.contentResolver.getType(it).orEmpty() }

private fun mimeTypes(purpose: ImportPurpose): Array<String> = when (purpose) {
    ImportPurpose.ANY, ImportPurpose.ANIMATED -> arrayOf("image/*", "video/*", "audio/*")
    ImportPurpose.STATIC, ImportPurpose.LAYER -> arrayOf("image/*")
    ImportPurpose.VISUAL -> arrayOf("image/*", "video/*")
    ImportPurpose.AUDIO, ImportPurpose.REPLACE_AUDIO -> arrayOf("audio/*", "video/*")
}

@Composable
private fun PhotoGrid(
    entries: List<GalleryEntry>, selection: List<Choice>, columns: Int, onTap: (GalleryItem) -> Unit, header: @Composable () -> Unit,
) {
    val state = rememberLazyGridState()
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            GridCells.Fixed(columns), Modifier.fillMaxSize(), state, contentPadding = PaddingValues(start = 6.dp, end = 6.dp, bottom = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) { header() }
            items(
                entries,
                key = { if (it is GalleryEntry.Item) it.item.uri.toString() else (it as GalleryEntry.Day).date.toString() },
                span = { GridItemSpan(if (it is GalleryEntry.Day) maxLineSpan else 1) },
                contentType = { it is GalleryEntry.Day },
            ) { entry ->
                when (entry) {
                    is GalleryEntry.Day -> DayHeader(entry)
                    is GalleryEntry.Item -> Thumbnail(entry.item, selection.indexOfFirst { it.uri == entry.item.uri }, columns) { onTap(entry.item) }
                }
            }
        }
        FastScroller(state, entries, Modifier.align(Alignment.TopEnd))
    }
}

/** Large day number with its month and weekday, like a printed calendar. */
@Composable
private fun DayHeader(day: GalleryEntry.Day) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 10.dp, top = 22.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${day.date.dayOfMonth}", fontSize = 32.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            val month = day.date.month.getDisplayName(TextStyle.FULL, Spanish).replaceFirstChar { it.uppercase() }
            Text(
                if (day.date.year == LocalDate.now().year) month else "$month ${day.date.year}",
                style = MaterialTheme.typography.titleSmall, color = Studio.VioletBright,
            )
            Text(
                when (day.date) {
                    LocalDate.now() -> "Hoy"
                    LocalDate.now().minusDays(1) -> "Ayer"
                    else -> day.date.dayOfWeek.getDisplayName(TextStyle.FULL, Spanish).replaceFirstChar { it.uppercase() }
                },
                style = MaterialTheme.typography.bodySmall, color = Studio.TextFaint,
            )
        }
        Text("${day.count}", style = MaterialTheme.typography.titleSmall, color = Studio.TextFaint)
    }
}

@Composable
private fun Thumbnail(item: GalleryItem, order: Int, columns: Int, onTap: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier.aspectRatio(1f).clip(shape).background(Studio.Surface).clickable(onClick = onTap)
            .semantics { contentDescription = "${item.name}, ${friendlyDate(item.dateMs)}" },
    ) {
        AsyncImage(GalleryThumbnail(item.uri), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        when (item.kind) {
            GalleryKind.VIDEO -> Badge(Modifier.align(Alignment.BottomEnd).padding(5.dp), shortTime(item.durationMs), Icons.Rounded.PlayArrow, Studio.VioletBright)
            GalleryKind.GIF -> Badge(Modifier.align(Alignment.BottomEnd).padding(5.dp), "GIF", color = Studio.VioletBright)
            else -> Unit
        }
        if (order >= 0) {
            Box(Modifier.fillMaxSize().background(Studio.Violet.copy(alpha = 0.32f)).border(3.dp, Studio.VioletBright, shape))
            Box(Modifier.padding(6.dp).size(24.dp).clip(CircleShape).background(Studio.Violet).align(Alignment.TopStart), Alignment.Center) {
                Text("${order + 1}", style = MaterialTheme.typography.labelMedium, color = Color.White)
            }
        }
    }
}

@Composable
private fun FastScroller(state: LazyGridState, entries: List<GalleryEntry>, modifier: Modifier) {
    if (entries.size < 80) return
    val scope = rememberCoroutineScope()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val travel = with(LocalDensity.current) { (maxHeight - 150.dp).toPx() }
        var dragged by remember { mutableFloatStateOf(-1f) }
        val fraction by remember(entries) {
            derivedStateOf { if (dragged >= 0) dragged else (state.firstVisibleItemIndex.toFloat() / (entries.size - 1)).coerceIn(0f, 1f) }
        }
        Box(
            Modifier.align(Alignment.TopEnd).offset { androidx.compose.ui.unit.IntOffset(0, (fraction * travel).roundToInt()) }
                .size(width = 30.dp, height = 48.dp).clip(RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp)).background(Studio.SurfaceHighest)
                .pointerInput(entries) {
                    detectVerticalDragGestures(
                        onDragStart = { dragged = fraction }, onDragEnd = { dragged = -1f }, onDragCancel = { dragged = -1f },
                    ) { change, amount ->
                        change.consume()
                        dragged = (dragged + amount / travel).coerceIn(0f, 1f)
                        scope.launch { state.scrollToItem((dragged * (entries.size - 1)).toInt()) }
                    }
                }.semantics { contentDescription = "Desplazamiento rápido" },
            Alignment.Center,
        ) { Icon(Icons.Rounded.UnfoldMore, null, Modifier.size(20.dp), tint = Studio.Text) }
    }
}

@Composable
private fun SoundList(entries: List<GalleryEntry>, selection: List<Choice>, onTap: (GalleryItem) -> Unit) {
    val preview = rememberSoundPreview()
    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 96.dp)) {
        items(entries.size, key = { (entries[it] as? GalleryEntry.Item)?.item?.uri.toString() + it }) { index ->
            val item = (entries[index] as? GalleryEntry.Item)?.item ?: return@items
            val chosen = selection.any { it.uri == item.uri }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(MaterialTheme.shapes.medium)
                    .background(if (chosen) Studio.SoundDeep else Studio.Surface).clickable { onTap(item) }.padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val playing = preview.playing == item.uri
                Box(
                    Modifier.size(46.dp).clip(MaterialTheme.shapes.small).background(Studio.SoundDeep).clickable { preview.toggle(item.uri, item.uri) },
                    Alignment.Center,
                ) {
                    Icon(if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, if (playing) "Detener" else "Escuchar", tint = Studio.Sound)
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(item.detail ?: friendlyDate(item.dateMs), style = MaterialTheme.typography.bodySmall, color = Studio.TextFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(shortTime(item.durationMs), style = MaterialTheme.typography.titleSmall, color = if (chosen) Studio.Sound else Studio.TextSoft)
                Spacer(Modifier.width(6.dp))
            }
        }
    }
}
