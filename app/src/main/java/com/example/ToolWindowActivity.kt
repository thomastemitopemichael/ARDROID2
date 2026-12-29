package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.example.ui.theme.ArdroidTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.activity.enableEdgeToEdge
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import com.example.ardroid.ui.CutoutFrame
import com.example.ardroid.ui.StripAction
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.example.ardroid.ui.ArdroidViewModel
import com.example.ardroid.ui.screens.Ch32vToolsScreen
import com.example.ardroid.ui.screens.MarkdownPreview
import com.example.ardroid.ui.screens.SerialMonitorScreen
import com.example.ardroid.ui.screens.Stm8ToolsScreen

/** One ViewModel for every window, so they share the USB connection and last build. */
object SharedStore : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

fun ComponentActivity.sharedViewModel(): ArdroidViewModel = ViewModelProvider(
    SharedStore, ViewModelProvider.AndroidViewModelFactory.getInstance(application),
)[ArdroidViewModel::class.java]

fun openToolWindow(context: Context, tool: String) {
    context.startActivity(
        Intent(context, ToolWindowActivity::class.java)
            .setData(Uri.parse("ardroid://tool/$tool"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT),
    )
}

/** A Markdown file (README) in its own window. Each file gets its own window. */
fun openMarkdownWindow(context: Context, projectRoot: String, relativePath: String) {
    val uri = Uri.Builder().scheme("ardroid").authority("tool").appendPath("md")
        .appendQueryParameter("root", projectRoot)
        .appendQueryParameter("path", relativePath)
        .build()
    context.startActivity(
        Intent(context, ToolWindowActivity::class.java)
            .setData(uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT),
    )
}

class ToolWindowActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            // Draw beside the camera hole too, instead of leaving a black margin there.
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val vm = sharedViewModel()
        val tool = intent.data?.lastPathSegment
        val mdRoot = intent.data?.getQueryParameter("root").orEmpty()
        val mdPath = intent.data?.getQueryParameter("path").orEmpty()
        title = when (tool) {
            "md" -> mdPath.substringAfterLast('/')
            "serial" -> "Serial Monitor"
            "stm8" -> "ST-Link tools"
            else -> "CH32V tools"
        }
        setContent {
            val settings by vm.settings.collectAsState()
            val base = LocalDensity.current
            val zoomed = Density(base.density * settings.uiScalePercent / 100f, base.fontScale)
            CompositionLocalProvider(LocalDensity provides zoomed) { ArdroidTheme(darkTheme = settings.darkTheme) {
                val connected by vm.serialConnected.collectAsState()
                val paused by vm.serialPaused.collectAsState()
                // Shown beside the camera hole on phones that have one at the side in landscape.
                val actions = buildList {
                    add(StripAction(Icons.Default.Close, "Close window") { finishAndRemoveTask() })
                    if (tool == "serial") {
                        add(StripAction(if (connected) Icons.Default.LinkOff else Icons.Default.Link, if (connected) "Disconnect" else "Connect", connected) {
                            if (connected) vm.disconnectSerial() else vm.connectSerial(settings.serialBaudRate)
                        })
                        add(StripAction(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, if (paused) "Resume" else "Pause", paused) {
                            vm.serialMonitor.togglePause()
                        })
                        add(StripAction(Icons.Default.Delete, "Clear output") { vm.serialMonitor.clearOutput() })
                    }
                }
                CutoutFrame(actions) { used ->
                    val safe = if (used != null) WindowInsets.safeDrawing.exclude(used) else WindowInsets.safeDrawing
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.windowInsetsPadding(safe)) {
                            when (tool) {
                                "md" -> MarkdownWindow(java.io.File(mdRoot), mdPath, settings.darkTheme)
                                "serial" -> SerialWindow(vm)
                                "stm8" -> Stm8ToolsScreen(controller = vm.stm8Tools)
                                else -> Ch32vToolsScreen(controller = vm.ch32vTools)
                            }
                        }
                    }
                }
            } }
        }
    }
}

/** The Serial Monitor in its own window. Same connection and log as the Serial tab. */
@androidx.compose.runtime.Composable
private fun SerialWindow(vm: ArdroidViewModel) {
    val usbDevices by vm.usbDevices.collectAsState()
    val selectedDeviceId by vm.selectedUsbDeviceId.collectAsState()
    val isConnected by vm.serialConnected.collectAsState()
    val isPaused by vm.serialPaused.collectAsState()
    val status by vm.serialStatus.collectAsState()
    val messages by vm.serialMessages.collectAsState()
    val settings by vm.settings.collectAsState()
    val project by vm.activeProject.collectAsState()
    SerialMonitorScreen(
        usbDevices = usbDevices,
        selectedDeviceId = selectedDeviceId,
        isConnected = isConnected,
        isPaused = isPaused,
        statusMessage = status,
        messages = messages,
        settings = settings,
        onRefreshDevices = vm::refreshUsbDevices,
        onSelectDevice = vm::selectUsbDevice,
        onRequestPermission = vm::requestUsbPermission,
        onConnect = vm::connectSerial,
        onDisconnect = vm::disconnectSerial,
        onTogglePause = vm.serialMonitor::togglePause,
        onClear = vm.serialMonitor::clearOutput,
        onSendText = vm::sendSerialText,
        logText = vm.serialMonitor::logText,
        onEnding = { vm.serialMonitor.lineEnding = it },
        onSetBaudRate = { baud ->
            vm.viewModelScope.launch { vm.settingsRepo.setSerialBaudRate(baud) }
            vm.serialMonitor.setBaudRate(baud)
        },
        onToggleTimestamps = { v -> vm.viewModelScope.launch { vm.settingsRepo.setSerialShowTimestamps(v) } },
        onToggleAutoScroll = { v -> vm.viewModelScope.launch { vm.settingsRepo.setSerialAutoScroll(v) } },
        onToggleNewline = { v -> vm.viewModelScope.launch { vm.settingsRepo.setSerialSendNewline(v) } },
        projectName = project?.name,
    )
}

@androidx.compose.runtime.Composable
private fun MarkdownWindow(root: java.io.File, startPath: String, dark: Boolean) {
    // Links to other Markdown files are followed inside this window.
    var path by rememberSaveable { mutableStateOf(startPath) }
    // Read again each time the window gets focus, to pick up edits made in the main window.
    val focused = LocalWindowInfo.current.isWindowFocused
    val text by produceState("", path, focused) {
        value = withContext(Dispatchers.IO) {
            runCatching { java.io.File(root, path).readText() }.getOrDefault("This file is no longer available.")
        }
    }
    MarkdownPreview(
        markdown = text,
        projectRoot = root,
        relativePath = path,
        dark = dark,
        onOpenFile = { linked -> if (linked.substringAfterLast('.').lowercase() in setOf("md", "markdown")) path = linked },
        modifier = Modifier.fillMaxSize(),
    )
}
