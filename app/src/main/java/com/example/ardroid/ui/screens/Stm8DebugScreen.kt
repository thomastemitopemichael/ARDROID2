package com.example.ardroid.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ardroid.ui.DebugRunState
import com.example.ardroid.ui.Stm8DebugController
import com.example.ardroid.ui.Stm8DebugState
import com.example.ui.theme.MonoFontFamily

private sealed interface DebugDialog {
    data class Breakpoint(val slot: Int) : DebugDialog
    data object Goto : DebugDialog
    data object SetPc : DebugDialog
    data class Poke(val address: Int) : DebugDialog
}

/** First version of the STM8 debugger: halt, run, step, registers, memory and two hardware breakpoints. */
@Composable
fun Stm8DebugScreen(controller: Stm8DebugController) {
    val s by controller.state.collectAsState()
    var dialog by remember { mutableStateOf<DebugDialog?>(null) }
    // Leaving the screen releases the chip so it is never left stalled.
    DisposableEffect(Unit) { onDispose { controller.onScreenClosed() } }

    val connected = s.run == DebugRunState.HALTED || s.run == DebugRunState.RUNNING
    val halted = s.run == DebugRunState.HALTED

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp).verticalScroll(rememberScrollState()).testTag("stm8_debug_screen"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("STM8 debugger", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
        if (s.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(s.status, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("debug_status"))
        if (s.symbolsNote.isNotEmpty()) Text(s.symbolsNote, style = MaterialTheme.typography.bodySmall)

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            if (!connected) {
                Button(onClick = controller::connect, enabled = s.run == DebugRunState.DISCONNECTED && !s.busy,
                    modifier = Modifier.testTag("debug_connect")) { Text("Connect and halt") }
            } else {
                Button(onClick = controller::resume, enabled = halted && !s.busy, modifier = Modifier.testTag("debug_run")) { Text("Run") }
                OutlinedButton(onClick = controller::halt, enabled = !halted && !s.busy, modifier = Modifier.testTag("debug_halt")) { Text("Halt") }
                OutlinedButton(onClick = controller::step, enabled = halted && !s.busy, modifier = Modifier.testTag("debug_step")) { Text("Step") }
                OutlinedButton(onClick = controller::disconnect, modifier = Modifier.testTag("debug_disconnect")) { Text("Disconnect") }
            }
        }

        Text("Registers", style = MaterialTheme.typography.titleMedium)
        val r = s.regs
        if (r == null) {
            Text(if (connected) "Halt the CPU to read registers." else "Connect first.", style = MaterialTheme.typography.bodySmall)
        } else {
            val mono = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily, fontSize = 13.sp)
            Text("PC  %06X${s.pcLabel?.let { "   $it" } ?: ""}".format(r.pc), style = mono, modifier = Modifier.testTag("debug_pc"))
            Text("A   %02X     X %04X   Y %04X".format(r.a, r.x, r.y), style = mono)
            Text("SP  %04X   CC %02X  [%s]".format(r.sp, r.cc, r.flagString()), style = mono)
            TextButton(onClick = { dialog = DebugDialog.SetPc }, enabled = halted && !s.busy) { Text("Set PC...") }
        }

        Text("Breakpoints (2 hardware slots)", style = MaterialTheme.typography.titleMedium)
        s.breakpoints.forEachIndexed { i, addr ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Text(
                    "${i + 1}: " + (addr?.let { "0x%04X".format(it) } ?: "free"),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                    modifier = Modifier.padding(top = 10.dp),
                )
                OutlinedButton(onClick = { dialog = DebugDialog.Breakpoint(i) }, enabled = halted && !s.busy,
                    modifier = Modifier.testTag("debug_bp_set_$i")) { Text("Set") }
                if (addr != null) TextButton(onClick = { controller.clearBreakpoint(i) }, enabled = halted && !s.busy) { Text("Clear") }
            }
        }
        if (connected && !halted) Text("Halt to change breakpoints or registers.", style = MaterialTheme.typography.bodySmall)

        Text("Memory", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            OutlinedButton(onClick = { dialog = DebugDialog.Goto }, enabled = connected && !s.busy) { Text("Go to...") }
            OutlinedButton(onClick = { controller.showMemory(s.memAddress - 128) }, enabled = connected && !s.busy) { Text("Prev") }
            OutlinedButton(onClick = { controller.showMemory(s.memAddress + 128) }, enabled = connected && !s.busy) { Text("Next") }
            OutlinedButton(onClick = { controller.showMemory(s.memAddress) }, enabled = connected && !s.busy) { Text("Refresh") }
        }
        MemoryDump(s, onPoke = { dialog = DebugDialog.Poke(it) })

        Text("Log", style = MaterialTheme.typography.titleMedium)
        Text(s.log.ifBlank { "-" }, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily), modifier = Modifier.padding(bottom = 16.dp))
    }

    when (val d = dialog) {
        is DebugDialog.Breakpoint -> AddressDialog("Breakpoint ${d.slot + 1}", "Address (0x8040) or function name", { dialog = null }) { text ->
            val a = controller.resolveAddress(text)
            if (a != null) { controller.setBreakpoint(d.slot, a); dialog = null; null } else "Not an address or a known function"
        }
        DebugDialog.Goto -> AddressDialog("Go to address", "Address in hex, or function name", { dialog = null }) { text ->
            val a = controller.resolveAddress(text)
            if (a != null) { controller.showMemory(a); dialog = null; null } else "Not an address or a known function"
        }
        DebugDialog.SetPc -> AddressDialog("Set program counter", "Address or function name", { dialog = null }) { text ->
            val a = controller.resolveAddress(text)
            if (a != null) { controller.setPc(a); dialog = null; null } else "Not an address or a known function"
        }
        is DebugDialog.Poke -> AddressDialog("Write byte at 0x%04X".format(d.address), "New value in hex (00-FF)", { dialog = null }) { text ->
            val v = text.trim().removePrefix("0x").toIntOrNull(16)
            if (v != null && v in 0..255) { controller.writeMemoryByte(d.address, v); dialog = null; null } else "Enter two hex digits"
        }
        null -> {}
    }
}

@Composable
private fun MemoryDump(s: Stm8DebugState, onPoke: (Int) -> Unit) {
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily, fontSize = 12.sp)
    if (s.mem.isEmpty()) { Text("-", style = mono); return }
    Column(modifier = Modifier.testTag("debug_memory")) {
        for (row in 0 until (s.mem.size + 7) / 8) {
            val base = s.memAddress + row * 8
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("%04X".format(base), style = mono)
                for (i in 0 until 8) {
                    val idx = row * 8 + i
                    if (idx < s.mem.size) {
                        Text(
                            "%02X".format(s.mem[idx].toInt() and 0xFF), style = mono,
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                }
                TextButton(onClick = { onPoke(base) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp)) { Text("edit", fontSize = 11.sp) }
            }
        }
    }
}

@Composable
private fun AddressDialog(title: String, hint: String, onDismiss: () -> Unit, onOk: (String) -> String?) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it; error = null }, singleLine = true, label = { Text(hint) },
                isError = error != null, supportingText = { error?.let { Text(it) } })
        },
        confirmButton = { TextButton(onClick = { error = onOk(text) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
