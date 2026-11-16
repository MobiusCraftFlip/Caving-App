package com.caving.app.comms

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.caving.app.AppContainer
import com.caving.app.data.Prefs
import com.caving.app.data.QueuedSms
import com.caving.app.data.SmsStatus
import com.caving.app.ui.common.hasPermission
import kotlinx.coroutines.launch

/**
 * Manual calls and texts from cave mode. The app can't switch aeroplane mode itself, so it
 * guides the user to Quick Settings, waits for signal, and sends queued texts automatically.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CallSmsScreen(container: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Radio listeners live only while this screen is shown.
    val radio by container.radio.state().collectAsState(
        initial = RadioState(container.radio.isAirplaneOn(), null, 0)
    )
    val contacts by container.prefs.contacts.collectAsState(initial = emptyList())
    val templates by container.prefs.templates.collectAsState(initial = Prefs.DEFAULT_TEMPLATES)
    val queue by container.prefs.smsQueue.collectAsState(initial = emptyList())

    var number by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var emergencyDialog by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<String?>(null) }

    val pending = queue.any { it.status == SmsStatus.QUEUED || it.status == SmsStatus.SENDING }

    fun placeCall(num: String) {
        if (container.sms.isEmergencyNumber(num)) {
            emergencyDialog = true
            return
        }
        val uri = Uri.fromParts("tel", num, null)
        val intent = if (context.hasPermission(Manifest.permission.CALL_PHONE)) Intent(Intent.ACTION_CALL, uri) else Intent(Intent.ACTION_DIAL, uri)
        try {
            context.startActivity(intent)
            info = "When you've finished the call, turn aeroplane mode back on to save battery."
        } catch (e: Exception) {
            info = "Couldn't start the call: ${e.message}"
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Call & SMS") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadioCard(radio, pending)

            if (!container.sms.hasPermission()) {
                Text(
                    "SMS permission not granted. Grant it from the pre-trip checklist after exiting cave mode.",
                    color = MaterialTheme.colorScheme.error,
                )
            }

            info?.let {
                Text(it, color = MaterialTheme.colorScheme.primary)
            }

            if (contacts.isNotEmpty()) {
                Text("Contacts", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    contacts.forEach { c ->
                        AssistChip(onClick = { number = c.number }, label = { Text(c.name) })
                    }
                }
            }

            OutlinedTextField(
                value = number,
                onValueChange = { number = it },
                label = { Text("Phone number") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = { placeCall(number.trim()) },
                enabled = number.isNotBlank() && radio.canSend,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(if (radio.canSend) "Call" else "Call (needs signal)") }

            HorizontalDivider()

            Text("Message", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                templates.forEach { t ->
                    AssistChip(onClick = { body = t }, label = { Text(t, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                }
            }
            OutlinedTextField(
                value = body,
                onValueChange = { body = it },
                label = { Text("Text message") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    val n = number.trim()
                    val b = body.trim()
                    scope.launch {
                        container.prefs.enqueueSms(n, b)
                        body = ""
                        info = if (radio.canSend) "Sending…" else "Queued. It will send automatically when there is signal."
                    }
                },
                enabled = number.isNotBlank() && body.isNotBlank() && container.sms.hasPermission(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(if (radio.canSend) "Send SMS" else "Queue SMS (sends when signal found)") }

            if (queue.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Messages", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                    TextButton(onClick = { scope.launch { container.prefs.clearFinishedSms() } }) { Text("Clear sent") }
                }
                queue.asReversed().forEach { m -> QueueRow(m, container) }
            }

            HorizontalDivider()
            OutlinedButton(
                onClick = { emergencyDialog = true },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Emergency call") }
        }
    }

    if (emergencyDialog) {
        AlertDialog(
            onDismissRequest = { emergencyDialog = false },
            title = { Text("Emergency call") },
            text = {
                Text(
                    "Emergency calls work even in aeroplane mode: the phone turns the radio on automatically. " +
                        "In the UK, call 999 or 112 and ask for Police, then Cave Rescue.\n\n" +
                        "This opens the emergency dialler. You can also use \"Emergency call\" on the lock screen."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    emergencyDialog = false
                    runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:112"))) }
                }) { Text("Open dialler") }
            },
            dismissButton = { TextButton(onClick = { emergencyDialog = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RadioCard(radio: RadioState, pending: Boolean) {
    val (title, body, color) = when {
        radio.airplane -> Triple(
            "Aeroplane mode is ON",
            "To call or text, swipe down Quick Settings and turn aeroplane mode off. " +
                "Queued messages send automatically once signal is found.",
            MaterialTheme.colorScheme.primary,
        )
        radio.inService == null -> Triple(
            "Signal status unknown",
            "Phone permission missing, so signal can't be detected. Sending will still be attempted.",
            MaterialTheme.colorScheme.secondary,
        )
        radio.inService == false -> Triple(
            "Searching for signal…",
            if (pending) "Your message will send as soon as signal is found." else "No signal yet. Signal is often only found near the entrance.",
            MaterialTheme.colorScheme.secondary,
        )
        else -> Triple(
            "Signal found " + "▮".repeat(radio.bars.coerceIn(1, 4)) + "▯".repeat(4 - radio.bars.coerceIn(1, 4)),
            if (pending) "Sending queued messages…" else "Ready. When you're done, turn aeroplane mode back on to save battery.",
            Color(0xFF81C784),
        )
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = color)
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun QueueRow(m: QueuedSms, container: AppContainer) {
    val scope = rememberCoroutineScope()
    val (label, color) = when (m.status) {
        SmsStatus.QUEUED -> "Waiting for signal" to MaterialTheme.colorScheme.secondary
        SmsStatus.SENDING -> "Sending…" to MaterialTheme.colorScheme.secondary
        SmsStatus.SENT -> "Sent" to Color(0xFF81C784)
        SmsStatus.DELIVERED -> "Delivered" to Color(0xFF81C784)
        SmsStatus.FAILED -> "Failed (attempt ${m.attempts})" to MaterialTheme.colorScheme.error
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(8.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("To ${m.number}", style = MaterialTheme.typography.labelLarge)
            Text(m.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(label, color = color, style = MaterialTheme.typography.labelMedium)
        }
        if (m.status == SmsStatus.FAILED || m.status == SmsStatus.SENDING) {
            TextButton(onClick = {
                scope.launch { container.prefs.updateSms(m.id) { it.copy(status = SmsStatus.QUEUED, attempts = 0) } }
            }) { Text("Retry") }
        }
        if (m.status == SmsStatus.QUEUED || m.status == SmsStatus.FAILED) {
            TextButton(onClick = { scope.launch { container.prefs.removeSms(m.id) } }) { Text("Remove") }
        }
    }
}
