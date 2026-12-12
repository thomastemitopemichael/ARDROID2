package com.example.ardroid.ui

import com.example.ardroid.core.model.UsbDeviceEntry
import com.example.ardroid.core.model.UsbDriverKind
import com.example.ardroid.stm8.StopReason
import com.example.ardroid.stm8.Stm8DebugLink
import com.example.ardroid.stm8.Stm8Registers
import com.example.ardroid.stm8.SymbolTable
import com.example.ardroid.usb.UsbSerialManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class DebugRunState { DISCONNECTED, CONNECTING, HALTED, RUNNING }

data class Stm8DebugState(
    val run: DebugRunState = DebugRunState.DISCONNECTED,
    val busy: Boolean = false,
    val status: String = "Not connected",
    val regs: Stm8Registers? = null,
    val pcLabel: String? = null,
    val stopReason: StopReason? = null,
    val breakpoints: List<Int?> = listOf(null, null),
    val memAddress: Int = 0x0000,
    val mem: ByteArray = ByteArray(0),
    val symbolsNote: String = "",
    val log: String = "",
)

/**
 * Drives [Stm8DebugLink] for the debugger screen. One link stays open between taps; every operation runs on the IO
 * dispatcher under a mutex so USB transfers never interleave.
 */
class Stm8DebugController(
    private val scope: CoroutineScope,
    private val usbManager: UsbSerialManager,
    private val mapPath: () -> String?,
) {
    private val _state = MutableStateFlow(Stm8DebugState())
    val state: StateFlow<Stm8DebugState> = _state.asStateFlow()

    private val lock = Mutex()
    private var link: Stm8DebugLink? = null
    private var symbols = SymbolTable(emptyList())
    private var pollJob: Job? = null

    private fun log(line: String) = _state.update { s ->
        s.copy(log = (s.log + line + "\n").takeLast(6000))
    }

    private fun stLink(): Pair<UsbDeviceEntry?, String?> {
        usbManager.refreshDevices()
        val list = usbManager.devicesFlow.value.filter { it.driverKind == UsbDriverKind.ST_LINK }
        val dev = list.firstOrNull { it.deviceId == usbManager.selectedDeviceIdFlow.value } ?: list.firstOrNull()
            ?: return null to "No ST-Link found. Plug it in with an OTG cable, then try again."
        if (!dev.hasPermission) {
            usbManager.requestPermission(dev.deviceId)
            return null to "Allow USB access for the ST-Link in the Android prompt, then tap again."
        }
        return dev to null
    }

    private fun loadSymbols() {
        val f = mapPath()?.let(::File)?.takeIf { it.exists() }
        symbols = if (f != null) runCatching { SymbolTable.fromMapText(f.readText()) }.getOrDefault(SymbolTable(emptyList())) else SymbolTable(emptyList())
        _state.update { it.copy(symbolsNote = if (symbols.isEmpty) "No .map file: addresses only. Compile the project to get function names." else "Function names from ${f?.name}.") }
    }

    /** "0x8040", "$8040", "8040" (hex digits) or a function name from the map file. */
    fun resolveAddress(text: String): Int? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val explicit = t.startsWith("0x", true) || t.startsWith("$")
        if (!explicit) symbols.addressOf(t)?.let { return it }   // a function called "add" beats the hex number 0xADD
        val digits = t.removePrefix("0x").removePrefix("0X").removePrefix("$")
        if (explicit || digits.matches(Regex("[0-9A-Fa-f]{3,6}"))) digits.toIntOrNull(16)?.let { return it and 0xFFFFFF }
        return null
    }

    // ---- operations ----

    fun connect() {
        if (_state.value.run != DebugRunState.DISCONNECTED || _state.value.busy) return
        val (dev, err) = stLink()
        if (dev == null) { _state.update { it.copy(status = err ?: "No ST-Link.") }; return }
        loadSymbols()
        _state.update { it.copy(run = DebugRunState.CONNECTING, busy = true, status = "Connecting...", log = "") }
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val r = Stm8DebugLink.connect(openUsb = { usbManager.openStLink(dev.deviceId) }, say = { log(it) })
                r.onSuccess {
                    link = it
                    _state.update { s -> s.copy(run = DebugRunState.HALTED, busy = false, status = "Halted") }
                    refreshLocked()
                }.onFailure { e ->
                    _state.update { s -> s.copy(run = DebugRunState.DISCONNECTED, busy = false, status = e.message ?: "Connection failed") }
                }
            }
        }
    }

    fun disconnect() {
        pollJob?.cancel()
        scope.launch(Dispatchers.IO) {
            lock.withLock { link?.disconnect(); link = null }
            _state.update { it.copy(run = DebugRunState.DISCONNECTED, busy = false, status = "Disconnected. The chip is running normally.", regs = null, pcLabel = null, stopReason = null, breakpoints = listOf(null, null)) }
        }
    }

    private fun <T> op(title: String, block: (Stm8DebugLink) -> T, then: (T) -> Unit = {}) {
        val l0 = link ?: return
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                try {
                    val v = block(l0)
                    then(v)
                } catch (t: Throwable) {
                    log("$title failed: ${t.message}")
                    _state.update { it.copy(status = "$title failed: ${t.message}") }
                } finally {
                    _state.update { it.copy(busy = false) }
                }
            }
        }
    }

    /** Reads registers and the memory window; must be called with [lock] held and the core halted. */
    private fun refreshLocked() {
        val l = link ?: return
        val regs = l.debugger.readRegisters()
        val mem = runCatching { l.debugger.readMemory(_state.value.memAddress, 128) }.getOrDefault(ByteArray(0))
        _state.update {
            it.copy(regs = regs, pcLabel = symbols.describe(regs.pc), mem = mem,
                breakpoints = l.debugger.breakpoints())
        }
    }

    fun halt() = op("Halt", { l -> l.debugger.halt() }) {
        pollJob?.cancel()
        _state.update { it.copy(run = DebugRunState.HALTED, status = "Halted") }
        link?.let { refreshLocked() }
    }

    fun step() = op("Step", { l -> l.debugger.step() }) { regs ->
        _state.update { it.copy(regs = regs, pcLabel = symbols.describe(regs.pc), status = "Stepped to 0x%04X".format(regs.pc), stopReason = StopReason.STEP) }
        link?.let { l -> runCatching { _state.update { s -> s.copy(mem = l.debugger.readMemory(s.memAddress, 128)) } } }
    }

    fun resume() = op("Run", { l -> l.debugger.resume() }) {
        _state.update { it.copy(run = DebugRunState.RUNNING, status = "Running", stopReason = null) }
        startPolling()
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(250)
                val stop = lock.withLock { link?.debugger?.let { d -> runCatching { d.pollStop() }.getOrNull() } }
                if (stop != null) {
                    lock.withLock { runCatching { refreshLocked() } }
                    _state.update {
                        it.copy(run = DebugRunState.HALTED, stopReason = stop,
                            status = when (stop) {
                                StopReason.BREAKPOINT_1 -> "Stopped at breakpoint 1"
                                StopReason.BREAKPOINT_2 -> "Stopped at breakpoint 2"
                                else -> "Halted"
                            })
                    }
                    break
                }
            }
        }
    }

    fun setBreakpoint(slot: Int, address: Int) {
        if (_state.value.run == DebugRunState.RUNNING) { _state.update { it.copy(status = "Halt first to change breakpoints.") }; return }
        op("Set breakpoint", { l -> l.debugger.setBreakpoint(slot, address) }) {
            link?.let { l -> _state.update { it.copy(breakpoints = l.debugger.breakpoints()) } }
        }
    }

    fun clearBreakpoint(slot: Int) {
        if (_state.value.run == DebugRunState.RUNNING) { _state.update { it.copy(status = "Halt first to change breakpoints.") }; return }
        op("Clear breakpoint", { l -> l.debugger.clearBreakpoint(slot) }) {
            link?.let { l -> _state.update { it.copy(breakpoints = l.debugger.breakpoints()) } }
        }
    }

    fun setPc(address: Int) = op("Set PC", { l -> l.debugger.setPc(address) }) { link?.let { refreshLocked() } }

    /** Moves the memory window; works while the core runs (SWIM reads are non-intrusive). */
    fun showMemory(address: Int) {
        _state.update { it.copy(memAddress = address and 0xFFFF) }
        op("Read memory", { l -> l.debugger.readMemory(address and 0xFFFF, 128) }) { bytes -> _state.update { it.copy(mem = bytes) } }
    }

    fun writeMemoryByte(address: Int, value: Int) =
        op("Write memory", { l -> l.debugger.writeMemory(address, byteArrayOf(value.toByte())); l.debugger.readMemory(_state.value.memAddress, 128) }) { b ->
            _state.update { it.copy(mem = b, status = "Wrote 0x%02X to 0x%04X".format(value and 0xFF, address)) }
        }

    fun onScreenClosed() { if (_state.value.run != DebugRunState.DISCONNECTED) disconnect() }
}
