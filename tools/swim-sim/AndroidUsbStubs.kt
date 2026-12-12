package android.hardware.usb
open class UsbDevice
open class UsbInterface
open class UsbEndpoint
open class UsbDeviceConnection {
    open fun bulkTransfer(endpoint: UsbEndpoint, buffer: ByteArray, length: Int, timeout: Int): Int = -1
    open fun releaseInterface(intf: UsbInterface): Boolean = true
    open fun close() {}
}
