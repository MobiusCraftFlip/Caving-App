package com.caving.app.trip

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.caving.app.AppContainer
import com.caving.app.library.Entry
import com.caving.app.library.FileKind
import com.caving.app.library.formatSize
import com.caving.app.ui.common.CenteredMessage
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val MEDIA_PERMISSIONS: Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripSummaryScreen(container: AppContainer, onOpenNote: (String) -> Unit, onDone: (String) -> Unit) {
    val trip by container.prefs.lastTrip.collectAsState(initial = null)
    val airplane by container.radio.airplaneMode().collectAsState(initial = container.radio.isAirplaneOn())
    val scope = rememberCoroutineScope()

    var notes by remember { mutableStateOf<List<Entry>>(emptyList()) }
    var media by remember { mutableStateOf<List<MediaItem>?>(null) }
    var copied by remember { mutableIntStateOf(-1) }
    var copying by remember { mutableStateOf(false) }

    val t = trip
    LaunchedEffect(t) {
        if (t != null && container.library.exists(t.rootRel)) {
            notes = container.library.filesModifiedSince(t.rootRel, t.startedAt, setOf(FileKind.MARKDOWN, FileKind.TEXT))
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val tr = trip ?: return@rememberLauncherForActivityResult
        scope.launch { media = container.photos.find(tr.startedAt, tr.endedAt) }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Trip summary") }) }) { padding ->
        if (t == null) {
            Column(Modifier.padding(padding)) { CenteredMessage("No trip recorded yet.") }
            return@Scaffold
        }
        val fmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale.UK)
        val mins = (t.endedAt - t.startedAt) / 60000
        Column(
            Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SummaryCard("Welcome back") {
                Text("${fmt.format(Date(t.startedAt))} to ${fmt.format(Date(t.endedAt))}")
                Text("Underground for ${mins / 60} h ${mins % 60} min", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (airplane) {
                SummaryCard("Aeroplane mode is still on") {
                    Text("Turn it off in Quick Settings to reconnect to the network.")
                }
            }

            SummaryCard("Notes written during the trip") {
                if (notes.isEmpty()) {
                    Text("None.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    notes.forEach { n ->
                        Text(
                            n.name,
                            Modifier.fillMaxWidth().clickable { onOpenNote(n.relPath) }.padding(vertical = 10.dp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            SummaryCard("Photos & videos") {
                val m = media
                when {
                    m == null -> {
                        Text("Find photos and videos taken during the trip and copy them into the trip folder.")
                        OutlinedButton(onClick = { permLauncher.launch(MEDIA_PERMISSIONS) }) { Text("Find trip photos") }
                    }
                    m.isEmpty() -> Text("No photos or videos found from the trip.")
                    copied >= 0 && !copying -> Text("Copied $copied of ${m.size} into the trip folder.")
                    else -> {
                        val total = m.sumOf { it.size }
                        Text("${m.count { !it.isVideo }} photos, ${m.count { it.isVideo }} videos (${formatSize(total)}).")
                        Button(enabled = !copying, onClick = {
                            copying = true
                            scope.launch {
                                copied = container.photos.copyInto(m, t.rootRel, t.startedAt) { copied = it }
                                copying = false
                            }
                        }) { Text(if (copying) "Copying… ${copied.coerceAtLeast(0)}/${m.size}" else "Copy into trip folder") }
                    }
                }
            }

            Button(onClick = { onDone(t.rootRel) }, modifier = Modifier.fillMaxWidth()) { Text("Done") }
        }
    }
}

@Composable
private fun SummaryCard(title: String, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
