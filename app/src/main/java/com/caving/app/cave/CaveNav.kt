package com.caving.app.cave

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.caving.app.AppContainer
import com.caving.app.comms.CallSmsScreen
import com.caving.app.library.Entry
import com.caving.app.library.FileKind
import com.caving.app.library.LibraryBrowser
import com.caving.app.notes.NoteEditor
import com.caving.app.viewer.ViewerScreen
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaveNav(container: AppContainer, rootRel: String, tripStartedAt: Long, onExit: () -> Unit) {
    val nav = rememberNavController()
    val scope = rememberCoroutineScope()
    var confirmExit by remember { mutableStateOf(false) }
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route.orEmpty()
    // Moving between screens is real use, so the idle screen-off timer starts again.
    val userActivity = LocalUserActivity.current
    LaunchedEffect(backStack?.id) { if (backStack != null) userActivity() }
    val pathArg = listOf(navArgument("path") { type = NavType.StringType; defaultValue = rootRel })
    fun enc(s: String) = Uri.encode(s)

    // Never leave the app with Back at the top level: that would drop to the lock screen.
    BackHandler(enabled = nav.previousBackStackEntry == null) { }

    Scaffold(
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                NavigationBarItem(
                    selected = route.startsWith("browse"),
                    onClick = { nav.navigate("browse?path=${enc(rootRel)}") { popUpTo(0); launchSingleTop = true } },
                    icon = { Icon(Icons.Default.Home, null) },
                    label = { Text("Trip") },
                )
                NavigationBarItem(
                    selected = route.startsWith("note"),
                    onClick = {
                        scope.launch {
                            val rel = runCatching { container.library.tripNote(rootRel, tripStartedAt) }
                                .getOrNull() ?: return@launch
                            nav.navigate("note?path=${enc(rel)}") { launchSingleTop = true }
                        }
                    },
                    icon = { Icon(Icons.Default.Create, null) },
                    label = { Text("Trip notes") },
                )
                NavigationBarItem(
                    selected = route == "comms",
                    onClick = { nav.navigate("comms") { launchSingleTop = true } },
                    icon = { Icon(Icons.Default.Phone, null) },
                    label = { Text("Call/SMS") },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = { confirmExit = true },
                    icon = { Icon(Icons.AutoMirrored.Filled.ExitToApp, null) },
                    label = { Text("Exit") },
                )
            }
        },
    ) { padding ->
        // No transitions: animations cost battery and add nothing underground.
        NavHost(
            nav,
            startDestination = "browse?path={path}",
            modifier = PaddingValues(bottom = padding.calculateBottomPadding()).let {
                Modifier.padding(it).consumeWindowInsets(it)
            },
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None },
        ) {
            composable("browse?path={path}", arguments = pathArg) { e ->
                val rel = e.arguments?.getString("path") ?: rootRel
                CaveBrowse(
                    container = container,
                    rootRel = rootRel,
                    rel = rel,
                    isTripRoot = rel == rootRel,
                    // Up always goes to the parent folder, so the whole library is reachable.
                    onUp = {
                        val parent = container.library.parentOf(rel)
                        val prev = nav.previousBackStackEntry
                        if (prev?.destination?.route == "browse?path={path}" && prev.arguments?.getString("path") == parent) {
                            nav.popBackStack()
                        } else {
                            nav.navigate("browse?path=${enc(parent)}") {
                                popUpTo(e.destination.id) { inclusive = true }
                            }
                        }
                    },
                    onOpenFolder = { nav.navigate("browse?path=${enc(it)}") },
                    onOpenFile = { nav.navigate("view?path=${enc(it)}") },
                )
            }
            composable("view?path={path}", arguments = pathArg) { e ->
                ViewerScreen(
                    container = container,
                    rel = e.arguments?.getString("path").orEmpty(),
                    onBack = { nav.popBackStack() },
                    onEdit = { nav.navigate("note?path=${enc(it)}") },
                    onOpen = { nav.navigate("view?path=${enc(it)}") },
                    allowFavourite = true,
                )
            }
            composable("note?path={path}", arguments = pathArg) { e ->
                NoteEditor(container, e.arguments?.getString("path").orEmpty(), onBack = { nav.popBackStack() })
            }
            composable("comms") {
                CallSmsScreen(container, onBack = { nav.popBackStack() })
            }
        }
    }

    if (confirmExit) {
        AlertDialog(
            onDismissRequest = { confirmExit = false },
            title = { Text("Exit cave mode?") },
            text = { Text("You'll need to unlock the phone.") },
            confirmButton = { TextButton(onClick = { confirmExit = false; onExit() }) { Text("Exit") } },
            dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("Stay") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CaveBrowse(
    container: AppContainer,
    rootRel: String,
    rel: String,
    isTripRoot: Boolean,
    onUp: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onOpenFile: (String) -> Unit,
) {
    val airplane by container.radio.airplaneMode().collectAsState(initial = container.radio.isAirplaneOn())
    val scope = rememberCoroutineScope()
    val favourites by container.prefs.favourites.collectAsState(initial = emptySet())
    val version by container.library.version.collectAsState()
    // All favourites, pinned at the top of the trip folder and of the library root.
    val showPinned = isTripRoot || rel.isEmpty()
    val pinned by produceState<List<Entry>?>(null, favourites, version, showPinned) {
        value = if (!showPinned) emptyList() else favourites
            .mapNotNull { container.library.entryFor(it) }
            .sortedBy { it.name.lowercase() }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            if (rel.isEmpty()) "Library" else container.library.nameOf(rel),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isTripRoot && rootRel.isNotEmpty()) {
                            Text("Trip folder", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                },
                navigationIcon = {
                    if (rel.isNotEmpty()) IconButton(onClick = onUp) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Up to parent folder") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (!airplane) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .padding(12.dp)
                ) {
                    Text(
                        "Aeroplane mode is OFF. Turn it on in Quick Settings to save battery.",
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            LibraryBrowser(
                repo = container.library,
                rel = rel,
                editable = false,
                onOpen = { e ->
                    when {
                        e.kind == FileKind.FOLDER -> onOpenFolder(e.relPath)
                        e.kind.viewable -> onOpenFile(e.relPath)
                        else -> Unit
                    }
                },
                favourites = favourites,
                pinned = pinned,
                onLongPress = { e -> scope.launch { container.prefs.toggleFavourite(e.relPath) } },
            )
            if (favourites.isEmpty() && showPinned) {
                Text(
                    "Tip: long-press a file, or tap the star while viewing it, to pin it here.",
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
