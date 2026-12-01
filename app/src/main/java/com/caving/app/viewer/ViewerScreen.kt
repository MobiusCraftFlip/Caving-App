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
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import com.caving.app.library.DocType
import com.caving.app.library.FileKind
import com.caving.app.library.SurveyLayers
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.unit.IntSize
import com.caving.app.library.Route
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import com.caving.app.ui.common.DocIcons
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
    /** Opens another library file, e.g. a rigging topo tapped on a survey. */
    onOpen: (String) -> Unit = {},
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

    // What's drawn on this document, from its sidecar file: rigging topos (placed in the desktop
    // manager) and routes (drawn here or in the manager).
    val isDocument = kind == FileKind.IMAGE || kind == FileKind.PDF
    val libraryVersion by container.library.version.collectAsState()
    val layers by produceState(SurveyLayers.NONE, rel, libraryVersion) {
        value = if (isDocument) container.library.surveyLayers(rel) else SurveyLayers.NONE
    }
    val topoLinks = layers.topos
    var showTopos by rememberSaveable { mutableStateOf(true) }
    var showRoutes by rememberSaveable { mutableStateOf(true) }
    val context = LocalContext.current
    val markers = remember(topoLinks, showTopos) {
        if (!showTopos) emptyList() else topoLinks.map { link ->
            MapMarker(link.mark.x.toFloat(), link.mark.y.toFloat(), link.mark.title, available = link.rel != null) {
                if (link.rel != null) onOpen(link.rel)
                else Toast.makeText(context, "${link.mark.file} isn't on the phone", Toast.LENGTH_SHORT).show()
            } to (link.mark.page ?: 1)
        }
    }
    val editor = remember(rel) {
        RouteEditor(
            container.appScope,
            save = { r -> container.library.saveRoutes(rel, r) },
            onError = { m -> container.appScope.launch(Dispatchers.Main) { Toast.makeText(context, m, Toast.LENGTH_LONG).show() } },
        )
    }
    LaunchedEffect(layers) { editor.reloaded() }
    BackHandler(enabled = editor.editing) { editor.finish() }
    val routes = editor.routes ?: layers.routes
    val shownRoutes = if (showRoutes || editor.editing) routes else emptyList()
    // The PDF page on screen (0 = first), for routes and markers on that page.
    var pdfPage by remember(rel) { mutableIntStateOf(-1) }
    val viewPage: Int? = if (kind == FileKind.PDF) pdfPage + 1 else null
    // The ruler and setting the scale.
    val measurer = remember(rel) { Measurer() }
    var measuring by remember(rel) { mutableStateOf(false) }
    BackHandler(enabled = measuring) { measuring = false }
    LaunchedEffect(pdfPage) { measurer.clear() }
    // The shape of the page shown (image pixels or PDF points), for distances.
    var contentSize by remember(rel) { mutableStateOf(IntSize.Zero) }
    val onContentSize = { w: Int, h: Int -> contentSize = IntSize(w, h) }
    val metresPerUnit = Distances.metresPerUnit(layers.scale, viewPage, contentSize)
    val lengthOf = { r: Route ->
        metresPerUnit?.takeIf { viewPage == null || (r.page ?: 1) == viewPage }?.let { Distances.format(Distances.length(r.points, contentSize, it)) }
    }
    fun overlaysFor(page: Int?, pageMarkers: List<MapMarker>): Overlays =
        if (measuring) {
            measureOverlays(measurer, layers.scale, page, contentSize, onContentSize, under = routeOverlays(shownRoutes, page, editor, emptyList(), onContentSize).lines)
        }
        else routeOverlays(shownRoutes, page, editor, pageMarkers, onContentSize)
    var menuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(pdfPage) { if (editor.current?.let { (it.page ?: 1) != pdfPage + 1 } == true) editor.selected = -1 }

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
                    if (isDocument && file.exists() && !editor.editing && !measuring) {
                        IconButton(onClick = {
                            val problem = layers.problem
                            if (problem != null) Toast.makeText(context, problem, Toast.LENGTH_LONG).show()
                            else editor.start(layers.routes)
                        }) { Icon(Icons.Default.Edit, "Draw routes") }
                        IconButton(onClick = {
                            measurer.clear()
                            measurer.settingScale = false
                            measuring = true
                        }) { Icon(RulerIcon, "Measure") }
                    }
                    if ((routes.isNotEmpty() || topoLinks.isNotEmpty()) && !editor.editing && !measuring) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, "Show or hide") }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (routes.isNotEmpty()) DropdownMenuItem(
                                    text = { Text("Show routes") },
                                    leadingIcon = { Icon(DocIcons.of(DocType.ROUTE), null) },
                                    trailingIcon = { if (showRoutes) Icon(Icons.Default.Check, "Shown") },
                                    onClick = { showRoutes = !showRoutes; menuOpen = false },
                                )
                                if (topoLinks.isNotEmpty()) DropdownMenuItem(
                                    text = { Text("Show rigging topos") },
                                    leadingIcon = { Icon(DocIcons.of(DocType.TOPO), null, tint = DocIcons.colorOf(DocType.TOPO)) },
                                    trailingIcon = { if (showTopos) Icon(Icons.Default.Check, "Shown") },
                                    onClick = { showTopos = !showTopos; menuOpen = false },
                                )
                            }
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
                        onPageChanged = { p ->
                            pdfPage = p
                            scope.launch { container.prefs.setPage(rel, p) }
                        },
                        initialZoom = zoom?.takeIf { it.page == start }?.let { ZoomPosition(it.scale, it.centreX, it.centreY) },
                        onZoomChanged = ::saveZoom,
                        overlaysOn = { p -> overlaysFor(p + 1, markers.filter { it.second == p + 1 }.map { it.first }) },
                    )
                }
                FileKind.IMAGE -> saved?.let { (_, zoom) ->
                    ImageViewer(
                        file,
                        initialZoom = zoom?.let { ZoomPosition(it.scale, it.centreX, it.centreY) },
                        onZoomChanged = { z -> saveZoom(0, z) },
                        overlays = overlaysFor(null, markers.map { it.first }),
                    )
                }
                FileKind.MARKDOWN -> blocks?.let { MarkdownDoc(it, file.parentFile, textScale, listState) }
                FileKind.TEXT -> TextViewer(file, markdown = false, textScale = textScale)
                else -> CenteredMessage("This file type can't be shown in the app.")
            }
            if (editor.editing) {
                RouteEditPanel(editor, page = viewPage, Modifier.align(Alignment.TopCenter), lengthOf = lengthOf)
            }
            if (measuring) {
                MeasurePanel(
                    measurer, layers.scale, viewPage, contentSize, routes,
                    canSetScale = layers.problem == null,
                    onSaveScale = { sc ->
                        container.appScope.launch {
                            runCatching { container.library.saveScale(rel, sc) }.onFailure { e ->
                                launch(Dispatchers.Main) { Toast.makeText(context, "Scale not saved: ${e.message}", Toast.LENGTH_LONG).show() }
                            }
                        }
                    },
                    onDone = { measuring = false },
                    modifier = Modifier.align(Alignment.TopCenter),
                )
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
