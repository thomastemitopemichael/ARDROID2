package com.example.ardroid.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.example.ardroid.boardmanager.BoardMenu
import com.example.ardroid.boardmanager.BoardOptionsState

/**
 * "<Board name>" dialog listing every option of the board (PSRAM, Flash Size, Partition Scheme, CPU Frequency, ...)
 * as a drop-down row, like the Arduino IDE's Tools menu.
 */
@Composable
fun BoardOptionsDialog(
    state: BoardOptionsState,
    onDismiss: () -> Unit,
    onSave: (Map<String, String>) -> Unit,
) {
    val selection = remember(state) { mutableStateMapOf<String, String>().apply { putAll(state.selections) } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(state.boardName) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag("board_options_list"),
            ) {
                state.menus.forEach { menu ->
                    BoardOptionRow(
                        menu = menu,
                        selectedId = selection[menu.id] ?: menu.values.first().id,
                        onSelect = { selection[menu.id] = it },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(selection.toMap()) }, modifier = Modifier.testTag("board_options_ok")) {
                Text("OK")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    state.menus.forEach { selection[it.id] = it.values.first().id }
                }) { Text("Defaults") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun BoardOptionRow(
    menu: BoardMenu,
    selectedId: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = menu.values.firstOrNull { it.id == selectedId }?.label ?: selectedId
    val titleColor = MaterialTheme.colorScheme.primary

    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = true }
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = titleColor)) { append("${menu.title}: ") }
                    append(selectedLabel)
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(22.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            menu.values.forEach { v ->
                DropdownMenuItem(
                    text = {
                        Text(
                            v.label,
                            color = if (v.id == selectedId) titleColor else MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    onClick = {
                        onSelect(v.id)
                        expanded = false
                    },
                )
            }
        }
    }
}
