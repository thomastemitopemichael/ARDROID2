package com.example.ardroid.extensions

import android.content.Context
import com.example.ardroid.compiler.Stm8SdccBuilder
import com.example.ardroid.core.model.UsbDriverKind
import com.example.ardroid.core.nativebridge.NativeBridge
import com.example.ardroid.stm8.StLinkSwim
import com.example.ardroid.toolchain.ToolchainManager
import com.example.ardroid.usb.UsbSerialManager
import java.io.File

enum class ExtensionTestKind { ST_LINK, SDCC, BUNDLED_TOOL }

/** The three Stage 0 risk tests. Each returns a plain-text report; none changes anything on the target chip. */
class ExtensionTests(
    private val context: Context,
    private val toolchains: ToolchainManager,
    private val usb: UsbSerialManager,
) {
    fun run(kind: ExtensionTestKind): String = try {
        when (kind) {
            ExtensionTestKind.ST_LINK -> stLink()
            ExtensionTestKind.SDCC -> sdcc()
            ExtensionTestKind.BUNDLED_TOOL -> bundledTool()
        }
    } catch (t: Throwable) {
        "FAILED: ${t.javaClass.simpleName}: ${t.message}"
    }

    /** (a) Talk to the ST-Link over USB: version, mode, target voltage. Read-only. */
    private fun stLink(): String {
        usb.refreshDevices()
        val dev = usb.devicesFlow.value.firstOrNull { it.driverKind == UsbDriverKind.ST_LINK }
            ?: return "FAILED: no ST-Link found. Plug it in with an OTG cable, then run the test again."
        if (!dev.hasPermission) {
            usb.requestPermission(dev.deviceId)
            return "Android asked for USB permission for ${dev.productName}. Allow it, then run the test again."
        }
        val conn = usb.openStLink(dev.deviceId).getOrElse { return "FAILED: ${it.message}" }
        val out = StringBuilder()
        try {
            val swim = StLinkSwim(conn) { out.appendLine(it) }
            val v = swim.getVersion()
            out.appendLine("ST-Link ${v.label}, USB %04X:%04X".format(v.vid, v.pid))
            out.appendLine("Mode: ${swim.getMode()} (0 DFU, 1 mass storage, 2 debug, 3 SWIM)")
            out.appendLine("Target voltage: %.2f V".format(swim.getTargetVoltage()))
            out.appendLine(if (v.swim > 0) "PASS: ST-Link answers and supports SWIM." else "FAIL: this firmware has no SWIM support.")
        } finally {
            conn.close()
        }
        return out.toString().trim()
    }

    /** (b) Unpack bundled SDCC through its symlinks, run --version, and compile a tiny STM8 file. */
    private fun sdcc(): String {
        val root = toolchains.bundledSdccRoot()
            ?: return "FAILED: this APK has no SDCC. Run the 'Build SDCC (Android ARM64)' workflow and rebuild the APK."
        val out = StringBuilder("SDCC root: ${root.absolutePath}\n")
        val sdcc = File(root, "bin/sdcc")
        out.appendLine("bin/sdcc -> ${runCatching { java.nio.file.Files.readSymbolicLink(sdcc.toPath()) }.getOrNull()}")
        val builder = Stm8SdccBuilder(root, File(toolchains.appCacheDir(), "sdcc-tmp"))
        val work = File(toolchains.appCacheDir(), "sdcc-test").apply { deleteRecursively(); mkdirs() }
        val cc1 = builder.findCc1()
        out.appendLine(
            "cc1 -> " + (cc1?.let { "${it.path} => ${runCatching { java.nio.file.Files.readSymbolicLink(it.toPath()) }.getOrNull()} " +
                "(exists=${it.exists()}, executable=${it.canExecute()})" } ?: "NOT FOUND under ${File(root, "libexec").path}"),
        )
        val ver = StringBuilder()
        val rc = builder.runTool(listOf(sdcc.path, "--version"), work) { ver.appendLine(it) }
        out.appendLine("sdcc --version (exit $rc): ${ver.toString().trim()}")
        if (rc != 0) return out.append("FAIL: SDCC did not run.").toString()
        File(work, "t.c").writeText("void main(void) { volatile unsigned char x = 1; while (x) { x++; } }\n")
        val log = StringBuilder()
        val share = File(root, "share/sdcc")
        val cc = builder.runTool(
            listOf(sdcc.path, "-mstm8", "--std-sdcc11", "-I${File(share, "include").path}", "-L${File(share, "lib/stm8").path}",
                File(work, "t.c").path, "-o", File(work, "t.ihx").path), work,
        ) { log.appendLine(it) }
        val ihx = File(work, "t.ihx")
        out.appendLine("compile+link (exit $cc), t.ihx ${if (ihx.exists()) "${ihx.length()} bytes" else "missing"}")
        if (log.isNotBlank()) out.appendLine(log.toString().trim())
        out.append(if (cc == 0 && ihx.exists()) "PASS: SDCC runs on this device and builds STM8 code." else "FAIL: SDCC ran but could not build.")
        return out.toString()
    }

    /** (c) Run a tool shipped inside the APK (nativeLibraryDir) from the extension. */
    private fun bundledTool(): String {
        val tool = toolchains.resolveExecutable("ardroid-avrcc")
            ?: return "FAILED: bundled tool ardroid-avrcc not found in ${context.applicationInfo.nativeLibraryDir}"
        val r = NativeBridge.probeAndRun(tool.absolutePath, listOf("--version"), context.cacheDir.absolutePath)
        return buildString {
            appendLine("Tool: ${tool.absolutePath}")
            appendLine("execve ok: ${r.execveSucceeded}, exit ${r.exitCode}")
            if (r.output.isNotBlank()) appendLine(r.output.trim())
            if (r.errorReason.isNotBlank()) appendLine(r.errorReason)
            append(if (r.execveSucceeded) "PASS: a bundled executable runs." else "FAIL: execution was blocked.")
        }
    }
}
