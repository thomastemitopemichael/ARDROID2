package com.example.ardroid.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ardroid.extensions.ExtensionRegistry
import com.example.ardroid.extensions.ExtensionTestKind

@Composable
fun ExtensionsScreen(
    enabledIds: Set<String>,
    testOutput: String,
    testRunning: Boolean,
    onSetEnabled: (String, Boolean) -> Unit,
    onRunTest: (ExtensionTestKind) -> Unit,
    onOpenStm8Tools: () -> Unit = {},
    onOpenStm8Debugger: () -> Unit = {},
    onOpenCh32vTools: () -> Unit = {},
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("extensions_screen"),
        contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("Extensions", style = MaterialTheme.typography.headlineMedium) }
        items(ExtensionRegistry.all.size) { i ->
            val ext = ExtensionRegistry.all[i]
            val on = ext.id in enabledIds
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(ext.name, style = MaterialTheme.typography.titleMedium)
                            Text("v${ext.version}", style = MaterialTheme.typography.labelSmall)
                        }
                        Switch(
                            checked = on,
                            onCheckedChange = { onSetEnabled(ext.id, it) },
                            modifier = Modifier.testTag("ext_switch_${ext.id}"),
                        )
                    }
                    Text(ext.description, style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Adds: " + ext.features.joinToString(", ") { it.label },
                        style = MaterialTheme.typography.labelMedium,
                    )
                    if (on) {
                        ext.screens.forEach { screen ->
                            Text(screen.title, style = MaterialTheme.typography.titleSmall)
                            when (screen.id) {
                                "${ExtensionRegistry.FRAMEWORK_TEST_ID}/tools" ->
                                    Button(onClick = { onRunTest(ExtensionTestKind.BUNDLED_TOOL) }, enabled = !testRunning) {
                                        Text("Run bundled tool")
                                    }
                                "${ExtensionRegistry.CH32V_ID}/tools" ->
                                    Row(modifier = Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { onRunTest(ExtensionTestKind.RISCV) }, enabled = !testRunning) { Text("Test RISC-V") }
                                        Button(onClick = { onRunTest(ExtensionTestKind.MINICHLINK) }, enabled = !testRunning) { Text("Test minichlink") }
                                        Button(onClick = onOpenCh32vTools, modifier = Modifier.testTag("open_ch32v_tools")) { Text("Flash, read and terminal") }
                                    }
                                "${ExtensionRegistry.STM8_ID}/tools" ->
                                    Row(modifier = Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { onRunTest(ExtensionTestKind.SDCC) }, enabled = !testRunning) { Text("Test SDCC") }
                                        Button(onClick = { onRunTest(ExtensionTestKind.ST_LINK) }, enabled = !testRunning) { Text("Test ST-Link") }
                                        Button(onClick = onOpenStm8Tools, modifier = Modifier.testTag("open_stm8_tools")) { Text("Hex and memory tools") }
                                        OutlinedButton(onClick = onOpenStm8Debugger, modifier = Modifier.testTag("open_stm8_debugger")) { Text("Debugger") }
                                    }
                            }
                        }
                    }
                }
            }
        }
        item {
            Text(
                if (testRunning) "Running test..." else "Test output",
                style = MaterialTheme.typography.titleSmall,
            )
            SelectionContainer {
                Text(
                    testOutput.ifBlank { "Switch an extension on, then run one of its tests." },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth().testTag("extension_test_output"),
                )
            }
        }
    }
}
