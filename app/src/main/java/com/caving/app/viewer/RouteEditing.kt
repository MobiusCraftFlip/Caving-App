package com.caving.app.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.caving.app.library.Route
import com.caving.app.library.RoutePoint
import com.caving.app.library.Sidecars
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A route's colour for drawing (the default colour if it has none). */
fun routeColour(r: Route): Color = parseColour(r.colour.ifEmpty { Sidecars.routeColours[0] })

fun parseColour(hex: String): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(Color(0xFFE53935))

fun routeTitle(routes: List<Route>, i: Int): String = routes[i].name.ifBlank { "Route ${i + 1}" }

/**
 * Drawing and changing the routes on a survey. While [editing], [routes] holds them as changed;
 * each change is saved shortly after (through [save], on [scope] so it finishes even if the
 * viewer is closed). Once editing ends and the saved file has been read back, [routes] goes back
 * to null and the viewer shows the saved ones again.
 */
class RouteEditor(
    private val scope: CoroutineScope,
    /** Writes the routes; returns whether the file changed. Throws if it couldn't. */
    private val save: suspend (List<Route>) -> Boolean,
    private val onError: (String) -> Unit,
) {
    var editing by mutableStateOf(false)
        private set
    var routes by mutableStateOf<List<Route>?>(null)
        private set
    var selected by mutableIntStateOf(-1)
    private var clearOnReload = false
    private var job: Job? = null

    val current: Route? get() = routes?.getOrNull(selected)

    fun start(saved: List<Route>) {
        routes = saved
        selected = -1
        editing = true
    }

    /** Stops editing, saving straight away. */
    fun finish() {
        if (!editing) return
        editing = false
        selected = -1
        job?.cancel()
        val r = routes ?: return
        scope.launch {
            val changed = saveNow(r)
            if (changed) clearOnReload = true else routes = null
        }
    }

    /** The saved routes were read again (e.g. after saving). */
    fun reloaded() {
        if (!editing && clearOnReload) {
            clearOnReload = false
            routes = null
        }
    }

    /** A tap on the document: adds a point to the selected route, or starts a new one there. */
    fun tap(x: Float, y: Float, page: Int?) {
        val r = routes ?: return
        val sel = current
        if (sel == null || sel.page != page) {
            newRoute(page, RoutePoint(x.toDouble(), y.toDouble()))
        } else {
            update(r.replace(selected, sel.copy(points = sel.points + RoutePoint(x.toDouble(), y.toDouble()))))
        }
    }

    fun newRoute(page: Int?, first: RoutePoint? = null) {
        val r = routes ?: return
        val used = r.map { it.colour }.toSet()
        val colour = Sidecars.routeColours.firstOrNull { it !in used } ?: Sidecars.routeColours[r.size % Sidecars.routeColours.size]
        val route = Route("Route ${r.size + 1}", colour, listOfNotNull(first), page)
        selected = r.size
        update(r + route)
    }

    fun undoPoint() {
        val sel = current ?: return
        if (sel.points.isEmpty()) return
        update(routes!!.replace(selected, sel.copy(points = sel.points.dropLast(1))))
    }

    fun movePoint(i: Int, x: Float, y: Float, done: Boolean) {
        val sel = current ?: return
        if (i !in sel.points.indices) return
        val points = sel.points.toMutableList().also { it[i] = RoutePoint(x.toDouble(), y.toDouble()) }
        update(routes!!.replace(selected, sel.copy(points = points)), save = done)
    }

    fun rename(name: String) = current?.let { update(routes!!.replace(selected, it.copy(name = name.trim()))) }
    fun recolour(colour: String) = current?.let { update(routes!!.replace(selected, it.copy(colour = colour))) }

    fun delete() {
        val r = routes ?: return
        if (selected !in r.indices) return
        val out = r.toMutableList().also { it.removeAt(selected) }
        selected = -1
        update(out)
    }

    private fun update(r: List<Route>, save: Boolean = true) {
        routes = r
        if (save) {
            job?.cancel()
            job = scope.launch {
                delay(600) // a burst of taps is saved once
                saveNow(r)
            }
        }
    }

    private suspend fun saveNow(r: List<Route>): Boolean = runCatching { save(r) }
        .onFailure { onError("Routes not saved: ${it.message}") }
        .getOrDefault(false)

    private fun <T> List<T>.replace(i: Int, v: T) = toMutableList().also { it[i] = v }
}

/** The routes for one page (all of them for an image), as lines, plus handles on the selected one's points. */
fun routeOverlays(
    routes: List<Route>,
    page: Int?,
    editor: RouteEditor,
    markers: List<MapMarker>,
    onContentSize: (Int, Int) -> Unit,
): Overlays {
    val onPage = routes.withIndex().filter { page == null || (it.value.page ?: 1) == page }
    val lines = onPage.map { (i, r) ->
        RouteLine(r.points.map { Offset(it.x.toFloat(), it.y.toFloat()) }, routeColour(r), editor.editing && i == editor.selected)
    }
    if (!editor.editing) return Overlays(markers = markers, lines = lines, onContentSize = onContentSize)
    val sel = editor.current?.takeIf { page == null || (it.page ?: 1) == page }
    return Overlays(
        // Markers are hidden while editing, so taps near them add points instead of opening topos.
        lines = lines,
        handles = sel?.points?.map { Offset(it.x.toFloat(), it.y.toFloat()) }.orEmpty(),
        handleColour = sel?.let(::routeColour) ?: Color.White,
        onHandleMoved = editor::movePoint,
        onTap = { x, y -> editor.tap(x, y, page) },
        onContentSize = onContentSize,
    )
}

/** The bar shown over the document while editing routes. */
@Composable
fun RouteEditPanel(
    editor: RouteEditor,
    page: Int?,
    modifier: Modifier = Modifier,
    /** "340 m", or null if the length isn't known (no scale). */
    lengthOf: (Route) -> String? = { null },
) {
    val routes = editor.routes.orEmpty()
    val sel = editor.current
    var renaming by remember { mutableStateOf(false) }
    var colouring by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    Surface(modifier.fillMaxWidth(), tonalElevation = 3.dp, shadowElevation = 4.dp) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(routes) { i, r ->
                    FilterChip(
                        selected = i == editor.selected,
                        onClick = { editor.selected = if (i == editor.selected) -1 else i },
                        label = {
                            val where = if (page != null && r.page != page) " (p. ${r.page ?: 1})" else lengthOf(r)?.let { " · $it" } ?: ""
                            Text(routeTitle(routes, i) + where, maxLines = 1)
                        },
                        leadingIcon = { Box(Modifier.size(12.dp).background(routeColour(r), CircleShape)) },
                    )
                }
                item {
                    AssistChip(
                        onClick = { editor.newRoute(page) },
                        label = { Text("New route") },
                        leadingIcon = { Icon(Icons.Default.Add, null, Modifier.size(18.dp)) },
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = editor::undoPoint, enabled = sel != null && sel.points.isNotEmpty()) { Text("Undo") }
                IconButton(onClick = { colouring = true }, enabled = sel != null) {
                    Box(
                        Modifier
                            .size(22.dp)
                            .background(if (sel != null) routeColour(sel) else Color.Gray, CircleShape)
                            .border(2.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f), CircleShape),
                    )
                }
                IconButton(onClick = { renaming = true }, enabled = sel != null) { Icon(Icons.Default.Edit, "Rename route") }
                IconButton(onClick = { deleting = true }, enabled = sel != null) { Icon(Icons.Default.Delete, "Delete route") }
                Spacer(Modifier.weight(1f))
                Button(onClick = editor::finish) { Text("Done") }
            }
            Text(
                when {
                    sel == null -> "Tap the survey to start a route, or pick one above."
                    sel.points.isEmpty() -> "Tap the survey to start ${routeTitle(routes, editor.selected)}."
                    else -> "Tap to add points to the end. Drag a square to move it."
                },
                Modifier.padding(start = 12.dp, bottom = 2.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    if (renaming && sel != null) {
        var name by remember { mutableStateOf(sel.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Route name") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text(routeTitle(routes, editor.selected)) }) },
            confirmButton = { TextButton(onClick = { editor.rename(name); renaming = false }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (colouring && sel != null) {
        AlertDialog(
            onDismissRequest = { colouring = false },
            title = { Text("Route colour") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Sidecars.routeColours.chunked(4).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            row.forEach { c ->
                                val chosen = routeColour(sel) == parseColour(c)
                                Box(
                                    Modifier
                                        .size(44.dp)
                                        .background(parseColour(c), CircleShape)
                                        .border(if (chosen) 4.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape)
                                        .clickable {
                                            editor.recolour(c)
                                            colouring = false
                                        },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { colouring = false }) { Text("Close") } },
        )
    }
    if (deleting && sel != null) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete route?") },
            text = { Text("${routeTitle(routes, editor.selected)} will be removed from the survey.") },
            confirmButton = { TextButton(onClick = { editor.delete(); deleting = false }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }
}
