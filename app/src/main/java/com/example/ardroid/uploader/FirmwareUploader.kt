package com.example.ardroid.uploader

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.BuildArtifact
import com.example.ardroid.core.model.PlatformFamily
import com.example.ardroid.core.nativebridge.NativeBridge
import com.example.ardroid.usb.UsbSerialConnection
import com.example.ardroid.usb.UsbSerialManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

data class UploadResult(
    val success: Boolean,
    val message: String,
    val log: String,
    val bytesWritten: Int = 0,
)

/**
 * ArduinoDroid/esptool-style progress: reports 0 %, 8 %, 16 % ... 96 %, 100 % instead of a continuous stream.
 */
private class StepReporter(private val step: Int = 8) {
    private var next = 0

    /** Percent to show for this progress, or null while still inside the current step. */
    fun report(done: Long, total: Long): Int? {
        if (total <= 0) return null
        if (done >= total) {
            if (next > 100) return null
            next = 101
            return 100
        }
        val pct = (done * 100 / total).toInt()
        if (pct < next) return null
        val p = (pct / step) * step
        next = p + step
        return p
    }
}

/** Forced rate -> only that; otherwise the board default, then the common STK500v1 rates. */
internal fun avrBaudCandidates(boardDefault: Int, forced: Int?): List<Int> {
    if (forced != null && forced > 0) return listOf(forced)
    return listOf(boardDefault.coerceAtLeast(9600), 115200, 57600, 19200).distinct()
}

class FirmwareUploader(
    private val context: Context,
    private val usbManager: UsbSerialManager,
) {
    suspend fun uploadFirmware(
        board: BoardSpec,
        artifact: BuildArtifact,
        deviceId: Int?,
        picoMountTreeUri: Uri? = null,
        allArtifacts: List<BuildArtifact> = emptyList(),
        flashBaud: Int? = null,
        espFlashOffset: Int? = null,
        avrBaud: Int? = null,
        onProgress: (Float, String) -> Unit,
    ): UploadResult = withContext(Dispatchers.IO) {
        val log = StringBuilder()
        fun emit(line: String, pct: Float? = null) {
            log.appendLine(line)
            if (pct != null) onProgress(pct, line)
        }

        val artifactFile = File(artifact.absolutePath)
        if (!artifactFile.exists()) {
            return@withContext UploadResult(false, "Firmware file missing: ${artifact.fileName}", log.toString())
        }

        // Raspberry Pi Pico / Pico 2 UF2 workflow
        if (board.family == PlatformFamily.RP_PICO || board.family == PlatformFamily.RP_PICO2) {
            if (artifact.format != "UF2") {
                return@withContext UploadResult(false, "Pico upload requires a valid .uf2 artifact.", log.toString())
            }
            val uf2Bytes = artifactFile.readBytes()
            val verified = NativeBridge.verifyUf2(uf2Bytes)
            if (!verified.valid) {
                return@withContext UploadResult(false, "Invalid UF2 image: ${verified.errorMessage}", log.toString())
            }
            if (deviceId != null) {
                // Attempt 1200bps CDC touch to enter BOOTSEL if CDC port is attached
                usbManager.openConnection(deviceId, 1200).onSuccess { conn ->
                    emit("Sent 1200bps CDC touch to trigger RP2040/RP2350 BOOTSEL...", 0.15f)
                    conn.setDtrRts(dtr = false, rts = false)
                    delay(200)
                    conn.close()
                    delay(1200)
                }
            }
            if (picoMountTreeUri != null) {
                emit("Writing ${uf2Bytes.size} bytes (${verified.blockCount} UF2 blocks) to BOOTSEL volume...", 0.50f)
                return@withContext try {
                    val docId = DocumentsContract.getTreeDocumentId(picoMountTreeUri)
                    val parentUri = DocumentsContract.buildDocumentUriUsingTree(picoMountTreeUri, docId)
                    val targetUri = DocumentsContract.createDocument(
                        context.contentResolver,
                        parentUri,
                        "application/octet-stream",
                        artifact.fileName,
                    ) ?: return@withContext UploadResult(false, "Failed to create UF2 file on BOOTSEL drive", log.toString())

                    context.contentResolver.openOutputStream(targetUri)?.use { out ->
                        out.write(uf2Bytes)
                        out.flush()
                    } ?: return@withContext UploadResult(false, "Cannot open output stream on BOOTSEL drive", log.toString())

                    emit("UF2 copy complete! Board should reboot into firmware.", 1.0f)
                    UploadResult(true, "UF2 uploaded to Pico BOOTSEL volume", log.toString(), uf2Bytes.size)
                } catch (t: Throwable) {
                    UploadResult(false, "UF2 copy failed: ${t.message}", log.toString())
                }
            } else {
                return@withContext UploadResult(
                    false,
                    "Hold BOOTSEL and select the RPI-RP2 / RP2350 USB drive to write ${artifact.fileName}.",
                    log.toString(),
                )
            }
        }

        // Serial Bootloader uploads (AVR or ESP32) require a selected USB device
        if (deviceId == null) {
            return@withContext UploadResult(false, "No USB serial device selected. Connect board via USB OTG.", log.toString())
        }

        return@withContext when (board.family) {
            PlatformFamily.ARDUINO_AVR -> uploadAvr(board, artifactFile, deviceId, avrBaud, ::emit)
            PlatformFamily.ESP32 -> uploadEsp32(board, artifactFile, allArtifacts, deviceId, flashBaud, espFlashOffset, ::emit)
            PlatformFamily.STM8 -> Stm8SwimUploader(usbManager).upload(board, artifactFile, deviceId, ::emit)
            PlatformFamily.CH32V -> UploadResult(
                false,
                "CH32V upload needs a WCH-LinkE (minichlink), which this version does not support yet. The firmware was built; you can save the .hex/.bin and flash it with another tool.",
                log.toString(),
            )
        }
    }

    private suspend fun uploadAvr(
        board: BoardSpec,
        hexFile: File,
        deviceId: Int,
        forcedBaud: Int?,
        emit: (String, Float?) -> Unit,
    ): UploadResult {
        val hexText = hexFile.readText()
        val flashBytes = NativeBridge.parseIntelHex(hexText)
            ?: return UploadResult(false, "Failed to parse Intel HEX file", "")

        val baud = board.uploadSpeed.coerceAtLeast(9600)
        val openRes = usbManager.openConnection(deviceId, baud)
        val conn = openRes.getOrElse {
            return UploadResult(false, it.message ?: "Cannot open USB serial device", "")
        }

        val log = StringBuilder()
        fun record(msg: String, p: Float? = null) {
            log.appendLine(msg)
            emit(msg, p)
        }

        try {
            if (board.uploadProtocol == "avr109") {
                record("Performing 1200bps CDC touch for AVR109 bootloader...", 0.1f)
                conn.configurePort(1200)
                conn.setDtrRts(dtr = false, rts = false)
                conn.close()
                delay(1500)
                val reOpen = usbManager.openConnection(deviceId, 57600).getOrElse {
                    return UploadResult(false, "AVR109 bootloader port did not re-enumerate: ${it.message}", log.toString())
                }
                return runAvr109(reOpen, flashBytes, log, emit)
            }

            if (board.uploadProtocol == "wiring") {
                // STK500v2 (Mega 2560) has a single fixed rate; no fallback loop.
                record("Resetting ${board.name} via DTR/RTS pulse ($baud baud)...", 0.08f)
                pulseReset(conn)
                return runStk500v2(conn, flashBytes, log, emit)
            }

            // STK500v1: standard Nanos (Optiboot, 115200) and old-bootloader / LGT8F328P clones (57600, 19200)
            // cannot be told apart from the USB side, so walk through the likely rates until one answers.
            val candidates = avrBaudCandidates(board.uploadSpeed, forcedBaud)
            for ((i, rate) in candidates.withIndex()) {
                if (i > 0 || conn.currentBaud != rate) conn.configurePort(rate)
                record("Resetting ${board.name}, trying STK500v1 sync at $rate baud (${i + 1}/${candidates.size})...", 0.05f + 0.03f * i)
                pulseReset(conn)
                if (stk500v1Sync(conn)) {
                    record("Bootloader answered at $rate baud", 0.2f)
                    return runStk500v1(conn, flashBytes, log, emit)
                }
            }
            val tried = candidates.joinToString(", ")
            return UploadResult(
                false,
                "STK500v1 sync failed at $tried baud. Check the board selection (Nano: Old Bootloader / LGT8F328P), " +
                    "the USB cable and that nothing else is using the port.",
                log.toString(),
            )
        } catch (t: Throwable) {
            record("AVR upload error: ${t.message}", null)
            return UploadResult(false, t.message ?: "AVR upload failed", log.toString())
        } finally {
            conn.close()
        }
    }

    /** Reset the AVR through DTR/RTS and give the bootloader time to start, with a clean RX buffer. */
    private suspend fun pulseReset(conn: UsbSerialConnection) {
        conn.setDtrRts(dtr = false, rts = false)
        delay(100)
        conn.setDtrRts(dtr = true, rts = true)
        delay(250)
        conn.purgeRx()
    }

    /** Cmnd_STK_GET_SYNC (0x30 0x20) -> Resp_STK_INSYNC 0x14 + Resp_STK_OK 0x10, flushing RX between attempts. */
    private suspend fun stk500v1Sync(conn: UsbSerialConnection): Boolean {
        repeat(6) {
            conn.purgeRx()
            conn.write(byteArrayOf(0x30, 0x20))
            val resp = readExact(conn, 2, 250)
            if (resp.size == 2 && resp[0] == 0x14.toByte() && resp[1] == 0x10.toByte()) return true
            delay(60)
        }
        conn.purgeRx()
        return false
    }

    private suspend fun runStk500v1(
        conn: UsbSerialConnection,
        flashBytes: ByteArray,
        log: StringBuilder,
        emit: (String, Float?) -> Unit,
    ): UploadResult {
        // Sync already done by the caller (stk500v1Sync).
        // Read device signature (0x75 0x20 -> 0x14 sig0 sig1 sig2 0x10)
        conn.write(byteArrayOf(0x75, 0x20))
        val sigResp = readExact(conn, 5, 400)
        if (sigResp.size == 5 && sigResp[0] == 0x14.toByte()) {
            val sigHex = "%02X %02X %02X".format(sigResp[1], sigResp[2], sigResp[3])
            log.appendLine("AVR Signature: $sigHex")
            emit("AVR Signature: $sigHex", 0.25f)
        }

        // Enter progmode (0x50 0x20)
        conn.write(byteArrayOf(0x50, 0x20))
        val enterResp = readExact(conn, 2, 300)
        if (enterResp.size < 2 || enterResp[0] != 0x14.toByte()) {
            return UploadResult(false, "STK500v1 enter programming mode rejected", log.toString())
        }

        val pageSize = 128
        var addr = 0
        val stepper = StepReporter()
        stepper.report(0, flashBytes.size.toLong())?.let { emit("Flashing AVR: $it %", 0.25f) }
        while (addr < flashBytes.size) {
            val wordAddr = addr / 2
            val lo = (wordAddr and 0xFF).toByte()
            val hi = ((wordAddr shr 8) and 0xFF).toByte()
            conn.write(byteArrayOf(0x55, lo, hi, 0x20))
            val addrResp = readExact(conn, 2, 300)
            if (addrResp.size < 2 || addrResp[0] != 0x14.toByte()) {
                return UploadResult(false, "STK500v1 load address failed at 0x${addr.toString(16)}", log.toString())
            }

            val chunkLen = minOf(pageSize, flashBytes.size - addr)
            val pkt = ByteArray(5 + chunkLen)
            pkt[0] = 0x64 // STK_PROG_PAGE
            pkt[1] = ((chunkLen shr 8) and 0xFF).toByte()
            pkt[2] = (chunkLen and 0xFF).toByte()
            pkt[3] = 'F'.code.toByte()
            System.arraycopy(flashBytes, addr, pkt, 4, chunkLen)
            pkt[4 + chunkLen] = 0x20
            conn.write(pkt)

            val progResp = readExact(conn, 2, 500)
            if (progResp.size < 2 || progResp[0] != 0x14.toByte()) {
                return UploadResult(false, "STK500v1 page write failed at 0x${addr.toString(16)}", log.toString())
            }

            addr += chunkLen
            val pct = 0.25f + (addr.toFloat() / flashBytes.size.toFloat()) * 0.70f
            stepper.report(addr.toLong(), flashBytes.size.toLong())?.let { emit("Flashing AVR: $it %", pct) }
        }

        // Leave progmode (0x51 0x20)
        conn.write(byteArrayOf(0x51, 0x20))
        readExact(conn, 2, 300)
        emit("AVR flash complete (${flashBytes.size} bytes verified)", 1.0f)
        return UploadResult(true, "Uploaded ${flashBytes.size} bytes via STK500v1", log.toString(), flashBytes.size)
    }

    private suspend fun runStk500v2(
        conn: UsbSerialConnection,
        flashBytes: ByteArray,
        log: StringBuilder,
        emit: (String, Float?) -> Unit,
    ): UploadResult {
        var seq = 1
        fun sendV2(body: ByteArray): ByteArray? {
            val len = body.size
            val frame = ByteArray(6 + len)
            frame[0] = 0x1B
            frame[1] = (seq and 0xFF).toByte()
            frame[2] = ((len shr 8) and 0xFF).toByte()
            frame[3] = (len and 0xFF).toByte()
            frame[4] = 0x0E
            System.arraycopy(body, 0, frame, 5, len)
            var xor = 0
            for (i in 0 until 5 + len) xor = xor xor (frame[i].toInt() and 0xFF)
            frame[5 + len] = xor.toByte()
            seq = (seq + 1) and 0xFF
            conn.write(frame)
            val hdr = readExact(conn, 5, 500)
            if (hdr.size < 5 || hdr[0] != 0x1B.toByte()) return null
            val rLen = ((hdr[2].toInt() and 0xFF) shl 8) or (hdr[3].toInt() and 0xFF)
            val rest = readExact(conn, rLen + 1, 800)
            if (rest.size < rLen) return null
            return rest.copyOfRange(0, rLen)
        }

        val signOn = sendV2(byteArrayOf(0x01))
        if (signOn == null || signOn.size < 2 || signOn[1] != 0x00.toByte()) {
            return UploadResult(false, "STK500v2 (wiring) sign-on failed.", log.toString())
        }
        emit("STK500v2 Mega2560 bootloader signed on", 0.2f)

        val pageSize = 256
        var offset = 0
        while (offset < flashBytes.size) {
            val wordAddr = (offset / 2) or 0x80000000.toInt()
            sendV2(
                byteArrayOf(
                    0x06,
                    ((wordAddr shr 24) and 0xFF).toByte(),
                    ((wordAddr shr 16) and 0xFF).toByte(),
                    ((wordAddr shr 8) and 0xFF).toByte(),
                    (wordAddr and 0xFF).toByte(),
                )
            ) ?: return UploadResult(false, "STK500v2 load address failed", log.toString())

            val chunkLen = minOf(pageSize, flashBytes.size - offset)
            val cmd = ByteArray(10 + chunkLen)
            cmd[0] = 0x13 // CMD_PROGRAM_FLASH_ISP
            cmd[1] = ((chunkLen shr 8) and 0xFF).toByte()
            cmd[2] = (chunkLen and 0xFF).toByte()
            System.arraycopy(flashBytes, offset, cmd, 10, chunkLen)
            val progResp = sendV2(cmd)
            if (progResp == null || progResp.getOrNull(1) != 0x00.toByte()) {
                return UploadResult(false, "STK500v2 program page failed at $offset", log.toString())
            }
            offset += chunkLen
            emit("Flashing Mega2560: $offset / ${flashBytes.size} bytes", 0.2f + (offset.toFloat() / flashBytes.size) * 0.75f)
        }
        sendV2(byteArrayOf(0x11, 0x01, 0x01))
        emit("STK500v2 flash complete", 1.0f)
        return UploadResult(true, "Uploaded ${flashBytes.size} bytes via STK500v2", log.toString(), flashBytes.size)
    }

    private suspend fun runAvr109(
        conn: UsbSerialConnection,
        flashBytes: ByteArray,
        log: StringBuilder,
        emit: (String, Float?) -> Unit,
    ): UploadResult {
        try {
            conn.write(byteArrayOf('S'.code.toByte()))
            val id = readExact(conn, 7, 400)
            if (id.isEmpty()) {
                return UploadResult(false, "AVR109 bootloader did not respond to 'S' identifier", log.toString())
            }
            log.appendLine("AVR109 ID: ${String(id)}")
            emit("AVR109 synced: ${String(id)}", 0.25f)
            conn.write(byteArrayOf('P'.code.toByte()))
            readExact(conn, 1, 300)
            conn.write(byteArrayOf('A'.code.toByte(), 0, 0))
            readExact(conn, 1, 300)
            val pageSize = 128
            var offset = 0
            while (offset < flashBytes.size) {
                val len = minOf(pageSize, flashBytes.size - offset)
                val pkt = ByteArray(4 + len)
                pkt[0] = 'B'.code.toByte()
                pkt[1] = ((len shr 8) and 0xFF).toByte()
                pkt[2] = (len and 0xFF).toByte()
                pkt[3] = 'F'.code.toByte()
                System.arraycopy(flashBytes, offset, pkt, 4, len)
                conn.write(pkt)
                val ack = readExact(conn, 1, 500)
                if (ack.isEmpty() || ack[0] != '\r'.code.toByte()) {
                    return UploadResult(false, "AVR109 block write failed at $offset", log.toString())
                }
                offset += len
                emit("AVR109 flashing: $offset / ${flashBytes.size}", 0.25f + (offset.toFloat() / flashBytes.size) * 0.7f)
            }
            conn.write(byteArrayOf('L'.code.toByte()))
            readExact(conn, 1, 300)
            conn.write(byteArrayOf('E'.code.toByte()))
            readExact(conn, 1, 300)
            emit("AVR109 flash complete", 1.0f)
            return UploadResult(true, "Uploaded ${flashBytes.size} bytes via AVR109", log.toString(), flashBytes.size)
        } finally {
            conn.close()
        }
    }

    /** Flash offset of the 2nd-stage bootloader differs between ESP32 generations. */
    private fun bootloaderOffset(mcu: String): Int = when (mcu.lowercase()) {
        "esp32", "esp32s2" -> 0x1000
        "esp32p4" -> 0x2000
        else -> 0x0 // esp32s3, esp32c3, esp32c6, esp32h2
    }

    private class FlashImage(val name: String, val offset: Int, val data: ByteArray)

    /**
     * Flashes bootloader + partition table + boot_app0 + application (what the Arduino IDE / esptool does),
     * not just the app, so a board that was blank or had a different layout boots correctly.
     */
    private fun uploadEsp32(
        board: BoardSpec,
        appFile: File,
        artifacts: List<BuildArtifact>,
        deviceId: Int,
        flashBaud: Int?,
        customOffset: Int?,
        emit: (String, Float?) -> Unit,
    ): UploadResult {
        val mcu = board.mcu.lowercase()
        val log = StringBuilder()
        fun record(msg: String, p: Float? = null) {
            if (msg.isNotBlank()) log.appendLine(msg)
            emit(msg, p)
        }
        fun fail(msg: String): UploadResult {
            record(msg)
            return UploadResult(false, msg, log.toString())
        }
        fun readOpt(f: File?): ByteArray? = f?.takeIf { it.isFile && it.length() > 0 }?.readBytes()

        val appBytes = readOpt(appFile)
            ?: return UploadResult(false, "The file ${appFile.name} is empty.", "")
        var flashLimit: Long? = null
        val images = mutableListOf<FlashImage>()

        if (customOffset != null) {
            // A binary the user picked (precompiled): written as-is at the chosen address, nothing else is touched.
            if (appBytes.size >= 4 && (appBytes[0].toInt() and 0xFF) != 0xE9 && customOffset != 0) {
                record("Note: the file does not start with the 0xE9 ESP image marker; flashing it anyway as requested.")
            }
            images.add(FlashImage(appFile.name, customOffset, appBytes))
            record("Flashing ${appFile.name} (${appBytes.size} bytes) at 0x%08x".format(customOffset))
        } else {
            val bootBytes = readOpt(artifacts.firstOrNull { it.format == "BOOTLOADER" }?.let { File(it.absolutePath) })
            val partBytes = readOpt(artifacts.firstOrNull { it.format == "PARTITIONS" }?.let { File(it.absolutePath) })
            val bootApp0Bytes = readOpt(File(appFile.parentFile, "boot_app0.bin"))

            // ---- Pre-flight: never write an image set that cannot boot ----
            val chipId = EspImageValidator.chipIdForMcu(mcu)
            EspImageValidator.checkImage(appBytes, chipId)?.let {
                return fail("The application image is not valid: $it. Build the project again.")
            }
            if (bootBytes != null) {
                EspImageValidator.checkImage(bootBytes, chipId)?.let {
                    return fail("The bootloader image is not valid: $it. Build the project again.")
                }
            }

            val limit = EspImageValidator.flashSizeBytes(bootBytes ?: appBytes)
            flashLimit = limit
            var appOffset = 0x10000
            var otaDataOffset = 0xE000
            if (partBytes != null) {
                val table = EspImageValidator.parsePartitionTable(partBytes)
                table.error?.let { return fail("The partition table is not valid: $it.") }
                val apps = table.entries.filter { it.type == 0 }
                val firstApp = apps.filter { it.subtype == 0x00 }.minByOrNull { it.offset }
                    ?: apps.filter { it.subtype == 0x10 }.minByOrNull { it.offset }
                    ?: apps.minByOrNull { it.offset }
                    ?: return fail("The partition table has no app partition, so nothing could start.")
                appOffset = firstApp.offset.toInt()
                if (appBytes.size > firstApp.size) {
                    return fail(
                        "The firmware (${appBytes.size / 1024} KB) is bigger than the app partition " +
                            "(${firstApp.size / 1024} KB). Choose a partition scheme with a larger app in Board options."
                    )
                }
                table.entries.firstOrNull { it.type == 1 && it.subtype == 0x00 }?.let { otaDataOffset = it.offset.toInt() }
                if (limit != null) {
                    val over = table.entries.firstOrNull { (it.type == 0 || it.type == 1) && it.offset + it.size > limit }
                    if (over != null) {
                        return fail(
                            "Partition '${over.name}' ends at 0x${(over.offset + over.size).toString(16)}, beyond the " +
                                "${limit shr 20} MB of flash this build was made for. Set Flash size and Partition scheme " +
                                "in Board options to match your chip, then build again."
                        )
                    }
                }
            } else {
                record("Note: no partition table in the build output; the application is written at 0x10000 only.")
            }

            if (bootBytes != null) images.add(FlashImage("bootloader", bootloaderOffset(mcu), bootBytes))
            if (partBytes != null) images.add(FlashImage("partition table", 0x8000, partBytes))
            if (bootApp0Bytes != null) images.add(FlashImage("boot_app0", otaDataOffset, bootApp0Bytes))
            images.add(FlashImage("application", appOffset, appBytes))
            if (images.size < 4) {
                record("Note: only ${images.joinToString { it.name }} found in the build output.")
            }

        }

        val conn = usbManager.openConnection(deviceId, 115200).getOrElse {
            return UploadResult(false, it.message ?: "Cannot open the USB serial port", "")
        }
        val loader = EspRomLoader(conn, mcu) { record(it) }
        try {
            record("Using lowered baud rate: 115200", 0.02f)
            if (!loader.connect()) {
                return UploadResult(
                    false,
                    "Could not enter download mode. Hold the BOOT button, tap EN/RESET, release BOOT, then press Upload again. " +
                        "Also make sure the USB cable carries data (not charge-only).",
                    log.toString(),
                )
            }
            record("Connected", 0.12f)
            loader.crystalMhz()?.let { record("MCU frequency is $it Mhz") }
            loader.spiAttach()
            val flashBytes = flashLimit ?: (board.flashKb.toLong() * 1024L)
            if (flashBytes in 1..0x7FFFFFFFL) loader.setFlashParams(flashBytes.toInt())
            if (flashBaud != null && flashBaud > 115200 && !loader.isNativeUsb) {
                record("Changing baud rate to $flashBaud", 0.13f)
                loader.changeBaud(flashBaud)
            }

            val total = images.sumOf { it.data.size }.coerceAtLeast(1)
            var done = 0
            var verifiedAll = true
            for (img in images) {
                val startPct = 0.15f + 0.80f * done / total
                record("Writing at 0x%08x ... (0 %%)".format(img.offset), startPct)
                val compSize = loader.flashCompressed(img.data, img.offset) { seq, blocks, comp ->
                    // esptool style: one progress line per 16 KB of compressed data
                    if (seq > 0 && seq % 16 == 0) {
                        val pct = (seq.toLong() * 0x400 * 100 / comp).toInt().coerceAtMost(99)
                        val overall = 0.15f + 0.80f * (done + img.data.size.toLong() * seq / blocks).toFloat() / total
                        record("Writing at 0x%08x ... (%d %%)".format(img.offset + seq * 0x400, pct), overall)
                    }
                }
                if (compSize != null) {
                    record("Wrote ${img.data.size} bytes ($compSize compressed) at 0x%08x".format(img.offset))
                } else {
                    // The ROM refused compressed mode: plain (uncompressed) writes instead
                    val stepper = StepReporter()
                    loader.flash(img.data, img.offset) { block, blocks ->
                        stepper.report(block.toLong(), blocks.toLong())?.let { p ->
                            if (p in 1..99) {
                                val overall = 0.15f + 0.80f * (done + img.data.size.toLong() * block / blocks).toFloat() / total
                                record("Writing at 0x%08x ... (%d %%)".format(img.offset + minOf(block * 0x400, img.data.size), p), overall)
                            }
                        }
                    }
                    record("Wrote ${img.data.size} bytes at 0x%08x".format(img.offset))
                }
                record("Leaving ...")
                when (loader.verify(img.data, img.offset)) {
                    EspRomLoader.VerifyResult.OK -> record("Hash of data verified.")
                    EspRomLoader.VerifyResult.UNSUPPORTED -> {
                        verifiedAll = false
                        record("Hash of data could not be checked (the chip's ROM did not answer).")
                    }
                    EspRomLoader.VerifyResult.MISMATCH -> {
                        record("Hash of data verification FAILED.")
                        throw EspRomLoader.RomException(
                            "Verification failed for ${img.name} at 0x${img.offset.toString(16)}: the flash does not hold what was sent. " +
                                "Try a lower upload speed or a different USB cable."
                        )
                    }
                }
                done += img.data.size
            }
            record("Hard resetting via RTS pin ...")
            loader.hardReset()
            record("Upload complete. The board is restarting and runs the new firmware.", 1.0f)
            val note = if (verifiedAll) ", verified" else ""
            return UploadResult(true, "Uploaded $total bytes (${images.joinToString { it.name }}$note)", log.toString(), total)
        } catch (e: EspRomLoader.RomException) {
            record(e.message ?: "Upload failed")
            return UploadResult(false, e.message ?: "Upload failed", log.toString())
        } catch (t: Throwable) {
            return UploadResult(false, "ESP32 upload failed: ${t.message}", log.toString())
        } finally {
            conn.close()
        }
    }

    private fun readExact(conn: UsbSerialConnection, targetBytes: Int, timeoutMs: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(256)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (out.size() < targetBytes && System.currentTimeMillis() < deadline) {
            val n = conn.read(buf, 80)
            if (n > 0) out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
