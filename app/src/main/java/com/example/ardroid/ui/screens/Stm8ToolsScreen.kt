package com.example.ardroid.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ardroid.stm8.HexDiff
import com.example.ardroid.stm8.HexDocument
import com.example.ardroid.stm8.HexText
import com.example.ardroid.stm8.Stm8Device
import com.example.ardroid.ui.Stm8Image
import com.example.ardroid.ui.Stm8Region
import com.example.ardroid.ui.Stm8Slot
import com.example.ardroid.ui.Stm8Tab
import com.example.ardroid.ui.Stm8ToolsController
import com.example.ardroid.ui.Stm8ToolsState
import com.example.ui.theme.MonoFontFamily

/** Hex viewer/editor, image comparison, chip read/write, option bytes and size report for STM8 boards. */
@Composable
fun Stm8ToolsScreen(controller: Stm8ToolsController) {
    val s by controller.state.collectAsState()
    LaunchedEffect(Unit) { controller.onScreenOpened() }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp).testTag("stm8_tools_screen")) {
        Text("STM8 hex and memory tools", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp),
        ) {
            Stm8Device.all.forEach { d ->
                FilterChip(selected = s.device == d, onClick = { controller.setDevice(d) }, label = { Text(d.mcu.uppercase()) })
            }
            Stm8Region.values().forEach { r ->
                FilterChip(selected = s.region == r, onClick = { controller.setRegion(r) }, label = { Text(r.label) })
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        ) {
            Stm8Tab.values().forEach { t ->
                FilterChip(
                    selected = s.tab == t,
                    onClick = { controller.setTab(t) },
                    label = { Text(t.label) },
                    modifier = Modifier.testTag("stm8_tab_${t.name.lowercase()}"),
                )
            }
        }
        if (s.busy) {
            val p = s.progress
            if (p != null) LinearProgressIndicator(progress = { p.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Text(s.status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp).testTag("stm8_status"))
        when (s.tab) {
            Stm8Tab.HEX -> HexTab(s, controller, Modifier.weight(1f))
            Stm8Tab.COMPARE -> CompareTab(s, controller, Modifier.weight(1f))
            Stm8Tab.CHIP -> ChipTab(s, controller, Modifier.weight(1f))
            Stm8Tab.SIZE -> SizeTab(s, controller, Modifier.weight(1f))
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Hex tab
// ---------------------------------------------------------------------------------------------------------------

@Composable
private fun SourceRow(slot: Stm8Slot, image: Stm8Image?, busy: Boolean, controller: Stm8ToolsController, pickFile: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState()),
    ) {
        Text("${slot.name}:", style = MaterialTheme.typography.titleSmall)
        OutlinedButton(onClick = { controller.loadBuild(slot) }, enabled = !busy) { Text("Build") }
        OutlinedButton(onClick = pickFile, enabled = !busy) { Text("File") }
        OutlinedButton(onClick = { controller.readChip(slot) }, enabled = !busy) { Text("Chip") }
        if (image != null) TextButton(onClick = { controller.clearSlot(slot) }) { Text("Clear") }
        Text(image?.label ?: "empty", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun HexTab(s: Stm8ToolsState, controller: Stm8ToolsController, modifier: Modifier) {
    val pickA = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.loadFile(Stm8Slot.A, uri)
    }
    val saveHex = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) controller.saveA(uri, asBin = false)
    }
    val saveBin = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) controller.saveA(uri, asBin = true)
    }
    var editAt by remember { mutableStateOf<Int?>(null) }
    var showGoto by remember { mutableStateOf(false) }
    var showFind by remember { mutableStateOf(false) }
    var findFrom by remember { mutableStateOf(0) }

    Column(modifier = modifier) {
        SourceRow(Stm8Slot.A, s.a, s.busy, controller) { pickA.launch(arrayOf("*/*")) }
        val a = s.a
        if (a != null) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
            ) {
                OutlinedButton(onClick = { controller.undo() }, enabled = s.undo.isNotEmpty()) { Text("Undo") }
                OutlinedButton(onClick = { controller.revertAll() }, enabled = s.undo.isNotEmpty()) { Text("Revert all") }
                OutlinedButton(onClick = { showGoto = true }) { Text("Go to") }
                OutlinedButton(onClick = { showFind = true }) { Text("Find") }
                OutlinedButton(onClick = { saveHex.launch("firmware.hex") }) { Text("Save .hex") }
                OutlinedButton(onClick = { saveBin.launch("firmware.bin") }) { Text("Save .bin") }
            }
            Text(
                "${a.doc.definedCount} bytes defined, window 0x%04X-0x%04X. Tap a byte to edit it. ".format(a.doc.base, a.doc.end - 1) +
                    if (s.undo.isNotEmpty()) "${s.undo.size} edit(s) not on the chip." else "",
                style = MaterialTheme.typography.labelSmall,
            )
            HexViewer(s, a, controller, onTap = { editAt = it }, modifier = Modifier.weight(1f).fillMaxWidth())
        } else {
            Text(
                "Load an image into A: the last build, a .hex / .ihx / .bin file, or read it from the chip.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }

    val doc = s.a?.doc
    val target = editAt
    if (doc != null && target != null) {
        EditBytesDialog(
            address = target,
            current = doc.get(target),
            onDismiss = { editAt = null },
            onConfirm = { addr, bytes -> controller.editBytes(addr, bytes); editAt = null },
        )
    }
    if (showGoto) {
        TextEntryDialog(
            title = "Go to address",
            label = "Hex address, e.g. 8000",
            initial = "",
            validate = { HexText.parseAddress(it) != null },
            onDismiss = { showGoto = false },
            onConfirm = { text -> HexText.parseAddress(text)?.let { controller.jumpTo(it) }; showGoto = false },
        )
    }
    if (showFind && doc != null) {
        TextEntryDialog(
            title = "Find bytes",
            label = "Hex bytes (AA BB) or \"text\" in quotes",
            initial = "",
            validate = { parseFindPattern(it) != null },
            onDismiss = { showFind = false },
            onConfirm = { text ->
                val pattern = parseFindPattern(text)
                if (pattern != null) {
                    val hit = HexText.find(doc, pattern, findFrom)
                    if (hit != null) { controller.jumpTo(hit); findFrom = hit + 1 }
                }
                showFind = false
            },
        )
    }
}

private fun parseFindPattern(text: String): ByteArray? {
    val t = text.trim()
    if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) return t.substring(1, t.length - 1).toByteArray(Charsets.ISO_8859_1).takeIf { it.isNotEmpty() }
    return HexText.parseHexBytes(t)
}

@Composable
private fun HexViewer(s: Stm8ToolsState, image: Stm8Image, controller: Stm8ToolsController, onTap: (Int) -> Unit, modifier: Modifier) {
    val doc = image.doc
    BoxWithConstraints(modifier = modifier) {
        val bpr = if (maxWidth >= 640.dp) 16 else 8
        val rows = (doc.size + bpr - 1) / bpr
        val listState = rememberLazyListState()
        val edited: Set<Int> = remember(doc, s.aOriginal) {
            s.aOriginal?.let { HexDiff.differingAddresses(doc, it, erased = null) } ?: emptySet()
        }
        val differs: Set<Int> = remember(doc, s.b) {
            s.b?.let { HexDiff.differingAddresses(doc, it.doc, erased = 0x00) } ?: emptySet()
        }
        LaunchedEffect(s.jumpTo, doc.base) {
            val t = s.jumpTo
            if (t != null && rows > 0) {
                listState.scrollToItem(((t - doc.base) / bpr).coerceIn(0, rows - 1))
                controller.consumeJump()
            }
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag("stm8_hex_view")) {
            items(rows) { r -> HexRowView(doc, doc.base + r * bpr, bpr, edited, differs, onTap) }
        }
    }
}

@Composable
private fun HexRowView(doc: HexDocument, rowAddr: Int, bpr: Int, edited: Set<Int>, differs: Set<Int>, onTap: (Int) -> Unit) {
    val row = remember(doc, rowAddr, bpr) { HexText.row(doc, rowAddr, bpr) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "%04X".format(rowAddr),
            fontFamily = MonoFontFamily, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(44.dp),
        )
        row.bytes.forEachIndexed { i, v ->
            val addr = rowAddr + i
            val bg = when {
                addr in edited -> MaterialTheme.colorScheme.tertiaryContainer
                addr in differs -> MaterialTheme.colorScheme.errorContainer
                else -> Color.Transparent
            }
            Text(
                text = v?.let { "%02X".format(it) } ?: "--",
                fontFamily = MonoFontFamily, fontSize = 12.sp,
                color = if (v == null) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f) else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.background(bg).clickable { onTap(addr) }.padding(horizontal = 3.dp, vertical = 4.dp),
            )
        }
        Text(
            row.ascii,
            fontFamily = MonoFontFamily, fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun EditBytesDialog(address: Int, current: Int?, onDismiss: () -> Unit, onConfirm: (Int, ByteArray) -> Unit) {
    var addrText by remember { mutableStateOf("%04X".format(address)) }
    var bytesText by remember { mutableStateOf(current?.let { "%02X".format(it) } ?: "") }
    val addr = HexText.parseAddress(addrText)
    val bytes = HexText.parseHexBytes(bytesText)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit bytes") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = addrText, onValueChange = { addrText = it }, label = { Text("Address (hex)") }, singleLine = true, isError = addr == null)
                OutlinedTextField(
                    value = bytesText, onValueChange = { bytesText = it }, label = { Text("New bytes (hex), e.g. 82 00 80") },
                    singleLine = true, isError = bytes == null,
                )
                Text("Several bytes are written one after the other starting at the address.", style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = { TextButton(onClick = { if (addr != null && bytes != null) onConfirm(addr, bytes) }, enabled = addr != null && bytes != null) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun TextEntryDialog(
    title: String,
    label: String,
    initial: String,
    validate: (String) -> Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text(label) }, singleLine = true, isError = text.isNotEmpty() && !validate(text)) },
        confirmButton = { TextButton(onClick = { onConfirm(text) }, enabled = validate(text)) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------------------------------------------------------
// Compare tab
// ---------------------------------------------------------------------------------------------------------------

@Composable
private fun CompareTab(s: Stm8ToolsState, controller: Stm8ToolsController, modifier: Modifier) {
    val pickA = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.loadFile(Stm8Slot.A, uri)
    }
    val pickB = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.loadFile(Stm8Slot.B, uri)
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SourceRow(Stm8Slot.A, s.a, s.busy, controller) { pickA.launch(arrayOf("*/*")) }
        SourceRow(Stm8Slot.B, s.b, s.busy, controller) { pickB.launch(arrayOf("*/*")) }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            Button(onClick = { controller.verifyChipAgainstBuild() }, enabled = !s.busy, modifier = Modifier.testTag("stm8_verify_chip")) {
                Text("Verify chip against last build")
            }
            OutlinedButton(onClick = { controller.swapImages() }, enabled = s.a != null || s.b != null) { Text("Swap A and B") }
        }
        val d = s.diff
        when {
            d == null -> Text("Load an image into both A and B to compare them. Bytes missing from a file count as 00, the erased value.", style = MaterialTheme.typography.bodySmall)
            d.identical -> Text("Identical: ${d.comparedBytes} bytes compared.", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            else -> {
                Text(
                    "${d.differingBytes} bytes differ in ${d.ranges.size} place(s). Tap one to see it in the hex view.",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                val a = s.a?.doc
                val b = s.b?.doc
                LazyColumn(modifier = Modifier.fillMaxSize().testTag("stm8_diff_list")) {
                    items(d.ranges) { r ->
                        fun show(doc: HexDocument?): String =
                            (0 until minOf(r.length, 6)).joinToString(" ") { i -> doc?.get(r.start + i)?.let { "%02X".format(it) } ?: "--" } + if (r.length > 6) " ..." else ""
                        Column(modifier = Modifier.fillMaxWidth().clickable { controller.jumpTo(r.start) }.padding(vertical = 4.dp)) {
                            Text("0x%04X  (${r.length} byte${if (r.length == 1) "" else "s"})".format(r.start), fontFamily = MonoFontFamily, fontSize = 13.sp)
                            Text("A: ${show(a)}    B: ${show(b)}", fontFamily = MonoFontFamily, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                        }
                    }
                }
            }
        }
    }
}
