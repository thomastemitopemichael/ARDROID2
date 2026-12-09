package com.example.ardroid.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ardroid.core.model.UsbDeviceEntry
import com.example.ardroid.uploader.UploadUiState

/** Pick the board's USB serial device, see whether Android granted access, and grant it. */
@Composable
fun UsbDevicesDialog(
    devices: List<UsbDeviceEntry>,
    selectedDeviceId: Int?,
    onSelect: (Int) -> Unit,
    onRequestPermission: (Int) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(Unit) { onRefresh() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("USB board") },
        text = {
            Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (devices.isEmpty()) {
                    Text(
                        "No USB device detected.\n\n" +
                            "Plug the board into this device with a USB OTG cable or adapter (use a data cable, not a " +
                            "charge-only one), then tap Refresh.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                devices.forEach { d ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(d.deviceId) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = d.deviceId == selectedDeviceId, onClick = { onSelect(d.deviceId) })
                        Column(modifier = Modifier.weight(1f)) {
                            Text(d.productName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                "${d.driverKind.label} • %04X:%04X".format(d.vendorId, d.productId),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                if (d.hasPermission) "Access allowed" else "Android has not allowed access yet",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (d.hasPermission) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                            )
                        }
                        if (!d.hasPermission) {
                            OutlinedButton(onClick = {
                                onSelect(d.deviceId)
                                onRequestPermission(d.deviceId)
                            }) { Text("Allow") }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = { TextButton(onClick = onRefresh) { Text("Refresh") } },
    )
}

/** Progress, live log and plain-language result of an upload. */
@Composable
fun UploadProgressDialog(
    state: UploadUiState,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val title = when {
        !state.finished -> "Uploading to ${state.boardName}"
        state.success -> "Upload complete"
        else -> "Upload failed"
    }
    AlertDialog(
        onDismissRequest = { if (state.finished) onDismiss() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LinearProgressIndicator(
                    progress = { state.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = when {
                        state.finished && !state.success -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.primary
                    },
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        if (state.finished) state.message else state.stage,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("${(state.progress * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                }
                if (!state.finished) {
                    Text(
                        "Keep the cable connected. If it stays on \"Resetting the board\", hold the BOOT button on the board " +
                            "and tap EN/RESET.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val scroll = rememberScrollState()
                LaunchedEffect(state.log.size) { scroll.animateScrollTo(scroll.maxValue) }
                SelectionContainer {
                    Text(
                        text = state.log.joinToString("\n").ifBlank { "..." },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 190.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                            .verticalScroll(scroll)
                            .padding(8.dp)
                            .testTag("upload_log"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = state.finished, modifier = Modifier.testTag("upload_close")) {
                Text(if (state.finished) "Close" else "Working...")
            }
        },
        dismissButton = {
            TextButton(onClick = { clipboard.setText(AnnotatedString(state.log.joinToString("\n"))) }) {
                Text("Copy log")
            }
        },
    )
}
