package com.example.ardroid.stm8

import java.io.IOException

/**
 * A flashing failure. [retryable] = a fresh connection may fix it (SWIM link trouble, timeouts, read-back mismatch);
 * false = the chip gave a definite answer (write protection) and trying again cannot help.
 */
class FlashException(message: String, val retryable: Boolean) : IOException(message)

/** The flash sequence shared by the uploader and the Stage 2 memory tools (sequence follows stm8flash). */
object Stm8Programmer {

    /** Lets the CPU stall while we program (SWIM debug module), or run again. */
    fun stallCpu(swim: StLinkSwim, on: Boolean) {
        val v = swim.readByte(Stm8Device.DM_CSR2)
        swim.writeByte(Stm8Device.DM_CSR2, if (on) v or 0x08 else v and 0x08.inv() and 0xFF)
    }

    fun unlockFlash(swim: StLinkSwim) {
        swim.writeByte(Stm8Device.FLASH_PUKR, 0x56)
        swim.writeByte(Stm8Device.FLASH_PUKR, 0xAE)
        for (i in 0 until 5) {
            if ((swim.readByte(Stm8Device.FLASH_IAPSR) and 0x02) != 0) return
            Thread.sleep(10)
        }
        throw FlashException("Flash did not unlock. Is the chip read-out protected?", retryable = true)
    }

    /** Unlocks the data EEPROM, which is also required to write the option bytes. */
    fun unlockData(swim: StLinkSwim) {
        swim.writeByte(Stm8Device.FLASH_DUKR, 0xAE)
        swim.writeByte(Stm8Device.FLASH_DUKR, 0x56)
        for (i in 0 until 5) {
            if ((swim.readByte(Stm8Device.FLASH_IAPSR) and 0x08) != 0) return
            Thread.sleep(10)
        }
        throw FlashException("Data EEPROM / option bytes did not unlock.", retryable = true)
    }

    fun lockAll(swim: StLinkSwim) {
        swim.writeByte(Stm8Device.FLASH_IAPSR, swim.readByte(Stm8Device.FLASH_IAPSR) and 0x0A.inv() and 0xFF)
    }

    /**
     * Writes every block that differs from what is on the chip. The flash must be unlocked. Returns
     * (blocksWritten, blocksAlreadyMatching). Only the blocks being written are read, not the whole flash.
     */
    fun programBlocks(
        swim: StLinkSwim,
        blocks: Map<Int, ByteArray>,
        say: (String) -> Unit,
        progress: (done: Int, total: Int) -> Unit,
    ): Pair<Int, Int> {
        var written = 0
        var skipped = 0
        for ((i, entry) in blocks.entries.withIndex()) {
            val (addr, data) = entry
            if (swim.readRange(addr, data.size).contentEquals(data)) {
                skipped++
            } else {
                swim.readByte(Stm8Device.FLASH_IAPSR) // reading clears a stale end-of-programming flag left by earlier work
                swim.writeByte(Stm8Device.FLASH_CR2, 0x01)
                swim.writeByte(Stm8Device.FLASH_NCR2, 0xFE)
                swim.writeBlock(addr, data)
                Thread.sleep(6)
                var done = false
                for (t in 0 until 20) {
                    val st = swim.readByte(Stm8Device.FLASH_IAPSR)
                    if ((st and 0x01) != 0) {
                        throw FlashException("Flash block 0x%04X is write protected (UBC or read-out protection).".format(addr), retryable = false)
                    }
                    if ((st and 0x04) != 0) { done = true; break }
                    Thread.sleep(5)
                }
                if (!done) throw FlashException("Timed out writing block 0x%04X.".format(addr), retryable = true)
                written++
            }
            progress(i + 1, blocks.size)
        }
        say("Wrote $written blocks, $skipped already matched")
        return written to skipped
    }

    /** Reads every block back (a mismatching block is read a second time) and throws with a diagnosis on a mismatch. */
    fun verifyBlocks(swim: StLinkSwim, blocks: Map<Int, ByteArray>, say: (String) -> Unit) {
        for ((addr, data) in blocks) {
            var read = swim.readRange(addr, data.size)
            if (!read.contentEquals(data)) {
                say("Block 0x%04X differs, reading it once more".format(addr))
                read = swim.readRange(addr, data.size)
            }
            if (read.contentEquals(data)) continue
            val bad = data.indices.filter { read[it] != data[it] }
            val first = bad.first()
            fun hex(b: ByteArray) = b.take(16).joinToString(" ") { "%02X".format(it) }
            say("Expected ${hex(data)}")
            say("Read     ${hex(read)}")
            say("${bad.size} of ${data.size} bytes differ. FLASH_IAPSR=%02X".format(runCatching { swim.readByte(Stm8Device.FLASH_IAPSR) }.getOrDefault(-1)))
            val hint = if (read.all { it.toInt() == 0 }) " (the whole block read as 00: SWIM reads may be failing, not the flash)" else ""
            throw FlashException(
                "Verify failed at 0x%04X (wrote %02X, read %02X)%s.".format(addr + first, data[first], read[first], hint),
                retryable = true,
            )
        }
    }

    /**
     * The complete flash sequence used by Upload and by "write image to chip": clock to full speed, unlock, stall the
     * CPU, program the blocks that differ, lock, verify, let the CPU run, reset. [say] logs (and may show progress),
     * [tick] is only for the progress bar.
     */
    fun flash(
        swim: StLinkSwim,
        blocks: Map<Int, ByteArray>,
        say: (String, Float?) -> Unit,
        tick: (String, Float) -> Unit,
    ) {
        say("Setting clock to full speed", 0.08f)
        swim.writeByte(Stm8Device.CLK_CKDIVR, 0x00)

        say("Unlocking flash", 0.10f)
        unlockFlash(swim)
        stallCpu(swim, true)

        programBlocks(swim, blocks, { say(it, null) }) { done, total ->
            tick("Flashing block $done/$total", 0.15f + 0.65f * done / total)
        }
        say("Locking flash", 0.80f)
        lockAll(swim)

        say("Verifying...", 0.85f)
        verifyBlocks(swim, blocks) { say(it, null) }

        stallCpu(swim, false)
        say("Resetting the chip", 0.97f)
        swim.resetTarget()
    }

    /** Reads [length] bytes in chunks so a progress callback can run. */
    fun readChunked(swim: StLinkSwim, address: Int, length: Int, progress: (Int, Int) -> Unit = { _, _ -> }): ByteArray {
        val out = ByteArray(length)
        var done = 0
        while (done < length) {
            val n = minOf(512, length - done)
            System.arraycopy(swim.readRange(address + done, n), 0, out, done, n)
            done += n
            progress(done, length)
        }
        return out
    }

    /**
     * Writes the option bytes that differ between [from] (what is on the chip) and [to], each value followed by its
     * complement, then reads them back. Takes effect after a reset. Setting OPT0 to 0x00 while read-out protection is
     * on makes the chip erase all flash and EEPROM by itself.
     */
    fun writeOptionBytes(swim: StLinkSwim, from: OptionBytes, to: OptionBytes, say: (String) -> Unit) {
        val addresses = from.changedAddresses(to)
        if (addresses.isEmpty()) { say("Option bytes already match"); return }
        swim.writeByte(Stm8Device.CLK_CKDIVR, 0x00)
        unlockData(swim)
        stallCpu(swim, true)
        swim.writeByte(Stm8Device.FLASH_CR2, 0x80)    // OPT: option byte write enable
        swim.writeByte(Stm8Device.FLASH_NCR2, 0x7F)   // NOPT: its complement
        for (a in addresses) {
            val v = to.byteAt(a)
            swim.readByte(Stm8Device.FLASH_IAPSR)     // clears a stale end-of-programming flag
            swim.writeByte(a, v)
            Thread.sleep(6)
            var done = false
            for (i in 0 until 20) {
                val st = swim.readByte(Stm8Device.FLASH_IAPSR)
                if ((st and 0x01) != 0) throw FlashException("Option byte 0x%04X is write protected.".format(a), retryable = false)
                if ((st and 0x04) != 0) { done = true; break }
                Thread.sleep(5)
            }
            if (!done) throw FlashException("Timed out writing option byte 0x%04X.".format(a), retryable = true)
            say("Wrote 0x%04X = %02X".format(a, v))
        }
        swim.writeByte(Stm8Device.FLASH_CR2, 0x00)
        swim.writeByte(Stm8Device.FLASH_NCR2, 0xFF)
        lockAll(swim)
        if (!to.isReadProtected) {                    // with protection on, SWIM reads are blocked after the next reset
            val back = OptionBytes.fromBytes(swim.readRange(Stm8OptionBytes.BASE, Stm8OptionBytes.SIZE))
            for (a in addresses) {
                if (back.byteAt(a) != to.byteAt(a)) {
                    throw FlashException("Option byte 0x%04X reads %02X after writing %02X.".format(a, back.byteAt(a), to.byteAt(a)), retryable = true)
                }
            }
            say("Option bytes verified")
        }
        stallCpu(swim, false)
        swim.resetTarget()
    }
}
