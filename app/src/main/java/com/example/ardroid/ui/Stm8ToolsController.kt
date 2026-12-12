package com.example.ardroid.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.ardroid.core.model.UsbDeviceEntry
import com.example.ardroid.core.model.UsbDriverKind
import com.example.ardroid.stm8.DiffResult
import com.example.ardroid.stm8.HexDiff
import com.example.ardroid.stm8.HexDocument
import com.example.ardroid.stm8.IntelHexImage
import com.example.ardroid.stm8.MapParser
import com.example.ardroid.stm8.OptionBytes
import com.example.ardroid.stm8.SizeReport
import com.example.ardroid.stm8.SizeSummary
import com.example.ardroid.stm8.Stm8DeviceTools
import com.example.ardroid.stm8.Stm8Device
import com.example.ardroid.stm8.Stm8OptionBytes
import com.example.ardroid.usb.UsbSerialManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class Stm8Tab(val label: String) { HEX("Hex"), COMPARE("Compare"), CHIP("Chip"), SIZE("Size") }
enum class Stm8Region(val label: String) { FLASH("Flash"), EEPROM("EEPROM") }
enum class Stm8Slot { A, B }

/** An image shown in the viewer: where it came from, which memory it is, and its bytes. */
data class Stm8Image(val label: String, val region: Stm8Region, val doc: HexDocument)

/** What the controller needs to know about the open project (null when no STM8 project / build). */
data class Stm8BuildInfo(val device: Stm8Device?, val projectName: String, val hexPath: String?, val mapPath: String?)

data class Stm8ToolsState(
    val tab: Stm8Tab = Stm8Tab.HEX,
    val device: Stm8Device = Stm8Device.S003F3,
    val region: Stm8Region = Stm8Region.FLASH,
    /** Image A: the one shown in the hex tab, edited, saved and written to the chip. */
    val a: Stm8Image? = null,
    val aOriginal: HexDocument? = null,
    val undo: List<HexDocument> = emptyList(),
    /** Image B: the reference A is compared with. */
    val b: Stm8Image? = null,
    val diff: DiffResult? = null,
    val optionsOnChip: OptionBytes? = null,
    val optionsEdited: OptionBytes? = null,
    val size: SizeSummary? = null,
    val sizeNote: String = "",
    val busy: Boolean = false,
    val progress: Float? = null,
    val status: String = "Pick a source: last build, a file, or read the chip.",
    val log: String = "",
    /** Address the hex view should scroll to once; cleared by [Stm8ToolsController.consumeJump]. */
    val jumpTo: Int? = null,
)

/**
 * State and actions of the STM8 hex / memory tools. Chip operations run on a background thread and go through
 * [Stm8DeviceTools], which reconnects automatically and always releases the chip.
 */
class Stm8ToolsController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val usbManager: UsbSerialManager,
    private val buildInfo: () -> Stm8BuildInfo?,
) {
    private val tools = Stm8DeviceTools(usbManager)
    private val _state = MutableStateFlow(Stm8ToolsState())
    val state: StateFlow<Stm8ToolsState> = _state.asStateFlow()

    private fun update(f: (Stm8ToolsState) -> Stm8ToolsState) = _state.update(f)
    private fun say(msg: String) = update { it.copy(status = msg) }

    private fun log(line: String) = update { s ->
        val joined = if (s.log.isEmpty()) line else s.log + "\n" + line
        s.copy(log = joined.takeLast(8000))
    }

    // ---- navigation / settings ----

    fun setTab(t: Stm8Tab) = update { it.copy(tab = t) }

    fun setRegion(r: Stm8Region) = update { it.copy(region = r) }

    fun setDevice(d: Stm8Device) = update { it.copy(device = d) }

    /** Called when the screen opens: adopt the open project's chip. */
    fun onScreenOpened() {
        buildInfo()?.device?.let { d -> update { if (it.a == null && it.b == null) it.copy(device = d) else it } }
    }

    fun consumeJump() = update { it.copy(jumpTo = null) }

    fun jumpTo(address: Int) = update { it.copy(tab = Stm8Tab.HEX, jumpTo = address) }

    // ---- loading images ----

    private fun window(device: Stm8Device, region: Stm8Region): Pair<Int, Int> = when (region) {
        Stm8Region.FLASH -> device.flashStart to device.flashSize
        Stm8Region.EEPROM -> device.eepromStart to device.eepromSize
    }

    private fun setImage(slot: Stm8Slot, image: Stm8Image) = update { s ->
        val n = if (slot == Stm8Slot.A) {
            s.copy(a = image, aOriginal = image.doc, undo = emptyList(), jumpTo = image.doc.lowestDefined() ?: image.doc.base)
        } else {
            s.copy(b = image)
        }
        n.copy(diff = diffOf(n.a, n.b))
    }

    private fun diffOf(a: Stm8Image?, b: Stm8Image?): DiffResult? =
        if (a != null && b != null) HexDiff.compare(a.doc, b.doc, erased = 0x00) else null

    fun clearSlot(slot: Stm8Slot) = update { s ->
        val n = if (slot == Stm8Slot.A) s.copy(a = null, aOriginal = null, undo = emptyList()) else s.copy(b = null)
        n.copy(diff = diffOf(n.a, n.b))
    }

    fun swapImages() = update { s ->
        val n = s.copy(a = s.b, b = s.a, aOriginal = s.b?.doc, undo = emptyList())
        n.copy(diff = diffOf(n.a, n.b))
    }

    fun loadBuild(slot: Stm8Slot) {
        val info = buildInfo()
        val path = info?.hexPath
        if (info == null || path == null || !File(path).exists()) {
            say("There is no build to load yet. Open an STM8 project and tap Compile first.")
            return
        }
        scope.launch(Dispatchers.IO) {
            val region = Stm8Region.FLASH
            val device = info.device ?: _state.value.device
            runCatching {
                val (start, size) = window(device, region)
                val doc = HexDocument.fromImage(IntelHexImage.parse(File(path).readText()), start, size)
                Stm8Image("Build: ${File(path).name}", region, doc)
            }.onSuccess {
                update { s -> s.copy(device = device) }
                setImage(slot, it)
                say("Loaded ${it.label} into ${slot.name}: ${it.doc.definedCount} bytes.")
            }.onFailure { say("Could not read the build: ${it.message}") }
        }
    }

    fun loadFile(slot: Stm8Slot, uri: Uri) {
        val s0 = _state.value
        scope.launch(Dispatchers.IO) {
            runCatching {
                var name = "file"
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.let { name = it }
                }
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Cannot open the file")
                val (start, size) = window(s0.device, s0.region)
                val ext = name.substringAfterLast('.', "").lowercase()
                val doc = when (ext) {
                    "hex", "ihx" -> HexDocument.fromImage(IntelHexImage.parse(String(bytes, Charsets.US_ASCII)), start, size)
                    "bin" -> HexDocument.fromBin(start, bytes, size)
                    else -> error("Use a .hex, .ihx or .bin file (this is .$ext).")
                }
                Stm8Image("File: $name", s0.region, doc) to ext
            }.onSuccess { (img, ext) ->
                setImage(slot, img)
                say("Loaded ${img.label} into ${slot.name}" + if (ext == "bin") " at 0x%04X (a .bin has no addresses)".format(img.doc.base) else ".")
            }.onFailure { say("Could not open the file: ${it.message}") }
        }
    }

    // ---- editing image A ----

    fun editBytes(address: Int, bytes: ByteArray) {
        val a = _state.value.a ?: return
        try {
            val edited = a.doc.withBytes(address, bytes)
            update { s -> s.copy(a = a.copy(doc = edited), undo = (s.undo + a.doc).takeLast(50)) }
            update { s -> s.copy(diff = diffOf(s.a, s.b)) }
            say("Changed ${bytes.size} byte(s) at 0x%04X.".format(address))
        } catch (e: IllegalArgumentException) {
            say("Cannot edit there: ${e.message}")
        }
    }

    fun undo() = update { s ->
        val prev = s.undo.lastOrNull() ?: return@update s
        val n = s.copy(a = s.a?.copy(doc = prev), undo = s.undo.dropLast(1))
        n.copy(diff = diffOf(n.a, n.b))
    }

    fun revertAll() = update { s ->
        val orig = s.aOriginal ?: return@update s
        val n = s.copy(a = s.a?.copy(doc = orig), undo = emptyList())
        n.copy(diff = diffOf(n.a, n.b))
    }

    // ---- save ----

    fun saveA(uri: Uri, asBin: Boolean) {
        val a = _state.value.a ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val data: ByteArray = if (asBin) a.doc.toBin() else a.doc.toIntelHex().toByteArray(Charsets.US_ASCII)
                if (data.isEmpty()) error("The image has no data.")
                context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(data) } ?: error("Cannot write the file")
                data.size
            }.onSuccess { say("Saved ${if (asBin) ".bin" else ".hex"} ($it bytes)." + if (asBin) " The .bin starts at 0x%04X.".format(a.doc.lowestDefined() ?: a.doc.base) else "") }
                .onFailure { say("Could not save: ${it.message}") }
        }
    }

    // ---- chip access ----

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

    /** Runs [block] with the ST-Link on a background thread; ignores the tap while another chip operation is running. */
    private fun withChip(title: String, block: (deviceId: Int) -> Unit) {
        if (_state.value.busy) return
        val (dev, err) = stLink()
        if (dev == null) { say(err ?: "No ST-Link."); return }
        update { it.copy(busy = true, progress = null, status = "$title...", log = "") }
        scope.launch(Dispatchers.IO) {
            try {
                block(dev.deviceId)
            } catch (t: Throwable) {
                say("$title failed: ${t.message}")
            } finally {
                update { it.copy(busy = false, progress = null) }
            }
        }
    }

    fun readChip(slot: Stm8Slot) {
        val s = _state.value
        val region = s.region
        val (start, size) = window(s.device, region)
        withChip("Reading ${region.label}") { id ->
            val r = tools.read(id, start, size, ::log) { p -> update { it.copy(progress = p) } }
            val data = r.value
            if (data == null) {
                say("Read failed: ${r.error}")
            } else {
                setImage(slot, Stm8Image("Chip: ${s.device.mcu} ${region.label}", region, HexDocument.fromBytes(start, data)))
                val blank = data.all { it.toInt() == 0 }
                say(
                    "Read ${data.size} bytes of ${region.label} into ${slot.name}." +
                        if (blank) " Every byte is 00: the memory is blank, or read-out protection is on (check the option bytes)." else "",
                )
            }
        }
    }

    /** Build -> A, chip flash -> B, then show the comparison: "is what is on the chip what I just built?" */
    fun verifyChipAgainstBuild() {
        if (_state.value.busy) return
        setRegion(Stm8Region.FLASH)
        setTab(Stm8Tab.COMPARE)
        loadBuild(Stm8Slot.A)
        readChip(Stm8Slot.B)
    }

    /** Programs image A into the chip's flash (only blocks that differ are written) and verifies it. */
    fun writeAToChip() {
        val s = _state.value
        val a = s.a ?: return
        if (a.region != Stm8Region.FLASH) { say("Only flash images can be written to the chip."); return }
        withChip("Writing flash") { id ->
            val r = tools.writeFlash(id, s.device, a.doc) { msg, p ->
                log(msg)
                if (p != null) update { it.copy(progress = p, status = msg) }
            }
            if (r.ok) {
                update { it.copy(aOriginal = a.doc, undo = emptyList()) }
                say("Wrote and verified the flash. The chip was reset and is running the new image.")
            } else {
                say("Write failed: ${r.error}")
            }
        }
    }

    // ---- option bytes ----

    fun readOptions() = withChip("Reading option bytes") { id ->
        val r = tools.readOptionBytes(id, ::log)
        val o = r.value
        if (o == null) {
            say("Read failed: ${r.error}")
        } else {
            update { it.copy(optionsOnChip = o, optionsEdited = o) }
            say("Option bytes read." + if (o.isReadProtected) " Read-out protection is ON." else "")
        }
    }

    fun editOption(field: Stm8OptionBytes.Field, value: Int) = update { s ->
        val e = s.optionsEdited ?: return@update s
        s.copy(optionsEdited = e.withField(field, value))
    }

    fun resetOptionEdits() = update { it.copy(optionsEdited = it.optionsOnChip) }

    fun writeOptions() {
        val s = _state.value
        val from = s.optionsOnChip ?: return
        val to = s.optionsEdited ?: return
        if (from.changedAddresses(to).isEmpty()) { say("Nothing to write: the option bytes are unchanged."); return }
        withChip("Writing option bytes") { id ->
            val r = tools.writeOptionBytes(id, from, to, ::log)
            if (r.ok) {
                update { it.copy(optionsOnChip = to) }
                say("Option bytes written." + if (to.isReadProtected) " Read-out protection takes effect after the next reset." else " Read them again to double-check.")
            } else {
                say("Write failed: ${r.error}")
            }
        }
    }

    // ---- size / map report ----

    /** Size report for the last build (hex + map next to it). */
    fun loadSizeFromBuild() {
        val info = buildInfo()
        val hex = info?.hexPath?.takeIf { File(it).exists() }
        if (info == null || hex == null) {
            update { it.copy(size = null, sizeNote = "Compile an STM8 project first to see its size.") }
            return
        }
        val device = info.device ?: _state.value.device
        scope.launch(Dispatchers.IO) {
            runCatching {
                val image = IntelHexImage.parse(File(hex).readText())
                val mapFile = info.mapPath?.let(::File)?.takeIf { it.exists() }
                    ?: File(hex).let { File(it.parentFile, it.nameWithoutExtension + ".map") }.takeIf { it.exists() }
                val map = mapFile?.let { MapParser.parse(it.readText()) }
                SizeReport.build(device, image, map) to (if (map == null) "No .map file next to the build, so RAM and symbols are not shown." else "From ${File(hex).name} and ${mapFile?.name}.")
            }.onSuccess { (sum, note) -> update { it.copy(size = sum, sizeNote = note) } }
                .onFailure { update { s -> s.copy(size = null, sizeNote = "Could not build the report: ${it.message}") } }
        }
    }

    /** Size report from a .map file the user picked (flash use then comes from the map areas). */
    fun loadSizeFromMap(uri: Uri) {
        val device = _state.value.device
        scope.launch(Dispatchers.IO) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)?.use { String(it.readBytes(), Charsets.US_ASCII) } ?: error("Cannot open the file")
                val map = MapParser.parse(text)
                if (map.areas.isEmpty()) error("No memory areas found: is this an SDCC .map file?")
                SizeReport.build(device, null, map)
            }.onSuccess { sum -> update { it.copy(size = sum, sizeNote = "From the picked .map file (flash use is the sum of its code areas).") } }
                .onFailure { update { s -> s.copy(sizeNote = "Could not read the map: ${it.message}") } }
        }
    }
}
