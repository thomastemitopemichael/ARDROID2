package com.example.ardroid.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import java.io.IOException

/** Raw bulk pipe to an ST-Link (not a serial port): 16-byte command packets out, replies and data in. */
class StLinkConnection(
    val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    private val iface: UsbInterface,
    private val inEp: UsbEndpoint,
    private val outEp: UsbEndpoint,
) {
    /** Sends [cmd] zero-padded to 16 bytes. */
    fun sendCommand(cmd: ByteArray, timeoutMs: Int = 2000) {
        val padded = cmd.copyOf(16)
        writeBytes(padded, timeoutMs)
    }

    fun writeBytes(data: ByteArray, timeoutMs: Int = 2000) {
        var off = 0
        while (off < data.size) {
            val chunk = data.copyOfRange(off, data.size)
            val n = connection.bulkTransfer(outEp, chunk, chunk.size, timeoutMs)
            if (n <= 0) throw IOException("ST-Link USB write failed ($n)")
            off += n
        }
    }

    /** Reads exactly [length] bytes or throws. */
    fun readBytes(length: Int, timeoutMs: Int = 2000): ByteArray {
        val out = ByteArray(length)
        var got = 0
        while (got < length) {
            val tmp = ByteArray(length - got)
            val n = connection.bulkTransfer(inEp, tmp, tmp.size, timeoutMs)
            if (n <= 0) throw IOException("ST-Link USB read failed ($n) after $got of $length bytes")
            System.arraycopy(tmp, 0, out, got, n)
            got += n
        }
        return out
    }

    fun drain() {
        val scratch = ByteArray(512)
        while (connection.bulkTransfer(inEp, scratch, scratch.size, 20) > 0) { /* discard */ }
    }

    fun close() {
        runCatching { connection.releaseInterface(iface) }
        runCatching { connection.close() }
    }
}
