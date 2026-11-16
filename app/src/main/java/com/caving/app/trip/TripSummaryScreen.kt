package com.caving.app.trip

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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.caving.app.AppContainer
import com.caving.app.library.Entry
import com.caving.app.library.FileKind
import com.caving.app.ui.common.CenteredMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripSummaryScreen(container: AppContainer, onOpenNote: (String) -> Unit, onDone: (String) -> Unit) {
    val trip by container.prefs.lastTrip.collectAsState(initial = null)
    val airplane by container.radio.airplaneMode().collectAsState(initial = container.radio.isAirplaneOn())
    var notes by remember { mutableStateOf<List<Entry>>(emptyList()) }

    val t = trip
    LaunchedEffect(t) {
        if (t != null && container.library.exists(t.rootRel)) {
            notes = container.library.filesModifiedSince(t.rootRel, t.startedAt, setOf(FileKind.MARKDOWN, FileKind.TEXT))
        }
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

            SummaryCard("Trip notes") {
                if (notes.isEmpty()) {
                    Text("No notes written on this trip.", color = MaterialTheme.colorScheme.onSurfaceVariant)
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
