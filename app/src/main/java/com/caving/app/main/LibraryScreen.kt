package com.caving.app.main

import android.content.ActivityNotFoundException
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.FileProvider
import com.caving.app.AppContainer
import com.caving.app.library.Entry
import com.caving.app.library.FileKind
import com.caving.app.library.LibraryBrowser
import com.caving.app.library.TextInputDialog
import com.caving.app.sync.CloudSettingsDialog
import com.caving.app.sync.CloudSyncIcon
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    container: AppContainer,
    rel: String,
    onOpenFolder: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onEditNote: (String) -> Unit,
    onBack: () -> Unit,
    onEnterCave: (String) -> Unit,
    onLastTrip: () -> Unit,
) {
    val repo = container.library
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }
    var newFolder by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var cloudSettings by remember { mutableStateOf(false) }
    val sync by container.cloud.status.collectAsState()

    fun message(text: String) {
        scope.launch { snackbar.showSnackbar(text) }
    }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            runCatching { container.importer.importFiles(uris, rel) }
                .onSuccess { message(it.summary()) }
                .onFailure { message("Import failed: ${it.message}") }
            busy = false
        }
    }
    val pickTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            runCatching { container.importer.importTree(uri, rel) }
                .onSuccess { message(it.summary()) }
                .onFailure { message("Import failed: ${it.message}") }
            busy = false
        }
    }

    // Show how each sync went, once.
    var shownSync by remember { mutableStateOf(sync.finished) }
    LaunchedEffect(sync.finished) {
        if (sync.finished != shownSync) {
            shownSync = sync.finished
            sync.message?.let { snackbar.showSnackbar(it, withDismissAction = sync.failed) }
        }
    }

    fun openExternally(e: Entry) {
        val file = repo.resolve(e.relPath)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (ex: ActivityNotFoundException) {
            message("No app can open this file")
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (rel.isEmpty()) "Library" else repo.nameOf(rel), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (rel.isNotEmpty()) {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    }
                },
                actions = {
                    IconButton(
                        enabled = !sync.running,
                        onClick = { if (container.cloud.config().isComplete) container.cloud.syncNow() else cloudSettings = true },
                    ) { Icon(CloudSyncIcon, "Sync with the cloud library") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Menu") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("New folder") }, onClick = { menu = false; newFolder = true })
                            DropdownMenuItem(text = { Text("New note") }, onClick = {
                                menu = false
                                scope.launch {
                                    runCatching { repo.newNote(rel) }
                                        .onSuccess(onEditNote)
                                        .onFailure { message(it.message ?: "Failed") }
                                }
                            })
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("Import files (incl. Google Drive)") }, onClick = {
                                menu = false
                                pickFiles.launch(arrayOf("*/*"))
                            })
                            DropdownMenuItem(text = { Text("Import folder") }, onClick = {
                                menu = false
                                pickTree.launch(null)
                            })
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("Last trip summary") }, onClick = { menu = false; onLastTrip() })
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("Cloud sync settings") }, onClick = { menu = false; cloudSettings = true })
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { onEnterCave(rel) }) {
                Text(if (rel.isEmpty()) "Enter cave mode" else "Enter cave mode here")
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            LibraryBrowser(
                repo = repo,
                rel = rel,
                editable = true,
                onOpen = { e ->
                    when {
                        e.kind == FileKind.FOLDER -> onOpenFolder(e.relPath)
                        e.kind.viewable -> onOpenFile(e.relPath)
                        else -> openExternally(e)
                    }
                },
                onError = ::message,
                onPathChanged = { from, to -> container.prefs.pathChanged(from, to) },
            )
            if (busy) LinearProgressIndicator(Modifier.align(Alignment.TopCenter))
            if (sync.running) {
                Column(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(
                        sync.progress,
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    if (cloudSettings) {
        CloudSettingsDialog(container.cloud, onDismiss = { cloudSettings = false }, onSaved = ::message)
    }

    if (newFolder) {
        TextInputDialog(
            title = "New folder",
            initial = "",
            confirm = "Create",
            onDismiss = { newFolder = false },
            onConfirm = { name ->
                newFolder = false
                scope.launch { runCatching { repo.createFolder(rel, name) }.onFailure { message(it.message ?: "Failed") } }
            },
        )
    }
}
