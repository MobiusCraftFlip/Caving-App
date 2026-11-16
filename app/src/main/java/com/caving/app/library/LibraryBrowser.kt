package com.caving.app.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.caving.app.ui.common.CenteredMessage
import com.caving.app.ui.common.KindBadge
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lists one folder of the library. In [editable] mode a long press offers rename / move / delete.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryBrowser(
    repo: LibraryRepository,
    rel: String,
    editable: Boolean,
    onOpen: (Entry) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onError: (String) -> Unit = {},
    /** Paths marked as favourites (shown with a star). */
    favourites: Set<String> = emptySet(),
    /** Entries pinned in a "Favourites" section above the folder contents; null while still loading. */
    pinned: List<Entry>? = emptyList(),
    /** Long-press action when not [editable] (e.g. toggle favourite in cave mode). */
    onLongPress: ((Entry) -> Unit)? = null,
    /** Called after a rename, move (new path) or delete (null) in [editable] mode. */
    onPathChanged: suspend (from: String, to: String?) -> Unit = { _, _ -> },
) {
    val version by repo.version.collectAsState()
    var entries by remember(rel) { mutableStateOf<List<Entry>?>(null) }
    LaunchedEffect(rel, version) {
        entries = runCatching { repo.list(rel) }.getOrDefault(emptyList())
    }

    var menuFor by remember { mutableStateOf<Entry?>(null) }
    var menuRow by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Entry?>(null) }
    var moving by remember { mutableStateOf<Entry?>(null) }
    var deleting by remember { mutableStateOf<Entry?>(null) }
    var marking by remember { mutableStateOf<Entry?>(null) }
    val scope = rememberCoroutineScope()

    fun act(block: suspend () -> Unit) {
        scope.launch { runCatching { block() }.onFailure { onError(it.message ?: "Failed") } }
    }

    val list = entries ?: return
    // Wait for favourites too, so the list never opens scrolled past them.
    val pinned = pinned ?: return
    val listState = rememberLazyListState()
    // If favourites change while near the top, keep the Favourites section in view.
    LaunchedEffect(pinned.map { it.relPath }) {
        if (pinned.isNotEmpty() && listState.firstVisibleItemIndex <= pinned.size + 2) listState.scrollToItem(0)
    }
    if (list.isEmpty() && pinned.isEmpty()) {
        Box(modifier.padding(contentPadding)) {
            CenteredMessage(if (editable) "Empty folder.\nUse the menu to import files or add a note." else "Empty folder.")
        }
        return
    }

    @Composable
    fun EntryRow(e: Entry, menuKey: String) {
        Box {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .combinedClickable(
                        onClick = { onOpen(e) },
                        onLongClick = when {
                            editable -> ({ menuFor = e; menuRow = menuKey })
                            onLongPress != null -> ({ onLongPress(e) })
                            else -> null
                        },
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KindBadge(e.kind, e.docType)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (e.kind != FileKind.FOLDER) {
                        Text(
                            listOfNotNull(e.docType?.label, formatSize(e.size), DATE.format(Date(e.modified))).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (e.relPath in favourites) {
                    Icon(Icons.Filled.Star, "Favourite", tint = MaterialTheme.colorScheme.primary)
                }
            }
            DropdownMenu(expanded = menuFor == e && menuRow == menuKey, onDismissRequest = { menuFor = null }) {
                if (DocType.canMark(e.kind)) {
                    DropdownMenuItem(text = { Text("Mark as…") }, onClick = { marking = e; menuFor = null })
                }
                DropdownMenuItem(text = { Text("Rename") }, onClick = { renaming = e; menuFor = null })
                DropdownMenuItem(text = { Text("Move") }, onClick = { moving = e; menuFor = null })
                DropdownMenuItem(text = { Text("Delete") }, onClick = { deleting = e; menuFor = null })
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }

    LazyColumn(modifier.fillMaxSize(), state = listState, contentPadding = contentPadding) {
        if (pinned.isNotEmpty()) {
            item(key = "hdr:fav") { SectionHeader("Favourites") }
            items(pinned, key = { "fav:" + it.relPath }) { e -> EntryRow(e, "fav") }
            if (list.isNotEmpty()) item(key = "hdr:all") { SectionHeader("All files") }
        }
        items(list, key = { it.relPath }) { e -> EntryRow(e, "all") }
    }

    renaming?.let { e ->
        TextInputDialog(
            title = "Rename",
            initial = e.name,
            confirm = "Rename",
            onDismiss = { renaming = null },
            onConfirm = { name -> renaming = null; act { onPathChanged(e.relPath, repo.rename(e.relPath, name)) } },
        )
    }
    moving?.let { e ->
        FolderPickerDialog(
            repo = repo,
            title = "Move \"${e.name}\" to…",
            confirm = "Move here",
            onDismiss = { moving = null },
            onPick = { dest -> moving = null; act { onPathChanged(e.relPath, repo.move(e.relPath, dest)) } },
        )
    }
    marking?.let { e ->
        DocTypeDialog(
            name = e.name,
            current = e.docType,
            onDismiss = { marking = null },
            onPick = { t -> marking = null; act { repo.setDocType(e.relPath, t) } },
        )
    }
    deleting?.let { e ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete \"${e.name}\"?") },
            text = { Text(if (e.kind == FileKind.FOLDER) "The folder and everything in it will be deleted." else "This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = { deleting = null; act { repo.delete(e.relPath); onPathChanged(e.relPath, null) } }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

/** Choose what a document is: survey, route description, rigging topo, or not marked. */
@Composable
fun DocTypeDialog(name: String, current: DocType?, onDismiss: () -> Unit, onPick: (DocType?) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mark \"$name\" as", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                (DocType.entries + listOf(null)).forEach { t ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onPick(t) }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (t != null) KindBadge(FileKind.OTHER, t) else Spacer(Modifier.width(44.dp))
                        Spacer(Modifier.width(16.dp))
                        Text(t?.label ?: "Not marked", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (t == current) Text("✓", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
        confirmButton = {
            TextButton(onClick = { onConfirm(text.trim()) }, enabled = text.isNotBlank()) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun FolderPickerDialog(
    repo: LibraryRepository,
    title: String,
    confirm: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
    startRel: String = "",
) {
    var current by remember { mutableStateOf(startRel) }
    var folders by remember { mutableStateOf<List<Entry>>(emptyList()) }
    LaunchedEffect(current) { folders = runCatching { repo.listFolders(current) }.getOrDefault(emptyList()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(
                    "/" + current,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    if (current.isNotEmpty()) {
                        item {
                            Text(
                                "..  (up)",
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { current = repo.parentOf(current) }
                                    .padding(vertical = 14.dp),
                            )
                        }
                    }
                    items(folders, key = { it.relPath }) { f ->
                        Text(
                            f.name,
                            Modifier
                                .fillMaxWidth()
                                .clickable { current = f.relPath }
                                .padding(vertical = 14.dp),
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(current) }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

private val DATE = SimpleDateFormat("d MMM yyyy", Locale.UK)

fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
}
