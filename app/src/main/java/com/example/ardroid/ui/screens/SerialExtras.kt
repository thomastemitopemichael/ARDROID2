package com.example.ardroid.ui.screens

import androidx.compose.ui.unit.dp
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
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
    var logName by remember { mutableStateOf<String?>(null) }
    val logging by com.example.ardroid.serialmonitor.SerialLog.logging.collectAsState()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(logText().toByteArray()) }
        }
    }
    val endings = listOf("CR+LF" to "\r\n", "LF" to "\n", "CR" to "\r")
    var ending by remember { mutableStateOf(prefs.getInt("ending", 0)) }
    LaunchedEffect(ending) { onEnding(endings[ending].second); prefs.edit().putInt("ending", ending).apply() }
    // Each saved command is its own button: one tap sends it.
    val commands = saved.lines().filter { it.isNotBlank() }
    if (commands.isNotEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            commands.forEach { cmd ->
                FilledTonalButton(onClick = { onSend(cmd) }, enabled = canSend) { Text(cmd, maxLines = 1) }
            }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = { ending = (ending + 1) % 3 }) { Text(endings[ending].first) }
        TextButton(onClick = { draft = saved }) { Text(if (commands.isEmpty()) "Add command buttons" else "Edit buttons") }
        TextButton(onClick = {
            if (logging) {
                // Stopping goes straight to naming the file, so the log isn't forgotten.
                com.example.ardroid.serialmonitor.SerialLog.stop()
                logName = serialLogName(projectName).removeSuffix(".txt")
            } else {
                com.example.ardroid.serialmonitor.SerialLog.start()
            }
        }) { Text(if (logging) "Stop logging" else "Start logging") }
        TextButton(onClick = { logName = serialLogName(projectName).removeSuffix(".txt") }) { Text("Save log") }
    }
    logName?.let { name ->
        AlertDialog(
            onDismissRequest = { logName = null },
            title = { Text("Name the log") },
            text = { OutlinedTextField(name, { logName = it }, Modifier.fillMaxWidth(), singleLine = true, suffix = { Text(".txt") }) },
            confirmButton = {
                TextButton(
                    onClick = { logName = null; save.launch(safeFileName(name) + ".txt") },
                    enabled = name.isNotBlank(),
                ) { Text("Save") }
            },
            dismissButton = { TextButton({ logName = null }) { Text("Cancel") } },
        )
    }
    draft?.let { text ->
        AlertDialog(
            onDismissRequest = { draft = null },
            title = { Text("One command per line, one button each") },
            text = { OutlinedTextField(text, { draft = it }, Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()), minLines = 6) },
            confirmButton = { TextButton({ saved = text; prefs.edit().putString("commands", text).apply(); draft = null }) { Text("Save") } },
            dismissButton = { TextButton({ draft = null }) { Text("Cancel") } },
        )
    }
}

/** e.g. "Blink_serial_2026-12-28_22-32-05.txt", or "serial_..." when no project is open. */
private fun serialLogName(projectName: String?): String {
    val project = safeFileName(projectName.orEmpty())
    val time = java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.US).format(java.util.Date())
    return (if (project.isEmpty()) "" else "${project}_") + "serial_$time.txt"
}

private fun safeFileName(name: String) = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
