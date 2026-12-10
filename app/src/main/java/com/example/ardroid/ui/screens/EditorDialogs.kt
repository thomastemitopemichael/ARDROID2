package com.example.ardroid.ui.screens

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.ardroid.core.model.PlatformFamily
import com.example.ardroid.examples.ExampleGroup
import com.example.ardroid.examples.ExampleSketch

/** Example browser: groups first, then the sketches of the chosen group (like ArduinoDroid's Examples menu). */
@Composable
fun ExamplesDialog(
    groups: List<ExampleGroup>,
    onPick: (ExampleSketch) -> Unit,
    onDismiss: () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val current = groups.firstOrNull { it.title == open }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (current == null) "Examples" else current.title) },
        text = {
            if (groups.isEmpty()) {
                Text("No examples found. Install a board package or a library that contains examples.")
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                    if (current == null) {
                        items(groups, key = { it.title }) { g ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { open = g.title }.padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(g.title, style = MaterialTheme.typography.bodyLarge)
                                Text("${g.items.size}", style = MaterialTheme.typography.labelMedium)
                            }
                            HorizontalDivider()
                        }
                    } else {
                        items(current.items, key = { it.name + (it.folder?.path ?: "") }) { ex ->
                            Text(
                                ex.name,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.fillMaxWidth().clickable { onPick(ex) }.padding(vertical = 12.dp),
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (current != null) TextButton(onClick = { open = null }) { Text("Back") }
            else TextButton(onClick = onDismiss) { Text("Close") }
        },
        dismissButton = {
            if (current != null) TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

/** Asks where to write a precompiled ESP32 .bin (the other formats need no address). */
@Composable
fun BinaryUploadDialog(
    family: PlatformFamily?,
    fileLabel: String,
    onConfirm: (offset: Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    val presets = listOf(
        "Application image  (0x10000)" to 0x10000,
        "Merged / full flash image  (0x0)" to 0x0,
        "Bootloader  (0x1000, ESP32/S2)" to 0x1000,
        "Partition table  (0x8000)" to 0x8000,
        "Custom address" to -1,
    )
    var choice by rememberSaveable { mutableStateOf(0) }
    var custom by rememberSaveable { mutableStateOf("0x10000") }
    val needsAddress = family == PlatformFamily.ESP32
    val parsedCustom = custom.trim().removePrefix("0x").removePrefix("0X").toLongOrNull(16)
    val valid = !needsAddress || choice != presets.lastIndex || (parsedCustom != null && parsedCustom in 0..0x3FFFFFF)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Upload precompiled file") },
        text = {
            Column {
                Text(fileLabel, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.padding(4.dp))
                if (needsAddress) {
                    Text("Flash address", style = MaterialTheme.typography.labelLarge)
                    presets.forEachIndexed { i, (label, _) ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { choice = i },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = choice == i, onClick = { choice = i })
                            Spacer(Modifier.width(4.dp))
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (choice == presets.lastIndex) {
                        OutlinedTextField(
                            value = custom,
                            onValueChange = { custom = it },
                            label = { Text("Hex address, e.g. 0x10000") },
                            singleLine = true,
                            isError = parsedCustom == null,
                        )
                    }
                } else {
                    Text("The file is written with the uploader of the selected board. Nothing is compiled.")
                }
            }
        },
        confirmButton = {
            Button(
                enabled = valid,
                onClick = {
                    if (!needsAddress) onConfirm(null)
                    else onConfirm(if (choice == presets.lastIndex) parsedCustom!!.toInt() else presets[choice].second)
                },
            ) { Text("Upload") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
