package com.example.ardroid.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ardroid.stm8.OptionBytes
import com.example.ardroid.stm8.Stm8OptionBytes
import com.example.ardroid.ui.Stm8Region
import com.example.ardroid.ui.Stm8Slot
import com.example.ardroid.ui.Stm8ToolsController
import com.example.ardroid.ui.Stm8ToolsState
import com.example.ui.theme.MonoFontFamily

// ---------------------------------------------------------------------------------------------------------------
// Chip tab: read / write flash, option bytes, log
// ---------------------------------------------------------------------------------------------------------------

@Composable
internal fun ChipTab(s: Stm8ToolsState, controller: Stm8ToolsController, modifier: Modifier) {
    var confirmWrite by remember { mutableStateOf(false) }
    Column(modifier = modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Memory", style = MaterialTheme.typography.titleSmall)
        Text(
            "Reads use the region chosen above (${s.region.label}). Writing is for flash only. Option bytes are below.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            Button(onClick = { controller.readChip(Stm8Slot.A) }, enabled = !s.busy, modifier = Modifier.testTag("stm8_read_a")) { Text("Read into A") }
            OutlinedButton(onClick = { controller.readChip(Stm8Slot.B) }, enabled = !s.busy) { Text("Read into B") }
            OutlinedButton(onClick = { controller.verifyChipAgainstBuild() }, enabled = !s.busy) { Text("Verify against build") }
        }
        val a = s.a
        val canWrite = a != null && a.region == Stm8Region.FLASH && !s.busy
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { confirmWrite = true }, enabled = canWrite, modifier = Modifier.testTag("stm8_write_a")) { Text("Write A to chip") }
            Text(
                when {
                    a == null -> "Load or read an image into A first."
                    a.region != Stm8Region.FLASH -> "A is not a flash image."
                    else -> "Only blocks that differ are programmed, then everything is verified."
                },
                style = MaterialTheme.typography.labelSmall,
            )
        }
        HorizontalDivider()
        OptionBytesCard(s, controller)
        if (s.log.isNotEmpty()) {
            HorizontalDivider()
            Text("Log", style = MaterialTheme.typography.titleSmall)
            Text(s.log, fontFamily = MonoFontFamily, fontSize = 11.sp, modifier = Modifier.fillMaxWidth().testTag("stm8_log"))
        }
    }
    if (confirmWrite) {
        AlertDialog(
            onDismissRequest = { confirmWrite = false },
            title = { Text("Write image A to the chip?") },
            text = { Text("The flash of ${s.device.mcu.uppercase()} will be reprogrammed with image A (${s.a?.label ?: ""}) and the chip will be reset.") },
            confirmButton = { TextButton(onClick = { confirmWrite = false; controller.writeAToChip() }) { Text("Write") } },
            dismissButton = { TextButton(onClick = { confirmWrite = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun OptionBytesCard(s: Stm8ToolsState, controller: Stm8ToolsController) {
    var confirm by remember { mutableStateOf(false) }
    Text("Option bytes", style = MaterialTheme.typography.titleSmall)
    val onChip = s.optionsOnChip
    val edited = s.optionsEdited
    if (onChip == null || edited == null) {
        Text("Read them first. Bit meanings follow the STM8S003/S103 datasheet; check yours for other parts.", style = MaterialTheme.typography.bodySmall)
        Button(onClick = { controller.readOptions() }, enabled = !s.busy, modifier = Modifier.testTag("stm8_read_options")) { Text("Read option bytes") }
        return
    }
    if (onChip.isReadProtected) {
        Text("Read-out protection is ON: flash reads return 00 until it is switched off (which erases the chip).", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    for (def in Stm8OptionBytes.defs) {
        val consistent = edited.isConsistent(def)
        Column(modifier = Modifier.padding(top = 6.dp)) {
            Text(
                "${def.id}  ${def.name}   0x%04X = %02X".format(def.address, edited.value(def)) +
                    (edited.complementValue(def)?.let { "  (complement %02X)".format(it) } ?: ""),
                fontFamily = MonoFontFamily, fontSize = 12.sp,
            )
            if (consistent == false) {
                Text("Complement does not match: the chip ignores this byte. Writing a value fixes it.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
            }
            for (f in Stm8OptionBytes.fieldsOf(def)) OptionFieldRow(f, edited, controller)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        val changed = onChip.changedAddresses(edited)
        Button(onClick = { confirm = true }, enabled = changed.isNotEmpty() && !s.busy, modifier = Modifier.testTag("stm8_write_options")) {
            Text(if (changed.isEmpty()) "No changes" else "Write ${changed.size} changed byte(s)")
        }
        OutlinedButton(onClick = { controller.resetOptionEdits() }, enabled = changed.isNotEmpty()) { Text("Undo edits") }
        OutlinedButton(onClick = { controller.readOptions() }, enabled = !s.busy) { Text("Read again") }
    }
    if (confirm) {
        val warnings = edited.warningsComparedTo(onChip)
        var understood by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Write option bytes?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(onChip.changedAddresses(edited).joinToString("\n") { "0x%04X: %02X -> %02X".format(it, onChip.byteAt(it), edited.byteAt(it)) }, fontFamily = MonoFontFamily, fontSize = 12.sp)
                    warnings.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    if (warnings.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = understood, onCheckedChange = { understood = it })
                            Text("I understand", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { confirm = false; controller.writeOptions() }, enabled = warnings.isEmpty() || understood) { Text("Write") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun OptionFieldRow(f: Stm8OptionBytes.Field, edited: OptionBytes, controller: Stm8ToolsController) {
    val v = edited.fieldValue(f)
    Column(modifier = Modifier.padding(start = 8.dp, top = 2.dp)) {
        when {
            f.width == 1 -> Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = v == 1, onCheckedChange = { controller.editOption(f, if (it) 1 else 0) })
                Text("  ${f.name}", style = MaterialTheme.typography.bodyMedium)
            }
            f.values.isNotEmpty() -> {
                Text(f.name, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    f.values.forEach { (value, label) ->
                        FilterChip(selected = v == value, onClick = { controller.editOption(f, value) }, label = { Text(label) })
                    }
                    if (!f.values.containsKey(v)) FilterChip(selected = true, onClick = {}, label = { Text("%02X".format(v)) })
                }
            }
            else -> {
                var text by remember(v) { mutableStateOf("%02X".format(v)) }
                OutlinedTextField(
                    value = text,
                    onValueChange = { new ->
                        text = new
                        val parsed = new.trim().toIntOrNull(16)
                        if (parsed != null && parsed in 0..f.mask) controller.editOption(f, parsed)
                    },
                    label = { Text("${f.name} (hex)") },
                    singleLine = true,
                    modifier = Modifier.width(160.dp),
                )
            }
        }
        Text(f.description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Size tab
// ---------------------------------------------------------------------------------------------------------------

@Composable
internal fun SizeTab(s: Stm8ToolsState, controller: Stm8ToolsController, modifier: Modifier) {
    val pickMap = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.loadSizeFromMap(uri)
    }
    Column(modifier = modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            Button(onClick = { controller.loadSizeFromBuild() }, modifier = Modifier.testTag("stm8_size_build")) { Text("From last build") }
            OutlinedButton(onClick = { pickMap.launch(arrayOf("*/*")) }) { Text("Pick .map file") }
        }
        if (s.sizeNote.isNotEmpty()) Text(s.sizeNote, style = MaterialTheme.typography.bodySmall)
        val z = s.size
        if (z != null) {
            Text("Flash: ${z.flashUsed} of ${z.flashTotal} bytes (${z.flashPercent}%)", style = MaterialTheme.typography.titleSmall)
            LinearProgressIndicator(progress = { (z.flashUsed.toFloat() / z.flashTotal.coerceAtLeast(1)).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            val ram = z.ramStatic
            if (ram != null) {
                Text(
                    "RAM: $ram bytes of variables + ${z.stackReserve ?: 0} bytes stack area, of ${z.ramTotal} (${z.ramPercent ?: 0}%)",
                    style = MaterialTheme.typography.titleSmall,
                )
                LinearProgressIndicator(
                    progress = { (((ram + (z.stackReserve ?: 0)).toFloat()) / z.ramTotal.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (z.areas.isNotEmpty()) {
                HorizontalDivider()
                Text("Memory areas", style = MaterialTheme.typography.titleSmall)
                z.areas.forEach {
                    Text("%-10s %-7s 0x%04X  %5d bytes".format(it.name, it.region.label, it.address, it.size), fontFamily = MonoFontFamily, fontSize = 12.sp)
                }
            }
            if (z.biggestSymbols.isNotEmpty()) {
                HorizontalDivider()
                Text("Biggest symbols in flash (size = distance to the next symbol, so approximate)", style = MaterialTheme.typography.titleSmall)
                z.biggestSymbols.forEach {
                    Text("%5d  %s  (%s)".format(it.estimatedSize, it.name, it.module), fontFamily = MonoFontFamily, fontSize = 12.sp)
                }
            }
        }
    }
}
