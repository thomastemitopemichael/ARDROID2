package com.example.ardroid.uploader

import com.example.ardroid.usb.UsbSerialConnection
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.Deflater

/**
 * Minimal esptool-style client for the ESP32-family ROM serial bootloader (SLIP framed).
 * All calls are blocking; run them off the main thread.
 */
class EspRomLoader(
    private val conn: UsbSerialConnection,
    private val mcu: String,
    private val log: (String) -> Unit,
) {
    class RomException(message: String) : Exception(message)

    private class Response(val value: Int, val data: ByteArray)

    private val rx = ArrayDeque<Byte>()

    /** Native USB (ESP32-S2/S3/C3/C6 "USB Serial/JTAG" or TinyUSB CDC) needs a different reset sequence than UART bridges. */
    val isNativeUsb: Boolean get() = conn.device.vendorId == 0x303A
    private val isUsbJtagSerial: Boolean get() = conn.device.vendorId == 0x303A && conn.device.productId == 0x1001

    // ---------------------------------------------------------------------------------- framing

    private fun slipFrame(op: Int, data: ByteArray, checksum: Int): ByteArray {
        val pkt = ByteArray(8 + data.size)
        pkt[1] = op.toByte()
        pkt[2] = (data.size and 0xFF).toByte()
        pkt[3] = ((data.size shr 8) and 0xFF).toByte()
        putU32(pkt, 4, checksum)
        System.arraycopy(data, 0, pkt, 8, data.size)
        val out = ByteArrayOutputStream(pkt.size + 8)
        out.write(0xC0)
        for (b in pkt) {
            when (b.toInt() and 0xFF) {
                0xC0 -> { out.write(0xDB); out.write(0xDC) }
                0xDB -> { out.write(0xDB); out.write(0xDD) }
                else -> out.write(b.toInt() and 0xFF)
            }
        }
        out.write(0xC0)
        return out.toByteArray()
    }

    private fun putU32(arr: ByteArray, off: Int, v: Int) {
        arr[off] = (v and 0xFF).toByte()
        arr[off + 1] = ((v shr 8) and 0xFF).toByte()
        arr[off + 2] = ((v shr 16) and 0xFF).toByte()
        arr[off + 3] = ((v shr 24) and 0xFF).toByte()
    }

    private fun u32(arr: ByteArray, off: Int): Int =
        (arr[off].toInt() and 0xFF) or ((arr[off + 1].toInt() and 0xFF) shl 8) or
            ((arr[off + 2].toInt() and 0xFF) shl 16) or ((arr[off + 3].toInt() and 0xFF) shl 24)

    /** Next complete SLIP frame (unescaped, without the 0xC0 delimiters), or null on timeout. */
    private fun readFrame(timeoutMs: Int): ByteArray? {
        val deadline = System.currentTimeMillis() + timeoutMs
        val out = ByteArrayOutputStream()
        var inFrame = false
        var escape = false
        val buf = ByteArray(512)
        while (true) {
            while (rx.isNotEmpty()) {
                val b = rx.removeFirst().toInt() and 0xFF
                if (b == 0xC0) {
                    if (inFrame && out.size() > 0) return out.toByteArray()
                    inFrame = true
                    escape = false
                    out.reset()
                } else if (inFrame) {
                    if (escape) {
                        out.write(if (b == 0xDD) 0xDB else if (b == 0xDC) 0xC0 else b)
                        escape = false
                    } else if (b == 0xDB) {
                        escape = true
                    } else {
                        out.write(b)
                    }
                }
            }
            val remaining = (deadline - System.currentTimeMillis()).toInt()
            if (remaining <= 0) return null
            val n = conn.read(buf, minOf(remaining, 100))
            if (n > 0) for (i in 0 until n) rx.addLast(buf[i])
        }
    }

    private fun command(op: Int, data: ByteArray = ByteArray(0), checksum: Int = 0, timeoutMs: Int = 3000): Response? {
        conn.write(slipFrame(op, data, checksum))
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = (deadline - System.currentTimeMillis()).toInt()
            if (remaining <= 0) return null
            val f = readFrame(remaining) ?: return null
            if (f.size < 8 || f[0] != 1.toByte()) continue // not a response
            if ((f[1].toInt() and 0xFF) != op) continue // stale response of an earlier command
            return Response(u32(f, 4), f.copyOfRange(8, f.size))
        }
    }

    /** Status trailer: 2 bytes on ESP32, 4 on later ROMs; first byte != 0 means the command failed. */
    private fun statusError(r: Response): Int? {
        val d = r.data
        val len = if (d.size == 2) 2 else 4
        if (d.size < len) return null
        return if (d[d.size - len] != 0.toByte()) (d[d.size - len + 1].toInt() and 0xFF) else null
    }

    private fun check(op: Int, what: String, data: ByteArray = ByteArray(0), checksum: Int = 0, timeoutMs: Int = 3000): Response {
        val r = command(op, data, checksum, timeoutMs)
            ?: throw RomException("No answer from the board while: $what. Check the cable/connection, then try again.")
        statusError(r)?.let { throw RomException("The board rejected: $what (error 0x%02X).".format(it)) }
        return r
    }

    // ---------------------------------------------------------------------------------- reset / connect

    /** DTR drives IO0 and RTS drives EN on the usual auto-reset circuit (true = pin pulled low). */
    private fun enterDownloadMode() {
        if (isUsbJtagSerial) {
            conn.setDtrRts(dtr = false, rts = false); Thread.sleep(100)
            conn.setDtrRts(dtr = true, rts = false); Thread.sleep(100)
            conn.setDtrRts(dtr = false, rts = true); Thread.sleep(100)
            conn.setDtrRts(dtr = false, rts = false)
        } else {
            conn.setDtrRts(dtr = false, rts = true); Thread.sleep(100) // EN low: reset
            conn.setDtrRts(dtr = true, rts = false); Thread.sleep(50) // IO0 low, EN high: boot ROM loader
            conn.setDtrRts(dtr = false, rts = false) // release IO0
        }
    }

    fun hardReset() {
        conn.setDtrRts(dtr = false, rts = true)
        Thread.sleep(100)
        conn.setDtrRts(dtr = false, rts = false)
    }

    private fun trySync(): Boolean {
        val data = ByteArray(36) { i ->
            when (i) {
                0, 1 -> 0x07
                2 -> 0x12
                3 -> 0x20
                else -> 0x55
            }.toByte()
        }
        conn.purgeRx()
        rx.clear()
        repeat(7) {
            if (command(0x08, data, 0, 100) != null) {
                // The ROM answers a SYNC repeatedly; drop the leftovers so they are not mistaken for later replies.
                Thread.sleep(60)
                conn.purgeRx()
                rx.clear()
                return true
            }
        }
        return false
    }

    /** Puts the chip into download mode (auto-reset, then waiting for a manual BOOT+EN) and syncs. */
    fun connect(totalTimeoutMs: Int = 20_000): Boolean {
        val deadline = System.currentTimeMillis() + totalTimeoutMs
        var attempt = 0
        log("Connecting ...")
        while (System.currentTimeMillis() < deadline) {
            attempt++
            when {
                attempt <= 4 -> {
                    log("Hard resetting via RTS pin ...")
                    enterDownloadMode()
                }
                attempt == 5 -> log("Auto-reset did not work. Hold the BOOT button now, tap EN/RESET, keep holding BOOT for 2 s...")
            }
            if (trySync()) {
                log("Reset done")
                return true
            }
        }
        return false
    }

    // ---------------------------------------------------------------------------------- commands

    /** Optional: switch the serial link to a faster speed (ROM supports it on UART bridges). */
    fun changeBaud(newBaud: Int) {
        val data = ByteArray(8)
        putU32(data, 0, newBaud)
        check(0x0F, "changing the baud rate", data)
        conn.configurePort(newBaud)
        Thread.sleep(60)
        conn.purgeRx()
        rx.clear()
    }

    fun spiAttach() {
        command(0x0D, ByteArray(8), 0, 1000) // ROM defaults; not fatal if it is not answered
    }

    /** Reads a 32-bit register through the ROM loader, or null if it does not answer. */
    fun readReg(address: Int): Int? {
        val d = ByteArray(4)
        putU32(d, 0, address)
        return command(0x0A, d, 0, 1000)?.value
    }

    /** Crystal frequency in MHz (ESP32 only, measured from the UART divider); null if unknown. */
    fun crystalMhz(): Int? {
        if (!mcu.equals("esp32", ignoreCase = true)) return null
        val v = readReg(0x3FF40014) ?: return null
        val div = v and 0xFFFFF
        if (div == 0) return null
        val est = 115200.0 * div / 1_000_000.0
        return if (est > 33) 40 else 26
    }

    /**
     * Writes [data] as zlib-compressed blocks, like esptool does (much faster than plain writes).
     * Returns the compressed size, or null if the ROM refuses compressed mode (then use [flash]).
     * [onBlock] gets (blockIndexAboutToBeSent, blocksTotal, compressedSize).
     */
    fun flashCompressed(data: ByteArray, offset: Int, onBlock: (Int, Int, Int) -> Unit): Int? {
        val blockSize = 0x400
        val padded = if (data.size % 4 == 0) data else data.copyOf(data.size + (4 - data.size % 4)).also {
            for (i in data.size until it.size) it[i] = 0xFF.toByte()
        }
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        val comp: ByteArray
        try {
            deflater.setInput(padded)
            deflater.finish()
            val out = ByteArrayOutputStream(padded.size / 2 + 64)
            val buf = ByteArray(8192)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                out.write(buf, 0, n)
            }
            comp = out.toByteArray()
        } finally {
            deflater.end()
        }
        val blocks = (comp.size + blockSize - 1) / blockSize
        val eraseBlocks = (padded.size + blockSize - 1) / blockSize
        val base = ByteArray(16)
        putU32(base, 0, eraseBlocks * blockSize)
        putU32(base, 4, blocks)
        putU32(base, 8, blockSize)
        putU32(base, 12, offset)
        val beginTimeout = maxOf(3000L, 30_000L * padded.size / 1_000_000L).toInt()
        val forms = if (mcu.equals("esp32", ignoreCase = true)) listOf(base) else listOf(base + ByteArray(4), base)
        var begun = false
        for (form in forms) {
            val r = command(0x10, form, 0, beginTimeout) ?: continue
            if (statusError(r) == null) { begun = true; break }
        }
        if (!begun) return null

        for (seq in 0 until blocks) {
            onBlock(seq, blocks, comp.size)
            val start = seq * blockSize
            val len = minOf(blockSize, comp.size - start)
            val payload = ByteArray(16 + len)
            putU32(payload, 0, len)
            putU32(payload, 4, seq)
            var checksum = 0xEF
            for (i in 0 until len) {
                val b = comp[start + i]
                payload[16 + i] = b
                checksum = checksum xor (b.toInt() and 0xFF)
            }
            val timeout = if (seq == blocks - 1) maxOf(3000L, 40_000L * padded.size / 1_000_000L).toInt() else 3000
            val r = command(0x11, payload, checksum, timeout)
            if (r == null || statusError(r) != null) {
                throw RomException(
                    "Writing compressed block ${seq + 1}/$blocks at 0x${offset.toString(16)} failed. " +
                        "Try a lower upload speed or a different USB cable."
                )
            }
        }
        return comp.size
    }

    /** Tells the ROM how big the flash chip is (esptool does this before writing). Not fatal if unanswered. */
    fun setFlashParams(totalSizeBytes: Int) {
        val d = ByteArray(24)
        putU32(d, 0, 0)                // flash id
        putU32(d, 4, totalSizeBytes)   // total size
        putU32(d, 8, 0x10000)          // block size
        putU32(d, 12, 0x1000)          // sector size
        putU32(d, 16, 0x100)           // page size
        putU32(d, 20, 0xFFFF)          // status mask
        command(0x0B, d, 0, 1000)
    }

    enum class VerifyResult { OK, MISMATCH, UNSUPPORTED }

    /** Asks the ROM for the MD5 of the flash range that was just written and compares it with [data]. */
    fun verify(data: ByteArray, offset: Int): VerifyResult {
        val padded = if (data.size % 4 == 0) data else data.copyOf(data.size + (4 - data.size % 4)).also {
            for (i in data.size until it.size) it[i] = 0xFF.toByte()
        }
        val local = MessageDigest.getInstance("MD5").digest(padded).joinToString("") { "%02x".format(it) }
        val req = ByteArray(16)
        putU32(req, 0, offset)
        putU32(req, 4, padded.size)
        val timeout = maxOf(5000L, 20_000L * padded.size / 1_000_000L).toInt()
        val r = command(0x13, req, 0, timeout) ?: return VerifyResult.UNSUPPORTED
        val d = r.data
        var remote: String? = null
        for (trailer in intArrayOf(4, 2)) {
            if (d.size - trailer == 32) { remote = String(d, 0, 32, Charsets.US_ASCII).lowercase(); break }
            if (d.size - trailer == 16) { remote = d.copyOf(16).joinToString("") { "%02x".format(it) }; break }
        }
        if (remote == null) return VerifyResult.UNSUPPORTED
        return if (remote == local) VerifyResult.OK else VerifyResult.MISMATCH
    }

    private fun flashBegin(size: Int, offset: Int, blockSize: Int) {
        val blocks = (size + blockSize - 1) / blockSize
        val base = ByteArray(16)
        putU32(base, 0, size)
        putU32(base, 4, blocks)
        putU32(base, 8, blockSize)
        putU32(base, 12, offset)
        val timeout = maxOf(3000L, 30_000L * size / 1_000_000L).toInt()
        // Newer chips' ROMs take an extra "encrypted" word; ESP32 does not. Try the likely form first, then the other.
        val forms = if (mcu.equals("esp32", ignoreCase = true)) listOf(base) else listOf(base + ByteArray(4), base)
        var lastError = "no answer"
        for (form in forms) {
            val r = command(0x02, form, 0, timeout)
            if (r == null) {
                lastError = "no answer"
                continue
            }
            val err = statusError(r)
            if (err == null) return
            lastError = "error 0x%02X".format(err)
        }
        throw RomException("The board refused to start flashing at 0x${offset.toString(16)} ($lastError).")
    }

    /** Writes [data] at [offset]; [onBlock] gets (blocksDone, blocksTotal). */
    fun flash(data: ByteArray, offset: Int, onBlock: (Int, Int) -> Unit) {
        val blockSize = 0x400
        val padded = if (data.size % 4 == 0) data else data.copyOf(data.size + (4 - data.size % 4)).also {
            for (i in data.size until it.size) it[i] = 0xFF.toByte()
        }
        flashBegin(padded.size, offset, blockSize)
        val blocks = (padded.size + blockSize - 1) / blockSize
        for (seq in 0 until blocks) {
            val start = seq * blockSize
            val payload = ByteArray(16 + blockSize)
            putU32(payload, 0, blockSize)
            putU32(payload, 4, seq)
            var checksum = 0xEF
            for (i in 0 until blockSize) {
                val b = if (start + i < padded.size) padded[start + i] else 0xFF.toByte()
                payload[16 + i] = b
                checksum = checksum xor (b.toInt() and 0xFF)
            }
            var attempt = 0
            while (true) {
                attempt++
                val r = command(0x03, payload, checksum, 3000)
                if (r != null && statusError(r) == null) break
                if (attempt >= 3) {
                    throw RomException("Writing block ${seq + 1}/$blocks at 0x${offset.toString(16)} failed. " +
                        "Try a lower upload speed or a different USB cable.")
                }
            }
            onBlock(seq + 1, blocks)
        }
    }

    /** Leave the loader running (no reboot here; [hardReset] does the actual restart like esptool). */
    fun flashEnd() {
        val d = ByteArray(4)
        putU32(d, 0, 1)
        command(0x04, d, 0, 1000)
    }
}
