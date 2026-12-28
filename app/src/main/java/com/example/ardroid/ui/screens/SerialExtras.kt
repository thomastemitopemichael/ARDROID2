package com.example.ardroid.ui.screens

import androidx.compose.ui.unit.dp
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

@Composable
fun SerialExtras(canSend: Boolean, onSend: (String) -> Unit, logText: () -> String, onEnding: (String) -> Unit, projectName: String? = null) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("serial", Context.MODE_PRIVATE) }
    var saved by remember { mutableStateOf(prefs.getString("commands", "") ?: "") }
    var draft by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(logText().toByteArray()) }
        }
    }
    val endings = listOf("CR+LF" to "\r\n", "LF" to "\n", "CR" to "\r")
    var ending by remember { mutableStateOf(prefs.getInt("ending", 0)) }
    LaunchedEffect(ending) { onEnding(endings[ending].second); prefs.edit().putInt("ending", ending).apply() }
    Row {
        TextButton(onClick = { ending = (ending + 1) % 3 }) { Text(endings[ending].first) }
        TextButton(onClick = { menu = true }) { Text("Commands") }
        DropdownMenu(menu, { menu = false }) {
            saved.lines().filter { it.isNotBlank() }.forEach { cmd ->
                DropdownMenuItem(text = { Text(cmd) }, enabled = canSend, onClick = { menu = false; onSend(cmd) })
            }
            DropdownMenuItem(text = { Text("Edit list...") }, onClick = { menu = false; draft = saved })
        }
        TextButton(onClick = { save.launch(serialLogName(projectName)) }) { Text("Save log") }
    }
    draft?.let { text ->
        AlertDialog(
            onDismissRequest = { draft = null },
            title = { Text("Commands, one per line") },
            text = { OutlinedTextField(text, { draft = it }, Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()), minLines = 6) },
            confirmButton = { TextButton({ saved = text; prefs.edit().putString("commands", text).apply(); draft = null }) { Text("Save") } },
            dismissButton = { TextButton({ draft = null }) { Text("Cancel") } },
        )
    }
}

/** e.g. "Blink_serial_2026-12-28_22-32-05.txt", or "serial_..." when no project is open. */
private fun serialLogName(projectName: String?): String {
    val project = projectName.orEmpty().replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
    val time = java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.US).format(java.util.Date())
    return (if (project.isEmpty()) "" else "${project}_") + "serial_$time.txt"
}
