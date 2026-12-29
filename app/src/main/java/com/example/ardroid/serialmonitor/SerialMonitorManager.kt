package com.example.ardroid.serialmonitor

import com.example.ardroid.core.model.SerialMessage
import com.example.ardroid.usb.UsbSerialConnection
import com.example.ardroid.usb.UsbSerialManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class SerialMonitorManager(
    private val usbManager: UsbSerialManager,
) {
    private var activeConnection: UsbSerialConnection? = null
    private var readerJob: Job? = null

    private val _connected = MutableStateFlow(false)
    val connectedFlow: StateFlow<Boolean> = _connected.asStateFlow()

    private val _paused = MutableStateFlow(false)
    val pausedFlow: StateFlow<Boolean> = _paused.asStateFlow()

    private val _messages = MutableStateFlow<List<SerialMessage>>(emptyList())
    val messagesFlow: StateFlow<List<SerialMessage>> = _messages.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>("Disconnected")
    val statusMessageFlow: StateFlow<String?> = _statusMessage.asStateFlow()

    var logFile: java.io.File?
        get() = SerialLog.file
        set(value) { SerialLog.file = value }
    var lineEnding = "\r\n"
    fun logText(): String = SerialLog.text()

    fun connect(deviceId: Int, baudRate: Int, scope: CoroutineScope) {
        disconnect()
        val res = usbManager.openConnection(deviceId, baudRate)
        val conn = res.getOrElse { err ->
            _statusMessage.value = err.message ?: "Connection failed"
            appendMessage(SerialMessage(System.currentTimeMillis(), "[ERROR] ${err.message}", isSystemNotice = true))
            return
        }
        activeConnection = conn
        _connected.value = true
        // Don't glue the new session onto a half-received line of the last one.
        SerialLog.endLine()
        _statusMessage.value = "Connected @ $baudRate baud (${conn.driverKind.label})"
        appendMessage(SerialMessage(System.currentTimeMillis(), "[CONNECTED] ${conn.device.productName ?: conn.device.deviceName} @ $baudRate baud", isSystemNotice = true))

        readerJob = scope.launch(Dispatchers.IO) {
            val buf = ByteArray(4096)
            val line = java.io.ByteArrayOutputStream()
            var lastRx = 0L
            fun emit() {
                val t = line.toString("UTF-8").trimEnd('\r')
                line.reset()
                if (!_paused.value) appendMessage(SerialMessage(System.currentTimeMillis(), t))
            }
            // Dedicated pump: USB is drained even while the screen is busy drawing.
            val rx = kotlinx.coroutines.channels.Channel<ByteArray>(kotlinx.coroutines.channels.Channel.UNLIMITED)
            val pump = launch(Dispatchers.IO) {
                try {
                    while (isActive && _connected.value) {
                        val n = conn.read(buf, 50)
                        if (n > 0) rx.trySend(buf.copyOf(n))
                        else if (n < 0) {
                            if (!usbManager.isAttached(conn.device.deviceName)) break
                            delay(1)
                        }
                    }
                } finally { rx.close() }
            }
            try {
                while (true) {
                    val got = kotlinx.coroutines.withTimeoutOrNull(200) { rx.receiveCatching() }
                    if (got == null) { if (line.size() > 0) emit(); continue }
                    val chunk = got.getOrNull() ?: break
                    SerialLog.record(chunk)
                    for (b in chunk) {
                        if (b == '\n'.code.toByte()) emit()
                        else { line.write(b.toInt()); if (line.size() >= 512) emit() }
                    }
                }
                pump.join()
            } catch (t: Throwable) {
                appendMessage(SerialMessage(System.currentTimeMillis(), "[USB I/O ERROR] ${t.message}", isSystemNotice = true))
            } finally {
                if (line.size() > 0) emit()
                // An old reader must not close a newer connection.
                if (activeConnection === conn) disconnect()
            }
        }
    }

    fun sendText(text: String, appendNewline: Boolean) {
        val conn = activeConnection ?: return
        val payload = if (appendNewline) text + lineEnding else text
        runCatching {
            conn.write(payload.toByteArray(Charsets.UTF_8))
            appendMessage(SerialMessage(System.currentTimeMillis(), "> $text", isOutgoing = true))
        }.onFailure { err ->
            appendMessage(SerialMessage(System.currentTimeMillis(), "[TX ERROR] ${err.message}", isSystemNotice = true))
            disconnect()
        }
    }

    fun setBaudRate(baudRate: Int) {
        activeConnection?.let { conn ->
            runCatching {
                conn.configurePort(baudRate)
                _statusMessage.value = "Connected @ $baudRate baud (${conn.driverKind.label})"
                appendMessage(SerialMessage(System.currentTimeMillis(), "[BAUD] Switched to $baudRate", isSystemNotice = true))
            }
        }
    }

    fun togglePause() {
        _paused.value = !_paused.value
    }

    fun clearOutput() {
        _messages.value = emptyList()
    }

    fun disconnect() {
        val wasConnected = _connected.value
        _connected.value = false
        readerJob?.cancel()
        readerJob = null
        activeConnection?.close()
        activeConnection = null
        _statusMessage.value = "Disconnected"
        if (wasConnected) {
            appendMessage(SerialMessage(System.currentTimeMillis(), "[DISCONNECTED]", isSystemNotice = true))
        }
    }

    private fun appendMessage(msg: SerialMessage) {
        _messages.update { it.takeLast(1999) + msg }
    }
}

/**
 * The saved serial log. Data is only written between [start] and [stop], and every
 * line gets the date and time in front of it.
 */
object SerialLog {
    var file: java.io.File? = null
    private val _logging = MutableStateFlow(false)
    val logging: StateFlow<Boolean> = _logging.asStateFlow()
    private var atLineStart = true
    private val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS ", java.util.Locale.US)

    /** Begins a new, empty log. */
    @Synchronized
    fun start() {
        file?.let { f ->
            f.delete()
            java.io.File(f.path + ".old").delete()
        }
        atLineStart = true
        _logging.value = true
    }

    @Synchronized
    fun stop() {
        _logging.value = false
    }

    fun text(): String = file?.takeIf { it.isFile }?.readText().orEmpty()

    /** Don't glue a new connection onto a half-received line of the last one. */
    @Synchronized
    fun endLine() {
        if (!atLineStart) record(byteArrayOf('\n'.code.toByte()))
    }

    @Synchronized
    fun record(bytes: ByteArray) {
        if (!_logging.value) return
        runCatching {
            val f = file ?: return
            if (f.length() > 8_000_000) f.renameTo(java.io.File(f.path + ".old"))
            val stamp = time.format(java.util.Date()).toByteArray()
            val out = java.io.ByteArrayOutputStream(bytes.size + stamp.size)
            for (b in bytes) {
                if (atLineStart) out.write(stamp)
                out.write(b.toInt())
                atLineStart = b == '\n'.code.toByte()
            }
            f.appendBytes(out.toByteArray())
        }
    }
}
