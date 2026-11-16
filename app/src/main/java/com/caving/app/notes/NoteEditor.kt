package com.caving.app.notes

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.caving.app.AppContainer
import com.caving.app.cave.LocalUserActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Plain text / Markdown editor that saves automatically. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteEditor(container: AppContainer, rel: String, onBack: () -> Unit) {
    val repo = container.library
    val userActivity = LocalUserActivity.current
    var value by remember(rel) { mutableStateOf<TextFieldValue?>(null) }
    var savedText by remember(rel) { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }

    LaunchedEffect(rel) {
        val t = runCatching { repo.readText(rel) }.getOrDefault("")
        value = TextFieldValue(t, TextRange(t.length))
        savedText = t
    }

    // Debounced autosave.
    val current = value?.text
    LaunchedEffect(current) {
        if (current == null || current == savedText) return@LaunchedEffect
        status = "Editing…"
        delay(800)
        // A failed save (e.g. storage full) must not crash the app underground; the text stays
        // in the editor and the next edit or flush tries again.
        status = try {
            repo.writeText(rel, current)
            savedText = current
            "Saved " + SimpleDateFormat("HH:mm:ss", Locale.UK).format(Date())
        } catch (e: IOException) {
            "NOT SAVED: ${e.message}"
        }
    }

    // Always flush on leaving the screen or when the phone screen turns off.
    val latest by rememberUpdatedState(current to savedText)
    fun flush() {
        val (text, saved) = latest
        if (text != null && text != saved) {
            savedText = text
            container.appScope.launch { runCatching { repo.writeText(rel, text) } }
        }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) flush() }
        owner.lifecycle.addObserver(obs)
        onDispose {
            owner.lifecycle.removeObserver(obs)
            flush()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(repo.nameOf(rel), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (status.isNotEmpty()) {
                            Text(status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    TextButton(onClick = {
                        val v = value ?: return@TextButton
                        val stamp = "\n[" + SimpleDateFormat("HH:mm", Locale.UK).format(Date()) + "] "
                        val start = v.selection.min
                        val newText = v.text.substring(0, start) + stamp + v.text.substring(v.selection.max)
                        value = TextFieldValue(newText, TextRange(start + stamp.length))
                        userActivity()
                    }) { Text("+ Time") }
                },
            )
        },
    ) { padding ->
        val v = value ?: return@Scaffold
        OutlinedTextField(
            value = v,
            onValueChange = {
                if (it.text != value?.text) userActivity() // typing counts as use in cave mode
                value = it
            },
            modifier = Modifier
                .padding(padding)
                .imePadding()
                .padding(8.dp)
                .fillMaxSize(),
            textStyle = MaterialTheme.typography.bodyLarge,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
    }
}
