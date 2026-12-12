package com.example.ardroid.uploader

import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.stm8.IntelHexImage
import com.example.ardroid.stm8.Stm8Device
import com.example.ardroid.stm8.Stm8Programmer
import com.example.ardroid.stm8.Stm8Session
import com.example.ardroid.usb.UsbSerialManager
import java.io.File

/**
 * Flashes an STM8S through an ST-Link V2 over SWIM (flash sequence follows stm8flash). A failed attempt is retried
 * with a complete reconnect, like pressing Upload again (see [Stm8Session]).
 */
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

        // Progress goes to the dialog as percentages; the retry loop lives in Stm8Session.
        val outcome = Stm8Session.run(
            openUsb = { usbManager.openStLink(deviceId) },
            say = { say(it) },
        ) { swim ->
            Stm8Programmer.flash(swim, blocks, say = { m, p -> say(m, p) }, tick = { m, p -> emit(m, p) })
        }
        if (!outcome.ok) return UploadResult(false, outcome.error ?: "STM8 upload failed", log.toString())
        say("Done", 1.0f)
        return UploadResult(true, "Flashed ${image.totalBytes} bytes to ${board.name}", log.toString(), image.totalBytes)
    }
}
