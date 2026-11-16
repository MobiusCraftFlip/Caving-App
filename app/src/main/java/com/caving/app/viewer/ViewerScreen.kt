package com.caving.app.viewer

import androidx.compose.foundation.layout.Box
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
    val invert by container.prefs.invertDocuments.collectAsState(initial = true)
    val favourites by container.prefs.favourites.collectAsState(initial = emptySet())
    var textScale by rememberSaveable { mutableFloatStateOf(1f) }
    // Where the document was left: page and zoom. Viewers wait for this so they open there.
    val saved by produceState<Pair<Int, SavedZoom?>?>(null, rel) {
        value = container.prefs.pageFor(rel) to container.prefs.zoomFor(rel)
    }
    fun saveZoom(page: Int, z: ZoomPosition) {
        container.appScope.launch { container.prefs.setZoom(rel, SavedZoom(page, z.scale, z.centreX, z.centreY)) }
    }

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
                        FileKind.PDF, FileKind.IMAGE -> TextButton(onClick = {
                            scope.launch { container.prefs.setInvertDocuments(!invert) }
                        }) { Text(if (invert) "Dark" else "Light") }

                        FileKind.MARKDOWN, FileKind.TEXT -> {
                            TextButton(onClick = { textScale = (textScale - 0.15f).coerceAtLeast(0.7f) }) { Text("A-") }
                            TextButton(onClick = { textScale = (textScale + 0.15f).coerceAtMost(2.5f) }) { Text("A+") }
                            IconButton(onClick = { onEdit(rel) }) { Icon(Icons.Default.Edit, "Edit") }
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
                        file, invert, start,
                        onPageChanged = { p -> scope.launch { container.prefs.setPage(rel, p) } },
                        initialZoom = zoom?.takeIf { it.page == start }?.let { ZoomPosition(it.scale, it.centreX, it.centreY) },
                        onZoomChanged = ::saveZoom,
                    )
                }
                FileKind.IMAGE -> saved?.let { (_, zoom) ->
                    ImageViewer(
                        file, invert,
                        initialZoom = zoom?.let { ZoomPosition(it.scale, it.centreX, it.centreY) },
                        onZoomChanged = { z -> saveZoom(0, z) },
                    )
                }
                FileKind.MARKDOWN -> TextViewer(file, markdown = true, textScale = textScale)
                FileKind.TEXT -> TextViewer(file, markdown = false, textScale = textScale)
                else -> CenteredMessage("This file type can't be shown in the app.")
            }
        }
    }
}
