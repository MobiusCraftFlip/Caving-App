package com.caving.app.viewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.caving.app.AppContainer
import com.caving.app.data.SavedZoom
import com.caving.app.library.FileKind
import com.caving.app.ui.common.CenteredMessage
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(
    container: AppContainer,
    rel: String,
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
    allowFavourite: Boolean = false,
) {
    val file = container.library.resolve(rel)
    val kind = FileKind.of(file)
    val scope = rememberCoroutineScope()
    val favourites by container.prefs.favourites.collectAsState(initial = emptySet())
    var textScale by rememberSaveable { mutableFloatStateOf(1f) }
    // Where the document was left: page and zoom. Viewers wait for this so they open there.
    val saved by produceState<Pair<Int, SavedZoom?>?>(null, rel) {
        value = container.prefs.pageFor(rel) to container.prefs.zoomFor(rel)
    }
    fun saveZoom(page: Int, z: ZoomPosition) {
        container.appScope.launch { container.prefs.setZoom(rel, SavedZoom(page, z.scale, z.centreX, z.centreY)) }
    }

    // Markdown: parsed into blocks, with a Contents menu and the reading position remembered.
    val blocks by produceState<List<MdBlock>?>(null, rel) {
        if (kind == FileKind.MARKDOWN) value = withContext(Dispatchers.IO) { parseMarkdown(runCatching { file.readText() }.getOrDefault("")) }
    }
    val toc = remember(blocks) { blocks?.let(::tableOfContents).orEmpty() }
    val listState = rememberLazyListState()
    var restored by remember(rel) { mutableStateOf(false) }
    LaunchedEffect(blocks, saved) {
        val b = blocks ?: return@LaunchedEffect
        val s = saved ?: return@LaunchedEffect
        if (!restored) {
            if (b.isNotEmpty()) listState.scrollToItem(s.first.coerceIn(0, b.size - 1))
            restored = true
        }
    }
    LaunchedEffect(restored) {
        if (!restored) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }.drop(1).collectLatest { i ->
            delay(500) // only once scrolling has paused: a newer index cancels this one
            container.prefs.setPage(rel, i)
        }
    }
    var showToc by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    if (allowFavourite) {
                        val fav = rel in favourites
                        IconButton(onClick = { scope.launch { container.prefs.toggleFavourite(rel) } }) {
                            Icon(
                                if (fav) Icons.Filled.Star else Icons.Outlined.Star,
                                if (fav) "Remove from favourites" else "Add to favourites",
                                tint = if (fav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    when (kind) {
                        FileKind.MARKDOWN, FileKind.TEXT -> {
                            if (toc.size >= 2) IconButton(onClick = { showToc = true }) { Icon(Icons.AutoMirrored.Filled.List, "Contents") }
                            TextButton(onClick = { textScale = (textScale - 0.15f).coerceAtLeast(0.7f) }) { Text("A-") }
                            TextButton(onClick = { textScale = (textScale + 0.15f).coerceAtMost(2.5f) }) { Text("A+") }
                            // Converted documents carry embedded pictures and are far too big to edit as text.
                            if (file.length() < 256 * 1024) IconButton(onClick = { onEdit(rel) }) { Icon(Icons.Default.Edit, "Edit") }
                        }

                        else -> Unit
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (!file.exists()) {
                CenteredMessage("File not found.")
                return@Box
            }
            when (kind) {
                FileKind.PDF -> saved?.let { (start, zoom) ->
                    PdfViewer(
                        file, start,
                        onPageChanged = { p -> scope.launch { container.prefs.setPage(rel, p) } },
                        initialZoom = zoom?.takeIf { it.page == start }?.let { ZoomPosition(it.scale, it.centreX, it.centreY) },
                        onZoomChanged = ::saveZoom,
                    )
                }
                FileKind.IMAGE -> saved?.let { (_, zoom) ->
                    ImageViewer(
                        file,
                        initialZoom = zoom?.let { ZoomPosition(it.scale, it.centreX, it.centreY) },
                        onZoomChanged = { z -> saveZoom(0, z) },
                    )
                }
                FileKind.MARKDOWN -> blocks?.let { MarkdownDoc(it, file.parentFile, textScale, listState) }
                FileKind.TEXT -> TextViewer(file, markdown = false, textScale = textScale)
                else -> CenteredMessage("This file type can't be shown in the app.")
            }
        }
    }

    if (showToc) {
        AlertDialog(
            onDismissRequest = { showToc = false },
            title = { Text("Contents") },
            text = {
                LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    items(toc) { e ->
                        Text(
                            e.title,
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showToc = false
                                    scope.launch { listState.scrollToItem(e.index) }
                                }
                                .padding(start = ((e.level - 1).coerceAtMost(3) * 16).dp, top = 10.dp, bottom = 10.dp),
                            style = if (e.level <= 2) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                            color = if (e.level <= 2) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showToc = false }) { Text("Close") } },
        )
    }
}
