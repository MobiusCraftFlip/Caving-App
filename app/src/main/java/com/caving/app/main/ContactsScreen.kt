package com.caving.app.main

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.caving.app.AppContainer
import com.caving.app.data.Contact
import com.caving.app.data.Prefs
import com.caving.app.library.TextInputDialog
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(container: AppContainer, onBack: () -> Unit) {
    val prefs = container.prefs
    val scope = rememberCoroutineScope()
    val contacts by prefs.contacts.collectAsState(initial = emptyList())
    val templates by prefs.templates.collectAsState(initial = Prefs.DEFAULT_TEMPLATES)
    var addContact by remember { mutableStateOf(false) }
    var addTemplate by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Contacts & SMS templates") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding)) {
            item { Header("Call-out contacts") { TextButton(onClick = { addContact = true }) { Text("Add") } } }
            if (contacts.isEmpty()) item { Hint("Add the people who know your call-out time.") }
            itemsIndexed(contacts) { i, c ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                        Text(c.name, style = MaterialTheme.typography.titleMedium)
                        Text(c.number, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = {
                        scope.launch { prefs.setContacts(contacts.filterIndexed { j, _ -> j != i }) }
                    }) { Icon(Icons.Default.Delete, "Remove") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }

            item { Header("SMS templates") { TextButton(onClick = { addTemplate = true }) { Text("Add") } } }
            itemsIndexed(templates) { i, t ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(t, Modifier.weight(1f).padding(vertical = 12.dp))
                    IconButton(onClick = {
                        scope.launch { prefs.setTemplates(templates.filterIndexed { j, _ -> j != i }) }
                    }) { Icon(Icons.Default.Delete, "Remove") }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }

    if (addContact) {
        var name by remember { mutableStateOf("") }
        var number by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addContact = false },
            title = { Text("Add contact") },
            text = {
                Column {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                    OutlinedTextField(
                        number, { number = it }, label = { Text("Phone number") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank() && number.isNotBlank(),
                    onClick = {
                        addContact = false
                        scope.launch { prefs.setContacts(contacts + Contact(name.trim(), number.trim())) }
                    },
                ) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { addContact = false }) { Text("Cancel") } },
        )
    }
    if (addTemplate) {
        TextInputDialog(
            title = "Add SMS template",
            initial = "",
            confirm = "Add",
            onDismiss = { addTemplate = false },
            onConfirm = { t ->
                addTemplate = false
                scope.launch { prefs.setTemplates(templates + t) }
            },
        )
    }
}

@Composable
private fun Header(text: String, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
        action()
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}
