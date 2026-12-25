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
import dev.blakestickeraudio.design.ConfirmDialog
import dev.blakestickeraudio.design.ProgressOverlay
import dev.blakestickeraudio.design.Studio
import dev.blakestickeraudio.graph
import dev.blakestickeraudio.ui.editor.EditorScreen
import dev.blakestickeraudio.ui.export.ExportScreen
import dev.blakestickeraudio.ui.importer.ImportPurpose
import dev.blakestickeraudio.ui.importer.ImportScreen
import dev.blakestickeraudio.ui.importer.Picked
import dev.blakestickeraudio.ui.library.LibraryScreen
import dev.blakestickeraudio.ui.library.PackScreen
import dev.blakestickeraudio.ui.projects.ProjectsScreen
import dev.blakestickeraudio.ui.settings.SettingsScreen
import dev.blakestickeraudio.ui.studio.StudioScreen
import kotlinx.coroutines.flow.MutableStateFlow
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
    var opening by remember { mutableStateOf(false) }
    var received by remember { mutableStateOf<Uri?>(null) }

    val message: (String) -> Unit = { text ->
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }
    val openEditor: (String) -> Unit = { navigation.navigate("editor/$it") { launchSingleTop = true } }
    val openPack: (String) -> Unit = { navigation.navigate("pack/$it") { launchSingleTop = true } }
    val importDocument: (Uri) -> Unit = { uri ->
        scope.launch {
            opening = true
            try {
                when (val result = Documents.import(context, graph, uri)) {
                    is Documents.Result.Project -> openEditor(result.id)
                    is Documents.Result.Pack -> {
                        openPack(result.id)
                        message("Paquete importado")
                    }
                }
            } catch (e: Exception) {
                message(e.readable("No se pudo abrir el archivo"))
            } finally {
                opening = false
            }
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
                    LibraryScreen(openPack, openEditor, onCreate = { navigation.toTab(Tab.STUDIO) }, onImport = importDocument, onMessage = message)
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
                    )
                }
                composable(Tab.SETTINGS.route) { SettingsScreen(message) }
                composable(PICK, listOf(navArgument("pack") { nullable = true })) { entry ->
                    val purpose = ImportPurpose.valueOf(entry.arguments?.getString("purpose") ?: ImportPurpose.ANY.name)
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
                        onMessage = message, onBack = { navigation.popBackStack() }, packId = entry.arguments?.getString("pack"),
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
        if (opening) ProgressOverlay("Importando", -1f, Modifier.fillMaxSize())
        received?.let { uri ->
            ConfirmDialog(
                "¿Importar este archivo?", "Otra app lo ha abierto con BlakeStickerAudio. Se guardará como un paquete de stickers o un proyecto tuyo.", "Importar",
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
