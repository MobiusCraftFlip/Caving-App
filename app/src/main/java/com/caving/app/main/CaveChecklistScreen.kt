package com.caving.app.main

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.caving.app.AppContainer
import com.caving.app.ui.common.hasPermission
import com.caving.app.ui.common.rememberResumeCount
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val COMMS_PERMISSIONS = arrayOf(
    Manifest.permission.CALL_PHONE,
    Manifest.permission.SEND_SMS,
    Manifest.permission.READ_PHONE_STATE,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaveChecklistScreen(
    container: AppContainer,
    rel: String,
    onBack: () -> Unit,
    onContacts: () -> Unit,
    onStart: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as Activity
    val scope = rememberCoroutineScope()
    val resume = rememberResumeCount()

    val airplane by container.radio.airplaneMode().collectAsState(initial = container.radio.isAirplaneOn())
    val contacts by container.prefs.contacts.collectAsState(initial = emptyList())
    var fileCount by remember { mutableIntStateOf(-1) }
    LaunchedEffect(rel) { fileCount = container.library.countFiles(rel) }

    var permsTick by remember { mutableIntStateOf(0) }
    val permsGranted = remember(resume, permsTick) { COMMS_PERMISSIONS.all { context.hasPermission(it) } }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permsTick++
    }

    var lockTileChecked by remember { mutableStateOf(false) }

    // Brightness: preview it live on this window, restore on leave.
    var useSystemBrightness by remember { mutableStateOf(false) }
    var brightness by remember { mutableFloatStateOf(0.15f) }
    LaunchedEffect(Unit) {
        val b = container.prefs.brightness.first()
        useSystemBrightness = b < 0f
        if (b >= 0f) brightness = b
    }
    DisposableEffect(useSystemBrightness, brightness) {
        val w = activity.window
        w.attributes = w.attributes.apply {
            screenBrightness = if (useSystemBrightness) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else brightness
        }
        onDispose {
            w.attributes = w.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Before you go underground") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Item(
                ok = fileCount > 0,
                title = "Trip folder: " + (if (rel.isEmpty()) "Library (everything)" else container.library.nameOf(rel)),
                body = when {
                    fileCount < 0 -> "Counting files…"
                    fileCount == 0 -> "This folder is empty. Import surveys, topos and descriptions first."
                    else -> "$fileCount files stored on the phone. Only this folder will be browsable in cave mode."
                },
            )

            Item(
                ok = permsGranted,
                title = "Phone & SMS permissions",
                body = if (permsGranted) "Granted." else "Needed to call, text and detect signal from the lock screen.",
            ) {
                if (!permsGranted) OutlinedButton(onClick = { permLauncher.launch(COMMS_PERMISSIONS) }) { Text("Grant") }
            }

            Item(
                ok = contacts.isNotEmpty(),
                title = "Call-out contacts",
                body = if (contacts.isEmpty()) "None saved. You can still type a number." else contacts.joinToString { it.name },
            ) {
                OutlinedButton(onClick = onContacts) { Text("Edit") }
            }

            Item(
                ok = airplane,
                title = "Aeroplane mode",
                body = if (airplane) "On. Radios are off, which saves a lot of battery." else
                    "Off. Turn it on: searching for signal underground drains the battery fast.",
            ) {
                if (!airplane) OutlinedButton(onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)) }
                }) { Text("Open settings") }
            }

            Item(
                ok = lockTileChecked,
                title = "Check Quick Settings works on the lock screen",
                body = "Lock the phone, swipe down, and check the Aeroplane tile works without unlocking. " +
                    "On Samsung, turn off Settings > Lock screen > Secure lock settings > \"Lock network and security\".",
            ) {
                Checkbox(checked = lockTileChecked, onCheckedChange = { lockTileChecked = it })
            }

            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(16.dp)) {
                    Text("Screen brightness in cave mode", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Use system brightness", Modifier.weight(1f))
                        Switch(checked = useSystemBrightness, onCheckedChange = { useSystemBrightness = it })
                    }
                    if (!useSystemBrightness) {
                        Slider(value = brightness, onValueChange = { brightness = it }, valueRange = 0.01f..1f)
                        Text("${(brightness * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    scope.launch {
                        container.prefs.setBrightness(if (useSystemBrightness) -1f else brightness)
                        container.prefs.startCave(rel)
                        onStart()
                    }
                },
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) { Text("Start cave mode") }
            Text(
                "Exiting cave mode requires unlocking the phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Item(ok: Boolean, title: String, body: String, action: @Composable () -> Unit = {}) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (ok) "✓" else "!",
                color = if (ok) Color(0xFF81C784) else MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(end = 16.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            action()
        }
    }
}
