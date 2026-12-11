package com.example.ardroid.uploader

import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.stm8.IntelHexImage
import com.example.ardroid.stm8.StLinkSwim
import com.example.ardroid.stm8.Stm8Device
import com.example.ardroid.usb.UsbSerialManager
import java.io.File

/** Flashes an STM8S through an ST-Link V2 over SWIM (flash sequence follows stm8flash). */
class Stm8SwimUploader(private val usbManager: UsbSerialManager) {

    fun upload(
        board: BoardSpec,
        hexFile: File,
        deviceId: Int,
        emit: (String, Float?) -> Unit,
    ): UploadResult {
        val log = StringBuilder()
        fun say(msg: String, pct: Float? = null) {
            log.appendLine(msg)
            emit(msg, pct)
        }

        val device = Stm8Device.forMcu(board.mcu)
            ?: return UploadResult(false, "Unsupported STM8 part: ${board.mcu}", log.toString())
        val image = try {
            IntelHexImage.parse(hexFile.readText())
        } catch (e: IllegalArgumentException) {
            return UploadResult(false, "Bad HEX file: ${e.message}", log.toString())
        }
        if (image.isEmpty) return UploadResult(false, "The HEX file has no data.", log.toString())
        val outside = image.addresses().firstOrNull { it < device.flashStart || it >= device.flashEnd }
        if (outside != null) {
            return UploadResult(
                false,
                "HEX data at 0x%04X is outside the flash of %s (0x%04X-0x%04X).".format(outside, device.mcu, device.flashStart, device.flashEnd - 1),
                log.toString(),
            )
        }
        val blocks = image.blocks(device.flashStart, device.flashSize, device.blockSize)

        val usb = usbManager.openStLink(deviceId).getOrElse {
            return UploadResult(false, it.message ?: "Cannot open the ST-Link", log.toString())
        }
        val swim = StLinkSwim(usb) { say(it) }
        try {
            say("Connecting to ST-Link...", 0.02f)
            swim.open()

            say("Setting clock to full speed", 0.08f)
            swim.writeByte(Stm8Device.CLK_CKDIVR, 0x00)

            say("Unlocking flash", 0.10f)
            swim.writeByte(Stm8Device.FLASH_PUKR, 0x56)
            swim.writeByte(Stm8Device.FLASH_PUKR, 0xAE)
            var unlocked = false
            for (i in 0 until 5) {
                if ((swim.readByte(Stm8Device.FLASH_IAPSR) and 0x02) != 0) { unlocked = true; break }
                Thread.sleep(10)
            }
            if (!unlocked) return UploadResult(false, "Flash did not unlock. Is the chip read-out protected?", log.toString())

            swim.writeByte(Stm8Device.DM_CSR2, swim.readByte(Stm8Device.DM_CSR2) or 0x08) // stall the CPU

            val current = swim.readRange(device.flashStart, device.flashSize)
            var written = 0
            var skipped = 0
            for ((i, entry) in blocks.entries.withIndex()) {
                val (addr, data) = entry
                val offset = addr - device.flashStart
                if (current.copyOfRange(offset, offset + data.size).contentEquals(data)) {
                    skipped++
                } else {
                    swim.writeByte(Stm8Device.FLASH_CR2, 0x01)
                    swim.writeByte(Stm8Device.FLASH_NCR2, 0xFE)
                    swim.writeBlock(addr, data)
                    Thread.sleep(6)
                    var done = false
                    for (t in 0 until 5) {
                        val st = swim.readByte(Stm8Device.FLASH_IAPSR)
                        if ((st and 0x01) != 0) {
                            return UploadResult(false, "Flash block 0x%04X is write protected (UBC or read-out protection).".format(addr), log.toString())
                        }
                        if ((st and 0x04) != 0) { done = true; break }
                        Thread.sleep(10)
                    }
                    if (!done) return UploadResult(false, "Timed out writing block 0x%04X.".format(addr), log.toString())
                    written++
                }
                emit("Flashing block ${i + 1}/${blocks.size}", 0.15f + 0.65f * (i + 1) / blocks.size)
            }
            say("Wrote $written blocks, $skipped already matched", 0.80f)

            swim.writeByte(Stm8Device.FLASH_IAPSR, swim.readByte(Stm8Device.FLASH_IAPSR) and 0x0A.inv() and 0xFF)

            say("Verifying...", 0.85f)
            val readBack = swim.readRange(device.flashStart, device.flashSize)
            for ((addr, data) in blocks) {
                val offset = addr - device.flashStart
                for (k in data.indices) {
                    if (readBack[offset + k] != data[k]) {
                        return UploadResult(
                            false,
                            "Verify failed at 0x%04X (wrote %02X, read %02X).".format(addr + k, data[k], readBack[offset + k]),
                            log.toString(),
                        )
                    }
                }
            }

            swim.writeByte(Stm8Device.DM_CSR2, swim.readByte(Stm8Device.DM_CSR2) and 0x08.inv() and 0xFF)
            say("Resetting the chip", 0.97f)
            swim.resetTarget()
            say("Done", 1.0f)
            return UploadResult(true, "Flashed ${image.totalBytes} bytes to ${board.name}", log.toString(), image.totalBytes)
        } catch (t: Throwable) {
            say("STM8 upload error: ${t.message}")
            return UploadResult(false, t.message ?: "STM8 upload failed", log.toString())
        } finally {
            swim.close()
            usb.close()
        }
    }
}
