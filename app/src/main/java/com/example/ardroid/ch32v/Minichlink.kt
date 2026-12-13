package com.example.ardroid.ch32v

import android.content.Context
import android.hardware.usb.UsbDevice
import com.example.ardroid.usb.UsbSerialManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** minichlink command lines in one place (flags follow minichlink's own -h text; fix here if the tool changes). */
object MinichlinkArgs {
    const val FLASH_BASE = 0x08000000L
    private fun hex(v: Long) = "0x%08X".format(v)

    fun flash(bin: String) = listOf("-w", bin, hex(FLASH_BASE), "-b")      // write the image, then reboot out of halt
    fun read(outFile: String, length: Int) = listOf("-r", outFile, hex(FLASH_BASE), length.toString())
    fun erase() = listOf("-E")
    fun reboot() = listOf("-b")
    fun halt() = listOf("-B")
    fun terminal() = listOf("-T")                                           // printf over the single wire
}

data class MinichlinkResult(val exitCode: Int, val output: String) { val ok get() = exitCode == 0 }

/** WCH-LinkE / WCH-Link in RISC-V mode (vendor 0x1A86, product 0x8010 / 0x8011 / 0x8012). */
fun isWchLink(d: UsbDevice) = d.vendorId == 0x1A86 && d.productId in setOf(0x8010, 0x8011, 0x8012)

/** Runs the bundled minichlink against the USB device the app has permission for. */
class MinichlinkRunner(private val context: Context, private val usb: UsbSerialManager) {
    val exe: File get() = File(context.applicationInfo.nativeLibraryDir, "libminichlink.so")
    fun isInstalled() = exe.exists()

    /** Starts minichlink; the caller reads `output` and calls waitFor()/kill(). Closing the USB connection is on the caller. */
    fun start(deviceId: Int, args: List<String>): Result<Pair<SpawnedProcess, android.hardware.usb.UsbDeviceConnection>> {
        if (!isInstalled()) return Result.failure(IllegalStateException("This APK has no minichlink. Run the 'Build minichlink (Android ARM64)' workflow, then rebuild the APK."))
        val connResult = usb.openRawConnection(deviceId) { isWchLink(it) }
        val conn = connResult.getOrNull() ?: return Result.failure(connResult.exceptionOrNull() ?: IllegalStateException("USB open failed"))
        val work = File(context.cacheDir, "minichlink").apply { mkdirs() }
        val spawned = FdSpawn.spawn(exe, args, mapOf("TMPDIR" to work.absolutePath, "HOME" to work.absolutePath), conn.fileDescriptor, work)
        val p = spawned.getOrNull() ?: run { conn.close(); return Result.failure(spawned.exceptionOrNull() ?: IllegalStateException("spawn failed")) }
        return Result.success(p to conn)
    }

    /** Runs to completion and returns all output; every line also goes to [onLine]. */
    suspend fun run(deviceId: Int, args: List<String>, onLine: (String) -> Unit = {}): Result<MinichlinkResult> = withContext(Dispatchers.IO) {
        val (proc, conn) = start(deviceId, args).getOrElse { return@withContext Result.failure(it) }
        val sb = StringBuilder()
        try {
            proc.output.bufferedReader().forEachLine { sb.appendLine(it); onLine(it) }
            Result.success(MinichlinkResult(proc.waitFor(), sb.toString()))
        } finally {
            proc.close(); conn.close()
        }
    }
}
