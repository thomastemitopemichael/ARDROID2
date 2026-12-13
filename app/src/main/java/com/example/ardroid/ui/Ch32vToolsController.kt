package com.example.ardroid.ui

import android.content.Context
import android.hardware.usb.UsbDeviceConnection
import com.example.ardroid.ch32v.MinichlinkArgs
import com.example.ardroid.ch32v.MinichlinkRunner
import com.example.ardroid.ch32v.SpawnedProcess
import com.example.ardroid.core.model.UsbDeviceEntry
import com.example.ardroid.usb.UsbSerialManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

data class Ch32vToolsState(
    val busy: Boolean = false,
    val status: String = "Plug in a WCH-LinkE with an OTG cable.",
    val linkName: String? = null,
    val log: String = "",
    val terminal: String = "",
    val terminalRunning: Boolean = false,
    val dumpAddress: Long = MinichlinkArgs.FLASH_BASE,
    val dump: ByteArray = ByteArray(0),
)

/** CH32V tools through the bundled minichlink: flash, read, erase, reboot and the printf terminal. */
class Ch32vToolsController(
    context: Context,
    private val scope: CoroutineScope,
    private val usbManager: UsbSerialManager,
    /** The .bin from the last successful build of the open project, or null. */
    private val lastBin: () -> String?,
    private val flashSizeBytes: () -> Int,
) {
    private val runner = MinichlinkRunner(context, usbManager)
    private val cache = File(context.cacheDir, "minichlink").apply { mkdirs() }
    private val _state = MutableStateFlow(Ch32vToolsState())
    val state: StateFlow<Ch32vToolsState> = _state.asStateFlow()
    private val lock = Mutex()
    private var term: Pair<SpawnedProcess, UsbDeviceConnection>? = null
    private var termJob: Job? = null

    private fun logLine(s: String) = _state.update { it.copy(log = (it.log + s + "\n").takeLast(8000)) }

    private fun findLink(): Pair<UsbDeviceEntry?, String?> {
        usbManager.refreshDevices()
        val dev = usbManager.devicesFlow.value.firstOrNull { it.vendorId == 0x1A86 && it.productId in setOf(0x8010, 0x8011, 0x8012) }
            ?: return null to "No WCH-LinkE found. Plug it in with an OTG cable (vendor 1A86, product 8010/8012)."
        if (!dev.hasPermission) {
            usbManager.requestPermission(dev.deviceId)
            return null to "Allow USB access for the WCH-LinkE in the Android prompt, then tap again."
        }
        return dev to null
    }

    private fun job(title: String, args: () -> List<String>, after: (File?) -> Unit = {}, out: File? = null) {
        if (_state.value.busy || _state.value.terminalRunning) return
        val (dev, err) = findLink()
        if (dev == null) { _state.update { it.copy(status = err ?: "No device") }; return }
        _state.update { it.copy(busy = true, status = "$title...", linkName = dev.productName, log = "") }
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val r = runner.run(dev.deviceId, args()) { logLine(it) }
                r.onSuccess { res ->
                    _state.update { it.copy(busy = false, status = if (res.ok) "$title: done" else "$title failed (exit ${res.exitCode})") }
                    if (res.ok) after(out)
                }.onFailure { e -> _state.update { it.copy(busy = false, status = e.message ?: "$title failed") } }
            }
        }
    }

    fun flashLastBuild() {
        val bin = lastBin()?.let(::File)?.takeIf { it.exists() }
        if (bin == null) { _state.update { it.copy(status = "No .bin from a successful build yet. Build the project first.") }; return }
        if (bin.length() > flashSizeBytes()) { _state.update { it.copy(status = "Firmware (${bin.length()} bytes) is bigger than the chip's flash.") }; return }
        job("Flash ${bin.name}", { MinichlinkArgs.flash(bin.absolutePath) })
    }

    /** Reads the flash into a file and shows its first bytes. */
    fun readFlash() {
        val out = File(cache, "flash-dump.bin").apply { delete() }
        val len = flashSizeBytes()
        job("Read flash", { MinichlinkArgs.read(out.absolutePath, len) }, after = { f ->
            val bytes = f?.takeIf { it.exists() }?.readBytes() ?: ByteArray(0)
            _state.update { it.copy(dump = bytes, dumpAddress = MinichlinkArgs.FLASH_BASE, status = "Read ${bytes.size} bytes of flash") }
        }, out = out)
    }

    fun erase() = job("Erase chip", { MinichlinkArgs.erase() })
    fun reboot() = job("Reboot", { MinichlinkArgs.reboot() })
    fun halt() = job("Halt", { MinichlinkArgs.halt() })

    // ---- printf terminal ----

    fun startTerminal() {
        if (_state.value.busy || _state.value.terminalRunning) return
        val (dev, err) = findLink()
        if (dev == null) { _state.update { it.copy(status = err ?: "No device") }; return }
        val started = runner.start(dev.deviceId, MinichlinkArgs.terminal())
        started.onFailure { e -> _state.update { it.copy(status = e.message ?: "Could not start the terminal") }; return }
        val pair = started.getOrThrow()
        term = pair
        _state.update { it.copy(terminalRunning = true, terminal = "", status = "Terminal running (printf from the chip)", linkName = dev.productName) }
        termJob = scope.launch(Dispatchers.IO) {
            val buf = CharArray(512)
            val reader = pair.first.output.bufferedReader()
            while (true) {
                val n = try { reader.read(buf) } catch (e: Exception) { -1 }
                if (n <= 0) break
                val chunk = String(buf, 0, n)
                _state.update { it.copy(terminal = (it.terminal + chunk).takeLast(12000)) }
            }
            val code = pair.first.waitFor()
            pair.first.close(); pair.second.close(); term = null
            _state.update { it.copy(terminalRunning = false, status = "Terminal ended (exit $code)") }
        }
    }

    fun stopTerminal() {
        term?.first?.kill()
        scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(800)
            term?.first?.killHard()
        }
    }

    fun clearTerminal() = _state.update { it.copy(terminal = "") }

    fun onScreenClosed() { if (_state.value.terminalRunning) stopTerminal() }
}
