package com.caving.app.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** A cloud with two arrows: sync with the cloud library. */
val CloudSyncIcon: ImageVector by lazy {
    ImageVector.Builder("CloudSync", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            // Cloud outline.
            moveTo(7f, 18f)
            curveTo(4.2f, 18f, 2.5f, 16.2f, 2.5f, 14f)
            curveTo(2.5f, 11.9f, 4.1f, 10.3f, 6.1f, 10.1f)
            curveTo(6.8f, 7.1f, 9.2f, 5f, 12.2f, 5f)
            curveTo(15.6f, 5f, 18.2f, 7.5f, 18.5f, 10.7f)
            curveTo(20.3f, 11f, 21.5f, 12.5f, 21.5f, 14.3f)
            curveTo(21.5f, 16.3f, 19.9f, 18f, 17.8f, 18f)
            // Up and down arrows.
            moveTo(10f, 16.5f); lineTo(10f, 10.5f); moveTo(8.2f, 12.3f); lineTo(10f, 10.5f); lineTo(11.8f, 12.3f)
            moveTo(14f, 10.5f); lineTo(14f, 16.5f); moveTo(12.2f, 14.7f); lineTo(14f, 16.5f); lineTo(15.8f, 14.7f)
        }
    }.build()
}

/** The cloud library's settings, a connection test, and "Start afresh". */
@Composable
fun CloudSettingsDialog(cloud: CloudSync, onDismiss: () -> Unit, onSaved: (String) -> Unit) {
    val saved = remember { cloud.config() }
    var endpoint by remember { mutableStateOf(saved.endpoint) }
    var region by remember { mutableStateOf(saved.region) }
    var bucket by remember { mutableStateOf(saved.bucket) }
    var prefix by remember { mutableStateOf(saved.prefix) }
    var accessKey by remember { mutableStateOf(saved.accessKey) }
    var secretKey by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var confirmAfresh by remember { mutableStateOf(false) }
    val status by cloud.status.collectAsState()
    val scope = rememberCoroutineScope()

    fun current() = CloudConfig(
        endpoint = endpoint.trim(), region = region.trim(), bucket = bucket.trim(), prefix = prefix.trim().trim('/'),
        accessKey = accessKey.trim(), secretKey = secretKey.ifEmpty { saved.secretKey },
    )
    val problem = current().let { c ->
        when {
            c.endpoint.isEmpty() -> null
            !c.endpoint.startsWith("http://") && !c.endpoint.startsWith("https://") -> "The server address starts with https:// (or http://)"
            c.endpoint.substringAfter("://").contains('/') -> "Just the server's address: the bucket has its own field"
            else -> null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cloud library") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Sync this phone's library with a shared library in an S3 bucket. The desktop manager can send these " +
                        "settings over USB (Cloud settings > Send to phone).",
                    style = MaterialTheme.typography.bodySmall,
                )
                Field("Server", endpoint, { endpoint = it }, "https://s3.example.org", KeyboardType.Uri)
                Field("Region", region, { region = it }, "us-east-1")
                Field("Bucket", bucket, { bucket = it })
                Field("Folder (optional)", prefix, { prefix = it })
                Field("Access key", accessKey, { accessKey = it })
                OutlinedTextField(
                    secretKey, { secretKey = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("Secret key") },
                    placeholder = { if (saved.secretKey.isNotEmpty()) Text("Saved (type to change it)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (current().isPlainHttp) {
                    Text(
                        "http:// isn't encrypted: the files can be read on the way. Use https:// unless the server is on your own network.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text(
                    if (status.lastSync > 0) "Last synced " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(status.lastSync))
                    else "Not synced with this library yet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        enabled = !checking && current().isComplete && problem == null,
                        onClick = {
                            checking = true
                            result = "Checking…"
                            scope.launch {
                                result = runCatching { cloud.test(current()) }
                                    .fold({ "Connected: $it file(s) in the cloud library" }, { "Couldn't connect: ${it.message}" })
                                checking = false
                            }
                        },
                    ) { Text("Test") }
                    TextButton(enabled = !status.running, onClick = { confirmAfresh = true }) { Text("Start afresh") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = problem == null, onClick = {
                cloud.saveConfig(current())
                onSaved("Cloud settings saved")
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )

    if (confirmAfresh) {
        AlertDialog(
            onDismissRequest = { confirmAfresh = false },
            title = { Text("Start afresh?") },
            text = {
                Text(
                    "The next sync treats every file as new: files only on this phone are uploaded, files only in the cloud are " +
                        "downloaded, and nothing is deleted on either side. Files that differ are kept in both versions."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    cloud.startAfresh()
                    confirmAfresh = false
                    result = "The next sync starts afresh"
                }) { Text("Start afresh") }
            },
            dismissButton = { TextButton(onClick = { confirmAfresh = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, hint: String = "", keyboard: KeyboardType = KeyboardType.Text) {
    OutlinedTextField(
        value, onChange,
        Modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = { if (hint.isNotEmpty()) Text(hint) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
    )
}
