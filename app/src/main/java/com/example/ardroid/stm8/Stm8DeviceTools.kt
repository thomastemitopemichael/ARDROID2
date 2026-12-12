package com.example.ardroid.stm8

import com.example.ardroid.usb.UsbSerialManager

/**
 * Stage 2 chip operations over SWIM: read flash / EEPROM / option bytes, write a flash image, write option bytes.
 * Every call opens its own session with automatic reconnects ([Stm8Session]) and always releases the chip.
 */
class Stm8DeviceTools(private val usbManager: UsbSerialManager) {

    private fun <T> session(
        deviceId: Int,
        say: (String) -> Unit,
        work: (StLinkSwim) -> T,
    ): SessionOutcome<T> = Stm8Session.run(openUsb = { usbManager.openStLink(deviceId) }, say = say, work = work)

    /** Reads [length] bytes at [address] (flash, EEPROM or anything else SWIM can see) and lets the chip run again. */
    fun read(deviceId: Int, address: Int, length: Int, say: (String) -> Unit, progress: (Float) -> Unit): SessionOutcome<ByteArray> =
        session(deviceId, say) { swim ->
            val data = Stm8Programmer.readChunked(swim, address, length) { done, total -> progress(done.toFloat() / total) }
            swim.resetTarget()
            data
        }

    fun readOptionBytes(deviceId: Int, say: (String) -> Unit): SessionOutcome<OptionBytes> =
        session(deviceId, say) { swim ->
            val o = OptionBytes.fromBytes(swim.readRange(Stm8OptionBytes.BASE, Stm8OptionBytes.SIZE))
            swim.resetTarget()
            o
        }

    /** Programs the blocks of [doc] that differ from the chip and verifies them. Flash only. */
    fun writeFlash(
        deviceId: Int,
        device: Stm8Device,
        doc: HexDocument,
        say: (String, Float?) -> Unit,
    ): SessionOutcome<Unit> {
        val blocks = doc.blocks(device.flashStart, device.flashSize, device.blockSize)
        if (blocks.isEmpty()) return SessionOutcome(null, "The image has no data inside the flash of ${device.mcu}.")
        return session(deviceId, { say(it, null) }) { swim ->
            Stm8Programmer.flash(swim, blocks, say = say, tick = say)
        }
    }

    fun writeOptionBytes(deviceId: Int, from: OptionBytes, to: OptionBytes, say: (String) -> Unit): SessionOutcome<Unit> =
        session(deviceId, say) { swim -> Stm8Programmer.writeOptionBytes(swim, from, to, say) }
}
