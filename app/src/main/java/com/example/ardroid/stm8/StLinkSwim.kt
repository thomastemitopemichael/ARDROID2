package com.example.ardroid.stm8

import com.example.ardroid.usb.StLinkConnection
import java.io.IOException

/**
 * ST-Link V2 SWIM protocol (command bytes as used by the stm8flash project, GPL-2.0, which this file follows).
 * Every command is a 16-byte zero-padded packet: 0xF4 <sub-command> ...
 *
 * The sequence and packet layouts follow stm8flash's stlinkv2.c command by command (every SWIM command is followed
 * by a status wait; block writes carry their first 8 bytes inside the command packet). If a step fails, the error
 * names the operation and shows the raw status bytes.
 */
class StLinkSwim(private val usb: StLinkConnection, private val log: (String) -> Unit = {}) {

    data class Version(val stlink: Int, val jtag: Int, val swim: Int, val vid: Int, val pid: Int) {
        val label: String get() = "V${stlink}J${jtag}S$swim"
    }

    companion object {
        const val GET_VERSION = 0xF1
        const val DEBUG = 0xF2
        const val DFU = 0xF3
        const val SWIM = 0xF4
        const val GET_CURRENT_MODE = 0xF5
        const val GET_VDD = 0xF7

        const val MODE_DFU = 0x00
        const val MODE_MASS = 0x01
        const val MODE_DEBUG = 0x02
        const val MODE_SWIM = 0x03
        const val MODE_BOOTLOADER = 0x04

        const val DEBUG_EXIT = 0x21
        const val DFU_EXIT = 0x07

        const val SWIM_ENTER = 0x00
        const val SWIM_EXIT = 0x01
        const val SWIM_READ_CAP = 0x02
        const val SWIM_SPEED = 0x03
        const val SWIM_ENTER_SEQ = 0x04
        const val SWIM_GEN_RST = 0x05
        const val SWIM_RESET = 0x06
        const val SWIM_ASSERT_RESET = 0x07
        const val SWIM_DEASSERT_RESET = 0x08
        const val SWIM_READ_STATUS = 0x09
        const val SWIM_WRITEMEM = 0x0A
        const val SWIM_READMEM = 0x0B
        const val SWIM_READBUF = 0x0C
        const val SWIM_READBUFSIZE = 0x0D

        private const val STATUS_OK = 0x00
        private const val STATUS_BUSY = 0x01
        private const val STATUS_NO_RESPONSE = 0x04   // "target did not respond, SWIM not active?" (stm8flash)

        /** Command packet for a SWIM sub-command with extra bytes, before 16-byte padding. */
        fun swimCmd(sub: Int, vararg extra: Int): ByteArray {
            val b = ByteArray(2 + extra.size)
            b[0] = SWIM.toByte()
            b[1] = sub.toByte()
            for (i in extra.indices) b[2 + i] = extra[i].toByte()
            return b
        }

        /** `F4 <sub> sizeHi sizeLo 00 EX HI LO` as used by READMEM and block WRITEMEM. */
        fun memCmd(sub: Int, address: Int, size: Int): ByteArray = swimCmd(
            sub,
            (size shr 8) and 0xFF, size and 0xFF,
            0x00, (address shr 16) and 0xFF, (address shr 8) and 0xFF, address and 0xFF,
        )
    }

    var readBufSize: Int = 64
        private set

    // ---- identification (safe, read-only) ----

    fun getVersion(): Version {
        usb.sendCommand(byteArrayOf(GET_VERSION.toByte()))
        val r = usb.readBytes(6)
        val v = ((r[0].toInt() and 0xFF) shl 8) or (r[1].toInt() and 0xFF)
        return Version(
            stlink = (v shr 12) and 0x3F,
            jtag = (v shr 6) and 0x3F,
            swim = v and 0x3F,
            vid = ((r[3].toInt() and 0xFF) shl 8) or (r[2].toInt() and 0xFF),
            pid = ((r[5].toInt() and 0xFF) shl 8) or (r[4].toInt() and 0xFF),
        )
    }

    fun getMode(): Int {
        usb.sendCommand(byteArrayOf(GET_CURRENT_MODE.toByte()))
        return usb.readBytes(2)[0].toInt() and 0xFF
    }

    /** Target voltage in volts (ST-Link reports a calibration factor and a raw reading). */
    fun getTargetVoltage(): Double {
        usb.sendCommand(byteArrayOf(GET_VDD.toByte()))
        val r = usb.readBytes(8)
        fun le32(o: Int): Long =
            (r[o].toLong() and 0xFF) or ((r[o + 1].toLong() and 0xFF) shl 8) or
                ((r[o + 2].toLong() and 0xFF) shl 16) or ((r[o + 3].toLong() and 0xFF) shl 24)
        val factor = le32(0)
        val reading = le32(4)
        return if (factor == 0L) 0.0 else 2.0 * reading * 1.2 / factor
    }

    // ---- session ----

    /**
     * Brings the ST-Link into SWIM mode and the target into SWIM debug mode.
     * [fast] = switch SWIM to high speed (default). Some ST-Link clones drop the link right after the switch; the
     * uploader then retries with fast = false.
     */
    fun open(fast: Boolean = true) {
        // Bytes left over from an aborted exchange would be read as the reply to our first command.
        usb.drain()
        val ver = getVersion()
        log("ST-Link ${ver.label} (USB %04X:%04X)".format(ver.vid, ver.pid))
        if (ver.swim == 0) throw IOException("This ST-Link firmware has no SWIM support (${ver.label}). Update it or use a V2 with SWIM.")
        var mode = getMode()
        log("Mode before: $mode")
        if (mode == MODE_SWIM) {
            // A previous session (or a failed attempt) left SWIM open and in an unknown state. Leave it cleanly and
            // start from scratch: this is what pressing Upload a second time used to do by accident.
            runCatching { usb.sendCommand(swimCmd(SWIM_EXIT), 500) }
            Thread.sleep(30)
            usb.drain()
            mode = getMode()
            log("Mode after leaving the old SWIM session: $mode")
        }
        if (mode == MODE_DEBUG) {
            usb.sendCommand(byteArrayOf(DEBUG.toByte(), DEBUG_EXIT.toByte()))
        } else if (mode == MODE_DFU || mode == MODE_BOOTLOADER || mode == MODE_MASS) {
            usb.sendCommand(byteArrayOf(DFU.toByte(), DFU_EXIT.toByte()))
        }
        mode = getMode()
        if (mode != MODE_SWIM) {
            usb.sendCommand(swimCmd(SWIM_ENTER))
            Thread.sleep(50)
            mode = getMode()
            log("Mode after SWIM enter: $mode")
        }
        usb.sendCommand(swimCmd(SWIM_READBUFSIZE))
        val bs = usb.readBytes(2)
        val size = (bs[0].toInt() and 0xFF) or ((bs[1].toInt() and 0xFF) shl 8)
        if (size in 16..4096) readBufSize = size
        log("Read buffer: $readBufSize bytes")

        usb.sendCommand(swimCmd(SWIM_READ_CAP, 0x01))
        val cap = usb.readBytes(8)
        log("Capabilities: " + cap.joinToString(" ") { "%02X".format(it) })

        // Reset the MCU into SWIM-listening state. Like stm8flash, wait for the ST-Link to finish every one of these
        // commands (the entry sequence takes time on the wire); sending the next one early made the target stop answering.
        swimCmdWait(SWIM_ASSERT_RESET)
        swimCmdWait(SWIM_ENTER_SEQ)
        writeByte(Stm8Device.SWIM_CSR, 0xA1)
        swimCmdWait(SWIM_DEASSERT_RESET)
        Thread.sleep(2)
        if (fast) {
            highSpeed()
        } else {
            log("SWIM low speed (safe mode)")
        }
        // Diagnostic: SWIM_CSR is the one register that always answers when the link is alive.
        runCatching { readByte(Stm8Device.SWIM_CSR) }
            .onSuccess { log("SWIM_CSR = %02X".format(it)) }
            .onFailure { log("SWIM_CSR read failed: ${it.message}") }
        log("SWIM session ready")
    }

    private fun highSpeed() {
        var csr = 0
        var ready = false
        for (i in 0 until 10) {
            csr = readByte(Stm8Device.SWIM_CSR)
            if ((csr and 0x02) != 0) { ready = true; break }
            Thread.sleep(1)
        }
        swimCmdWait(SWIM_RESET)                       // resync the clocking
        if (ready) {
            writeByte(Stm8Device.SWIM_CSR, csr or 0x10)   // HS bit in SWIM_CSR
            swimCmdWait(SWIM_SPEED, 0x01)                 // then tell the ST-Link to use the high-speed format
            log("SWIM high speed on")
        } else {
            log("Target not ready for high speed, staying on low speed")
        }
    }

    /** Resets the target so it runs the new firmware. */
    fun resetTarget() {
        writeByte(Stm8Device.SWIM_CSR, readByte(Stm8Device.SWIM_CSR) or 0x04)
        swimCmdWait(SWIM_GEN_RST)
        Thread.sleep(2)
    }

    fun close() {
        runCatching { usb.sendCommand(swimCmd(SWIM_EXIT), 500) }
    }

    /**
     * Best-effort cleanup after a failed or finished session: let the CPU run again, release the reset line and leave
     * SWIM. Uses short timeouts and no status polling so a dead link cannot hang the app, and never throws.
     * Without it a failed upload left the chip stalled or held in reset and the ST-Link in SWIM mode.
     */
    fun release() {
        val t = 500
        runCatching { usb.sendCommand(rawWriteCmd(Stm8Device.DM_CSR2, 0x00), t) }     // clear the CPU stall bit
        runCatching { usb.sendCommand(swimCmd(SWIM_GEN_RST), t) }
        runCatching { usb.sendCommand(swimCmd(SWIM_DEASSERT_RESET), t) }
        Thread.sleep(5)
        runCatching { usb.drain() }
        runCatching { usb.sendCommand(swimCmd(SWIM_EXIT), t) }
    }

    private fun rawWriteCmd(address: Int, value: Int): ByteArray = swimCmd(
        SWIM_WRITEMEM, 0x00, 0x01, 0x00,
        (address shr 16) and 0xFF, (address shr 8) and 0xFF, address and 0xFF, value and 0xFF,
    )

    // ---- memory access ----

    /**
     * Waits until the ST-Link reports the last SWIM command as finished (status 0), as stm8flash's swim_cmd() does:
     * any other status means "not done yet" and is polled again; only when the same non-zero status repeats 4 times
     * (or the target stays BUSY for a second) is it an error. [what] names the operation in the error message.
     */
    private fun waitStatus(what: String) {
        var prev: ByteArray? = null
        var stalls = 0
        var code = STATUS_OK
        var raw = ByteArray(4)
        for (attempt in 0 until 100) {
            usb.sendCommand(swimCmd(SWIM_READ_STATUS))
            raw = usb.readBytes(4)
            code = raw[0].toInt() and 0xFF
            if (code == STATUS_OK) return
            if (code != STATUS_BUSY) {
                val p = prev
                stalls = if (p != null && p.contentEquals(raw)) stalls + 1 else 0
                prev = raw
                if (stalls >= 4) break
            }
            Thread.sleep(10)
        }
        val hex = raw.joinToString(" ") { "%02X".format(it) }
        if (code == STATUS_BUSY) throw IOException("SWIM target stayed busy while $what")
        val hint = if (code == STATUS_NO_RESPONSE) ": the chip did not answer (check the RST wire, power and read-out protection)" else ""
        throw IOException("SWIM error 0x%02X (raw %s) while %s%s".format(code, hex, what, hint))
    }

    /** Sends a SWIM sub-command (no memory data) and waits for it to finish. */
    private fun swimCmdWait(sub: Int, vararg extra: Int) {
        usb.sendCommand(swimCmd(sub, *extra))
        waitStatus("running SWIM command 0x%02X".format(sub))
    }

    fun readByte(address: Int): Int = readRange(address, 1)[0].toInt() and 0xFF

    fun writeByte(address: Int, value: Int) {
        writeBlock(address, byteArrayOf(value.toByte()))
    }

    /**
     * Writes [data] to target memory. Packet layout as in stm8flash: the 16-byte command packet holds
     * `F4 0A sizeHi sizeLo 00 EX HI LO` and its LAST 8 bytes already carry the first 8 data bytes; only the rest of the
     * data (if any) follows as a second USB transfer. (Sending 16 command bytes and then all the data shifted every
     * block by 8 bytes and left 8 stray bytes in the pipe.)
     */
    fun writeBlock(address: Int, data: ByteArray) {
        require(data.isNotEmpty() && data.size <= 0xFFFF)
        val head = memCmd(SWIM_WRITEMEM, address, data.size)
        val inPacket = minOf(8, data.size)
        val packet = ByteArray(16)
        System.arraycopy(head, 0, packet, 0, head.size)
        System.arraycopy(data, 0, packet, 8, inPacket)
        retry {
            usb.sendCommand(packet)
            if (data.size > inPacket) usb.writeBytes(data.copyOfRange(inPacket, data.size))
            waitStatus("writing %d byte(s) at 0x%04X".format(data.size, address))
        }
    }

    fun readRange(address: Int, length: Int): ByteArray {
        val out = ByteArray(length)
        var done = 0
        while (done < length) {
            val n = minOf(readBufSize, length - done)
            val chunk = retryValue {
                usb.sendCommand(memCmd(SWIM_READMEM, address + done, n))
                // A failed read used to be ignored and returned zeros; now it is an error.
                waitStatus("reading %d byte(s) at 0x%04X".format(n, address + done))
                usb.sendCommand(swimCmd(SWIM_READBUF))
                usb.readBytes(n)
            }
            System.arraycopy(chunk, 0, out, done, n)
            done += n
        }
        return out
    }

    private fun retry(block: () -> Unit) {
        retryValue { block() }
    }

    private fun <T> retryValue(block: () -> T): T {
        var lastError: IOException? = null
        for (attempt in 0 until 3) {
            try {
                return block()
            } catch (e: IOException) {
                lastError = e
                usb.drain()
                Thread.sleep(50)
            }
        }
        throw lastError ?: IOException("SWIM transfer failed")
    }
}
