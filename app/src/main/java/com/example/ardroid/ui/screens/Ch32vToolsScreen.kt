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
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ardroid.ui.Ch32vToolsController
import com.example.ui.theme.MonoFontFamily

@Composable
fun Ch32vToolsScreen(controller: Ch32vToolsController) {
    val s by controller.state.collectAsState()
    DisposableEffect(Unit) { onDispose { controller.onScreenClosed() } }
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily, fontSize = 12.sp)
    val idle = !s.busy && !s.terminalRunning

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp).verticalScroll(rememberScrollState()).testTag("ch32v_tools_screen"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("CH32V tools (WCH-LinkE)", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 8.dp))
        if (s.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Text(s.status, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("ch32v_status"))
        s.linkName?.let { Text("Programmer: $it", style = MaterialTheme.typography.bodySmall) }
        Text("Wire the LinkE's SWIO, GND and power to the chip's SWIO pin (PD1 on CH32V003).", style = MaterialTheme.typography.bodySmall)

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            Button(onClick = controller::flashLastBuild, enabled = idle, modifier = Modifier.testTag("ch32v_flash")) { Text("Flash last build") }
            OutlinedButton(onClick = controller::readFlash, enabled = idle) { Text("Read flash") }
            OutlinedButton(onClick = controller::reboot, enabled = idle) { Text("Reboot") }
            OutlinedButton(onClick = controller::halt, enabled = idle) { Text("Halt") }
            OutlinedButton(onClick = controller::erase, enabled = idle) { Text("Erase chip") }
        }

        Text("printf terminal", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!s.terminalRunning) Button(onClick = controller::startTerminal, enabled = !s.busy, modifier = Modifier.testTag("ch32v_term_start")) { Text("Start") }
            else OutlinedButton(onClick = controller::stopTerminal, modifier = Modifier.testTag("ch32v_term_stop")) { Text("Stop") }
            OutlinedButton(onClick = controller::clearTerminal) { Text("Clear") }
        }
        Text(
            "Your program needs printf support enabled (ch32fun: #define FUNCONF_USE_DEBUGPRINTF 1 in funconfig.h).",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(s.terminal.ifEmpty { "-" }, style = mono, modifier = Modifier.fillMaxWidth().testTag("ch32v_terminal"))

        if (s.dump.isNotEmpty()) {
            Text("Flash contents (first ${minOf(s.dump.size, 256)} of ${s.dump.size} bytes)", style = MaterialTheme.typography.titleMedium)
            val shown = s.dump.take(256)
            shown.chunked(16).forEachIndexed { row, bytes ->
                Text("%08X  ".format(s.dumpAddress + row * 16) + bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }, style = mono)
            }
        }

        Text("Log", style = MaterialTheme.typography.titleMedium)
        Text(s.log.ifBlank { "-" }, style = mono, modifier = Modifier.padding(bottom = 16.dp))
    }
}
