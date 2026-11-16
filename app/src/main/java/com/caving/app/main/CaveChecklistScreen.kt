package com.caving.app.main

import android.Manifest
import android.content.Intent
import android.provider.Settings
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.caving.app.AppContainer
import com.caving.app.cave.ScreenOff
import com.caving.app.ui.common.hasPermission
import com.caving.app.ui.common.rememberResumeCount
import kotlinx.coroutines.launch

private val COMMS_PERMISSIONS = buildList {
    add(Manifest.permission.CALL_PHONE)
    add(Manifest.permission.SEND_SMS)
    add(Manifest.permission.READ_PHONE_STATE)
    add(Manifest.permission.READ_CONTACTS)
    // The lock-screen notification is how you get back into cave mode without unlocking.
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaveChecklistScreen(
    container: AppContainer,
    rel: String,
    onBack: () -> Unit,
    onStart: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resume = rememberResumeCount()

    val airplane by container.radio.airplaneMode().collectAsState(initial = container.radio.isAirplaneOn())
    var fileCount by remember { mutableIntStateOf(-1) }
    LaunchedEffect(rel) { fileCount = container.library.countFiles(rel) }

    var permsTick by remember { mutableIntStateOf(0) }
    val permsGranted = remember(resume, permsTick) { COMMS_PERMISSIONS.all { context.hasPermission(it) } }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permsTick++
    }

    var lockTileChecked by remember { mutableStateOf(false) }

    var adminTick by remember { mutableIntStateOf(0) }
    val screenOffAllowed = remember(resume, adminTick) { ScreenOff.isAllowed(context) }
    val adminLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { adminTick++ }
    val screenOffSeconds by container.prefs.caveScreenOffSeconds.collectAsState(initial = 60)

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
                    else -> "$fileCount files stored on the phone. Cave mode opens here; the rest of the library is still reachable."
                },
            )

            Item(
                ok = permsGranted,
                title = "Permissions",
                body = if (permsGranted) "Granted." else "Needed for the lock-screen notification (to get back into the app without unlocking), and to call, text, search contacts and detect signal.",
            ) {
                if (!permsGranted) OutlinedButton(onClick = { permLauncher.launch(COMMS_PERMISSIONS) }) { Text("Grant") }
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
                title = "Check the lock screen",
                body = "Lock the phone and swipe down. You should see the \"Cave mode is on\" notification " +
                    "(tap it to get back in), and the Aeroplane tile should work without unlocking. " +
                    "On Samsung: Settings > Notifications > Lock screen notifications must be on, and " +
                    "Settings > Lock screen > Secure lock settings > \"Lock network and security\" must be off.",
            ) {
                Checkbox(checked = lockTileChecked, onCheckedChange = { lockTileChecked = it })
            }

            Item(
                ok = screenOffAllowed && screenOffSeconds > 0,
                title = "Screen auto-off",
                body = when {
                    !screenOffAllowed -> "Not allowed yet. Without it, the screen stays on for the phone's full screen " +
                        "timeout whenever cave mode is showing (the normal lock screen turns off after about 10 s)."
                    screenOffSeconds == 0 -> "Allowed, but switched off below."
                    else -> "The screen turns off after ${label(screenOffSeconds)} without a touch, or " +
                        "${ScreenOff.WAKE_SECONDS} s after it's woken if nobody touches it. Press power to come straight back."
                } + "\n\nAfter the app turns the screen off, the next full unlock needs your PIN or pattern rather " +
                    "than a fingerprint. To uninstall the app, first turn this off in Settings > Security > Device admin apps.",
                below = if (screenOffAllowed) ({
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ScreenOff.CHOICES.forEach { s ->
                            FilterChip(
                                selected = s == screenOffSeconds,
                                onClick = { scope.launch { container.prefs.setCaveScreenOffSeconds(s) } },
                                label = { Text(if (s == 0) "Never" else label(s)) },
                            )
                        }
                    }
                }) else null,
            ) {
                if (!screenOffAllowed) OutlinedButton(onClick = { adminLauncher.launch(ScreenOff.requestIntent(context)) }) { Text("Allow") }
            }

            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    scope.launch {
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
private fun label(seconds: Int) = if (seconds % 60 == 0) "${seconds / 60} min" else "$seconds s"

@Composable
private fun Item(
    ok: Boolean,
    title: String,
    body: String,
    below: (@Composable () -> Unit)? = null,
    action: @Composable () -> Unit = {},
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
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
        if (below != null) {
            Spacer(Modifier.height(12.dp))
            below()
        }
        }
    }
}
