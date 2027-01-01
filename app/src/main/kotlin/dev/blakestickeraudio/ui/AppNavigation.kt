package dev.blakestickeraudio.ui

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.blakestickeraudio.Incoming
import dev.blakestickeraudio.data.AppSettings
import dev.blakestickeraudio.data.Backup
import dev.blakestickeraudio.data.ProjectSummary
import dev.blakestickeraudio.design.ConfirmDialog
import dev.blakestickeraudio.design.ProgressOverlay
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.graph
import dev.blakestickeraudio.ui.editor.EditorScreen
import dev.blakestickeraudio.ui.export.ExportScreen
import dev.blakestickeraudio.ui.importer.ImportPurpose
import dev.blakestickeraudio.ui.importer.ImportScreen
import dev.blakestickeraudio.ui.importer.Picked
import dev.blakestickeraudio.ui.importer.StickerBatch
import dev.blakestickeraudio.ui.library.LibraryScreen
import dev.blakestickeraudio.ui.library.PackScreen
import dev.blakestickeraudio.ui.projects.ProjectsScreen
import dev.blakestickeraudio.ui.settings.SettingsScreen
import dev.blakestickeraudio.ui.studio.StudioScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

private enum class Tab(val route: String, val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    LIBRARY("library", "Biblioteca", Icons.Outlined.EmojiEmotions, Icons.Rounded.EmojiEmotions),
    STUDIO("studio", "Estudio", Icons.Outlined.AutoFixHigh, Icons.Rounded.AutoFixHigh),
    PROJECTS("projects", "Proyectos", Icons.Outlined.FolderCopy, Icons.Rounded.FolderCopy),
    IMPORT("import", "Importar", Icons.Outlined.AddPhotoAlternate, Icons.Rounded.AddPhotoAlternate),
    SETTINGS("settings", "Ajustes", Icons.Outlined.Tune, Icons.Rounded.Tune),
}

/** Files chosen in the gallery travel back to the editor under this key. */
private const val PICKED = "picked"
private const val PICKED_FOR = "picked_for"

/** The gallery, with the pack for the new sticker when it is opened from one. */
private const val PICK = "pick/{purpose}?pack={pack}"

@Composable
fun AppNavigation(incoming: MutableStateFlow<Incoming?>) {
    val navigation = rememberNavController()
    val context = LocalContext.current
    val graph = context.graph
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val settings by graph.settings.settings.collectAsStateWithLifecycle(AppSettings())
    val entry by navigation.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val tab = Tab.entries.firstOrNull { it.route == route }
    var shared by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var task by remember { mutableStateOf<Task?>(null) }
    var recovering by remember { mutableStateOf(false) }
    /** Stickers just made from several pictures: the library shows them selected, ready to go into a pack. */
    var created by remember { mutableStateOf<List<String>>(emptyList()) }
    var received by remember { mutableStateOf<Uri?>(null) }
    var halfway by remember { mutableStateOf<List<ProjectSummary>>(emptyList()) }
    // When Android brings the app back as it was, the editor is still open.
    var started by rememberSaveable { mutableStateOf(false) }

    val message: (String) -> Unit = { text ->
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }
    val openEditor: (String) -> Unit = { navigation.navigate("editor/$it") { launchSingleTop = true } }
    val openPack: (String) -> Unit = { navigation.navigate("pack/$it") { launchSingleTop = true } }
    val showStickers: (List<String>) -> Unit = {
        created = it
        navigation.toTab(Tab.LIBRARY)
    }
    /** Something that takes a while and does not depend on the screen that is open. */
    fun run(title: String, error: String, block: suspend (report: (String?, Float, String?) -> Unit) -> Unit) {
        scope.launch {
            val job = coroutineContext.job
            task = Task(title, -1f, null, job)
            try {
                block { name, progress, detail -> task = Task(name ?: title, progress, detail, job) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(e.readable(error))
            } finally {
                task = null
            }
        }
    }
    val importDocument: (Uri) -> Unit = { uri ->
        run("Importando", "No se pudo abrir el archivo") { report ->
            when (val result = Documents.import(context, graph, uri) { report("Restaurando la copia", it, null) }) {
                is Documents.Result.Project -> openEditor(result.id)
                is Documents.Result.Pack -> {
                    openPack(result.id)
                    message("Paquete importado")
                }
                is Documents.Result.Copy -> {
                    navigation.toTab(Tab.LIBRARY)
                    message(described(result.restored))
                }
            }
        }
    }
    val saveCopy: (Uri) -> Unit = { uri ->
        run("Guardando la copia", "No se pudo guardar la copia") { report ->
            val saved = Documents.saveBackup(context, graph, uri) { report(null, it, null) }
            message("Copia guardada: ${contents(saved)}")
        }
    }
    val recoverStickers: (List<Uri>) -> Unit = { uris ->
        val picks = uris.take(MAX_RECOVERED).map(::Picked)
        run("Recuperando", "No se pudieron recuperar") { report ->
            val made = StickerBatch(graph, context.applicationContext).create(picks, null, finished = true) { step ->
                report("Recuperando ${step.index + 1} de ${picks.size}", step.whole, if (step.attempt > 1) fittingText(step.attempt) else null)
            }
            showStickers(made.stickers)
            message(buildString {
                append(if (made.stickers.size == 1) "1 sticker recuperado" else "${made.stickers.size} stickers recuperados")
                if (made.failures.isNotEmpty()) append(". ${count(made.failures.size, "no se pudo abrir", "no se pudieron abrir")}")
                if (uris.size > picks.size) append(". Se recuperan $MAX_RECOVERED cada vez: repite con los demás")
                append(".")
            })
        }
    }

    LaunchedEffect(Unit) {
        incoming.collect { item ->
            when (item) {
                is Incoming.Media -> {
                    shared = item.uris
                    navigation.toTab(Tab.IMPORT)
                }
                is Incoming.Document -> received = item.uri
                null -> return@collect
            }
            incoming.value = null
        }
    }

    LaunchedEffect(Unit) {
        if (!started) halfway = graph.projects.leftHalfway()
        started = true
    }

    Box(Modifier.fillMaxSize().background(Studio.Background)) {
        Column(Modifier.fillMaxSize()) {
            NavHost(
                navigation, Tab.LIBRARY.route, Modifier.weight(1f),
                enterTransition = { if (targetState.isTab) fadeIn(tween(160)) else slideInHorizontally(tween(260)) { it / 5 } + fadeIn(tween(200)) },
                exitTransition = { fadeOut(tween(140)) },
                popEnterTransition = { fadeIn(tween(180)) },
                popExitTransition = { if (initialState.isTab) fadeOut(tween(140)) else slideOutHorizontally(tween(220)) { it / 5 } + fadeOut(tween(160)) },
            ) {
                composable(Tab.LIBRARY.route) {
                    LibraryScreen(openPack, openEditor, onCreate = { navigation.toTab(Tab.STUDIO) }, onImport = importDocument, onMessage = message, created = created, onCreatedShown = { created = emptyList() }, onRecover = { recovering = true })
                }
                composable(Tab.STUDIO.route) {
                    StudioScreen(onOpenProject = openEditor, onPick = { navigation.navigate("pick/$it") }, onMessage = message)
                }
                composable(Tab.PROJECTS.route) {
                    ProjectsScreen(openEditor, onCreate = { navigation.toTab(Tab.STUDIO) }, onImport = importDocument, onMessage = message)
                }
                composable(Tab.IMPORT.route) {
                    ImportScreen(
                        ImportPurpose.ANY, settings.galleryColumns, openEditor, {}, message, incoming = shared, onIncomingHandled = { shared = emptyList() },
                        onStickers = showStickers,
                    )
                }
                composable(Tab.SETTINGS.route) { SettingsScreen(message, saveCopy, onRecover = { recovering = true }) }
                composable(PICK, listOf(navArgument("pack") { nullable = true })) { entry ->
                    val purpose = ImportPurpose.valueOf(entry.arguments?.getString("purpose") ?: ImportPurpose.ANY.name)
                    val pack = entry.arguments?.getString("pack")
                    ImportScreen(
                        purpose, settings.galleryColumns,
                        onOpenProject = { id -> navigation.navigate("editor/$id") { popUpTo(PICK) { inclusive = true } } },
                        onPicked = { picks ->
                            navigation.previousBackStackEntry?.savedStateHandle?.let {
                                it[PICKED_FOR] = purpose.name
                                it[PICKED] = Picked.encode(picks)
                            }
                            navigation.popBackStack()
                        },
                        onMessage = message, onBack = { navigation.popBackStack() }, packId = pack,
                        onStickers = { stickers ->
                            navigation.popBackStack()
                            // Opened from a pack, they are already in it.
                            if (pack == null) showStickers(stickers)
                        },
                    )
                }
                composable("pack/{id}") { entry ->
                    val id = entry.arguments?.getString("id").orEmpty()
                    PackScreen(id, onBack = { navigation.popBackStack() }, onCreate = { navigation.navigate("pick/${ImportPurpose.ANY}?pack=$id") }, openEditor, message)
                }
                composable("editor/{id}") { entry ->
                    val picked by entry.savedStateHandle.getStateFlow<String?>(PICKED, null).collectAsStateWithLifecycle()
                    EditorScreen(
                        entry.arguments?.getString("id").orEmpty(),
                        picked = picked?.let { Picked.decode(it) },
                        pickedFor = entry.savedStateHandle.get<String>(PICKED_FOR)?.let(ImportPurpose::valueOf),
                        onPickedHandled = { entry.savedStateHandle[PICKED] = null },
                        onPick = { navigation.navigate("pick/$it") },
                        onExport = { navigation.navigate("export/$it") { launchSingleTop = true } },
                        onBack = { navigation.popBackStack() }, onMessage = message,
                    )
                }
                composable("export/{id}") { entry ->
                    ExportScreen(
                        entry.arguments?.getString("id").orEmpty(), onBack = { navigation.popBackStack() },
                        onOpenPack = { id -> navigation.navigate("pack/$id") { popUpTo(Tab.LIBRARY.route) } },
                        onFinished = { navigation.popBackStack(Tab.LIBRARY.route, inclusive = false) }, onMessage = message,
                    )
                }
            }
            AnimatedVisibility(tab != null, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                BottomBar(tab ?: Tab.LIBRARY) { navigation.toTab(it) }
            }
        }
        // Messages never cover the controls of the screen: the editor has them at the bottom, and the library, "Crear sticker".
        val place = when (route) {
            "editor/{id}" -> Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp)
            Tab.LIBRARY.route -> Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 146.dp)
            "pack/{id}" -> Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp)
            else -> Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 84.dp)
        }
        SnackbarHost(snackbar, place) {
            Snackbar(it, shape = MaterialTheme.shapes.medium, containerColor = Studio.SurfaceHighest, contentColor = Studio.Text)
        }
        if (halfway.isNotEmpty()) {
            fun settle(then: suspend (String) -> Unit) {
                val ids = halfway.map { it.id }
                halfway = emptyList()
                graph.scope.launch { ids.forEach { then(it) } }
            }
            LeftHalfwaySheet(halfway, { halfway = emptyList() }, { halfway = emptyList(); openEditor(it.id) }, { settle(graph.projects::delete) }, { settle(graph.projects::decided) })
        }
        if (recovering) RecoverSheet({ recovering = false }, importDocument, recoverStickers)
        task?.let { ProgressOverlay(it.title, it.progress, Modifier.fillMaxSize(), onCancel = { it.job.cancel() }, detail = it.detail) }
        received?.let { uri ->
            ConfirmDialog(
                "¿Importar este archivo?", "Otra app lo ha abierto con BlakeStickerAudio. Se guardará como un paquete de stickers, un proyecto o una copia tuya.", "Importar",
                onDismiss = { received = null },
                onConfirm = {
                    received = null
                    importDocument(uri)
                },
                danger = false,
            )
        }
    }
}

private class Task(val title: String, val progress: Float, val detail: String?, val job: Job)

/** Each one is converted, which takes a while. */
private const val MAX_RECOVERED = 100

private fun contents(copy: Backup.Summary) =
    listOf(count(copy.stickers, "sticker", "stickers"), count(copy.packs, "paquete", "paquetes"), count(copy.projects, "proyecto", "proyectos")).let { "${it[0]}, ${it[1]} y ${it[2]}" }

private fun described(copy: Backup.Summary) = buildString {
    append(if (copy.stickers + copy.packs + copy.projects == 0) "No había nada que recuperar" else "Recuperado: ${contents(copy)}")
    if (copy.already > 0) append(". Lo que ya tenías sigue igual")
    if (copy.damaged > 0) append(". ${count(copy.damaged, "elemento estaba dañado", "elementos estaban dañados")}")
    append(".")
}

private val androidx.navigation.NavBackStackEntry.isTab get() = Tab.entries.any { it.route == destination.route }

private fun NavHostController.toTab(tab: Tab) = navigate(tab.route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
private fun BottomBar(selected: Tab, onSelect: (Tab) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Studio.Surface).navigationBarsPadding().height(68.dp).padding(horizontal = 4.dp).selectableGroup(),
        Arrangement.SpaceEvenly, Alignment.CenterVertically,
    ) {
        for (tab in Tab.entries) {
            val active = tab == selected
            Column(
                Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                    .selectable(active, remember { MutableInteractionSource() }, null, role = Role.Tab) { onSelect(tab) }.padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Box(
                    Modifier.size(width = 52.dp, height = 30.dp).clip(CircleShape).background(if (active) Studio.VioletDeep else Color.Transparent),
                    Alignment.Center,
                ) {
                    Icon(if (active) tab.selectedIcon else tab.icon, null, Modifier.size(23.dp), tint = if (active) Studio.VioletBright else Studio.TextFaint)
                }
                Text(tab.label, style = MaterialTheme.typography.labelSmall, color = if (active) Studio.Text else Studio.TextFaint, maxLines = 1)
            }
        }
    }
}
