package com.example.ardroid.extensions

import android.content.Context
import com.example.ardroid.compiler.Ch32vBuilder
import com.example.ardroid.compiler.Ch32vTargets
import com.example.ardroid.compiler.Stm8SdccBuilder
import com.example.ardroid.core.model.UsbDriverKind
import com.example.ardroid.core.nativebridge.NativeBridge
import com.example.ardroid.stm8.StLinkSwim
import com.example.ardroid.toolchain.ToolchainManager
import com.example.ardroid.usb.UsbSerialManager
import java.io.File

enum class ExtensionTestKind { ST_LINK, SDCC, BUNDLED_TOOL, RISCV, MINICHLINK }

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
            ExtensionTestKind.RISCV -> riscv()
            ExtensionTestKind.MINICHLINK -> minichlink()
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

    /** (d) The bundled RISC-V GCC: version, the libc headers, one compile per architecture, and a link with libgcc. */
    private fun riscv(): String {
        val root = toolchains.bundledRiscvRoot()
            ?: return "FAILED: this APK has no RISC-V compiler. Run the 'Build RISC-V (CH32V) Android toolchain' workflow and rebuild the APK."
        val out = StringBuilder("RISC-V root: ${root.absolutePath}\n")
        val b = Ch32vBuilder(root, File(toolchains.appCacheDir(), "riscv-tmp"))
        val work = File(toolchains.appCacheDir(), "riscv-test").apply { deleteRecursively(); mkdirs() }
        val gcc = File(root, "bin/${Ch32vBuilder.PREFIX}-gcc")
        val ver = StringBuilder()
        val rc = b.runTool(listOf(gcc.path, "--version"), work) { ver.appendLine(it) }
        out.appendLine("gcc --version (exit $rc): ${ver.toString().lineSequence().firstOrNull().orEmpty()}")
        if (rc != 0) return out.append("FAIL: the RISC-V compiler did not run.").toString()
        val fun_ = File(root, "share/ch32fun")
        val headers = File(fun_, "newlib-include")
        out.appendLine("libc headers: ${if (File(headers, "stdio.h").exists() && File(headers, "stdint.h").exists()) "present" else "MISSING (${headers.path})"}")
        out.appendLine("ch32fun: ${if (File(fun_, "ch32fun/ch32fun.c").exists()) "present" else "MISSING"}; examples: ${File(fun_, "examples").list()?.size ?: 0}")
        out.appendLine("linker scripts: " + (File(fun_, "ld").list()?.sorted()?.joinToString(", ").orEmpty().ifEmpty { "none" }))
        File(work, "t.c").writeText("#include <stdint.h>\n#include <stdio.h>\nvolatile uint32_t x;\nint main(void) { x = 1; while (x) { x++; } return 0; }\n")
        var allOk = true
        for (mcu in listOf("ch32v003f4p6", "ch32v203c8t6", "ch32v307vct6")) {
            val t = Ch32vTargets.forMcu(mcu) ?: continue
            val log = StringBuilder()
            val obj = File(work, "${t.prefix}.o")
            val flags = Ch32vBuilder.compileFlags(mcu, t.cpuMhz, listOf(headers.path))
            val c = b.runTool(listOf(gcc.path) + flags + listOf("-c", File(work, "t.c").path, "-o", obj.path), work) { log.appendLine(it) }
            val ok = c == 0 && obj.exists()
            allOk = allOk && ok
            out.appendLine("compile ${t.march}/${t.mabi}: ${if (ok) "ok" else "FAILED (exit $c)"}")
            if (!ok) out.appendLine(log.toString().trim().take(600))
        }
        val ld = File(fun_, "ld/ch32v003.ld")
        if (ld.exists()) {
            val log = StringBuilder()
            val flags = Ch32vBuilder.compileFlags("ch32v003f4p6", 48, listOf(headers.path))
            val elf = File(work, "t.elf")
            val l = b.runTool(listOf(gcc.path) + flags + listOf(File(work, "t.c").path, "-o", elf.path) + Ch32vBuilder.linkFlags(ld.path), work) { log.appendLine(it) }
            val ok = l == 0 && elf.exists()
            allOk = allOk && ok
            out.appendLine("link with libgcc: ${if (ok) "ok" else "FAILED (exit $l)"}")
            if (!ok) out.appendLine(log.toString().trim().take(600))
        } else { out.appendLine("link: skipped (no ch32v003.ld)"); allOk = false }
        out.append(if (allOk) "PASS: the RISC-V compiler builds CH32V code on this device." else "FAIL: see the lines above.")
        return out.toString()
    }

    /** (e) minichlink: present, runs (prints its help), and whether a WCH-LinkE is plugged in. Changes nothing. */
    private fun minichlink(): String {
        val exe = File(context.applicationInfo.nativeLibraryDir, "libminichlink.so")
        val out = StringBuilder()
        if (!exe.exists()) return "FAILED: this APK has no minichlink. Run the 'Build minichlink (Android ARM64)' workflow and rebuild the APK."
        out.appendLine("minichlink: ${exe.absolutePath} (${exe.length()} bytes)")
        val r = NativeBridge.probeAndRun(exe.absolutePath, listOf("-h"), context.cacheDir.absolutePath)
        out.appendLine("execve ok: ${r.execveSucceeded}, exit ${r.exitCode}")
        val text = (r.output + "\n" + r.errorReason).trim()
        if (text.isNotBlank()) out.appendLine(text.lines().take(6).joinToString("\n"))
        usb.refreshDevices()
        val links = usb.devicesFlow.value.filter { it.driverKind == UsbDriverKind.WCH_LINK }
        if (links.isEmpty()) out.appendLine("WCH-LinkE: not plugged in (optional for this test).")
        else links.forEach { out.appendLine("WCH-LinkE: ${it.productName ?: "WCH-Link"} %04X:%04X, USB permission ${if (it.hasPermission) "granted" else "NOT granted yet"}".format(it.vendorId, it.productId)) }
        out.append(if (r.execveSucceeded) "PASS: minichlink runs on this device." else "FAIL: minichlink could not be started.")
        return out.toString()
    }
}
