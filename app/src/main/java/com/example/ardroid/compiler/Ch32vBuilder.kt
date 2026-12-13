package com.example.ardroid.compiler

import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.BuildArtifact
import com.example.ardroid.core.model.DiagnosticItem
import com.example.ardroid.core.model.DiagnosticSeverity
import com.example.ardroid.stm8.IntelHexImage
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

data class Ch32vBuildOutcome(
    val success: Boolean,
    val exitCode: Int,
    val failureCategory: String?,
    val artifacts: List<BuildArtifact>,
    val diagnostics: List<DiagnosticItem>,
    val summary: String,
)

/**
 * Compiles C for a WCH CH32V003 with the bundled RISC-V GCC (rv32ec) and the ch32fun library, then makes .hex and .bin.
 * Compile only: uploading needs a WCH-LinkE, which is not supported yet. C only: the bundled GCC has no C++ front end.
 *
 * Bundled layout (see riscv-data.zip / riscv-map.txt): bin/riscv32-unknown-elf-gcc, riscv32-unknown-elf/bin/{as,ld,...},
 * libexec/gcc/riscv32-unknown-elf/<ver>/cc1, lib/gcc/..., share/ch32fun/{ch32fun,extralibs,misc}, share/ch32fun/ld/<mcu>.ld.
 */
class Ch32vBuilder(private val root: File, private val tmpDir: File) {
    companion object {
        const val PREFIX = "riscv32-unknown-elf"

        /** ch32fun's usual flags for CH32V003 (rv32ec, no libc: ch32fun brings its own startup and printf). */
        fun compileFlags(mcu: String, cpuMhz: Int, includeDirs: List<String>): List<String> = buildList {
            val t = Ch32vTargets.forMcu(mcu) ?: Ch32vTargets.fallback
            addAll(listOf("-g", "-Os", "-ffunction-sections", "-fdata-sections", "-fmessage-length=0", "-msmall-data-limit=8"))
            addAll(listOf("-march=${t.march}", "-mabi=${t.mabi}", "-static-libgcc", "-nostdlib", "-Wall"))
            t.defines.forEach { add("-D$it=1") }                 // -DCH32V003=1 and the family define
            add("-DF_CPU=${cpuMhz}000000UL")
            includeDirs.forEach { add("-I$it") }
        }

        /** The cross-built libgcc of the matching multilib is found by GCC itself; ch32fun's prebuilt one is rv32e only. */
        fun linkFlags(linkerScript: String, mapFile: String? = null): List<String> = buildList {
            // No LTO on Android: lto1 / lto-wrapper live outside the APK's executable folder, so the linker plugin is off too.
            addAll(listOf("-T", linkerScript, "-Wl,--gc-sections", "-fno-use-linker-plugin"))
            if (mapFile != null) add("-Wl,-Map=$mapFile")
            add("-lgcc")
        }

        private val diagRegex = Regex("""^(.+?):(\d+):(?:(\d+):)?\s*(error|fatal error|warning):\s*(.+)$""")

        fun parseDiagnostics(output: String): List<DiagnosticItem> = output.lineSequence().mapNotNull { raw ->
            val m = diagRegex.matchEntire(raw.trim()) ?: return@mapNotNull null
            DiagnosticItem(
                file = m.groupValues[1].substringAfterLast('/'),
                line = m.groupValues[2].toIntOrNull() ?: 1,
                column = m.groupValues[3].toIntOrNull() ?: 1,
                severity = if (m.groupValues[4] == "warning") DiagnosticSeverity.WARNING else DiagnosticSeverity.ERROR,
                message = m.groupValues[5],
            )
        }.toList()
    }

    private val gcc = File(root, "bin/$PREFIX-gcc")
    private val objcopy = File(root, "bin/$PREFIX-objcopy")
    private val size = File(root, "bin/$PREFIX-size")
    private val nm = File(root, "$PREFIX/bin/nm")
    private val fun_ = File(root, "share/ch32fun")

    fun build(
        projectName: String,
        projectRoot: File,
        buildDir: File,
        board: BoardSpec,
        extraFlags: List<String>,
        emit: (String) -> Unit,
    ): Ch32vBuildOutcome {
        if (!gcc.exists()) {
            emit("[ERROR] RISC-V GCC is not installed in this APK (missing ${gcc.path}).")
            return fail(127, "MISSING_TOOLCHAIN", "RISC-V GCC missing")
        }
        val ch32fun = File(fun_, "ch32fun")
        val target = Ch32vTargets.forMcu(board.mcu) ?: Ch32vTargets.fallback
        val ld = File(fun_, "ld/${target.ldName}")
        if (!File(ch32fun, "ch32fun.c").exists() || !ld.exists()) {
            emit("[ERROR] ch32fun or the linker script for ${board.mcu} is missing from this APK (${ch32fun.path}, ${ld.path}).")
            return fail(127, "MISSING_TOOLCHAIN", "ch32fun missing")
        }
        val skip = setOf(".git", ".github", ".vscode", ".idea", "build", "examples", "docs")
        val sources = projectRoot.walkTopDown()
            .onEnter { it == projectRoot || it.name !in skip }
            .filter { it.isFile && (it.extension.equals("c", true) || it.extension.equals("S", false)) }
            .sortedBy { it.path }.toList()
        if (sources.none { it.extension.equals("c", true) }) {
            emit("[ERROR] No .c source files in the project (CH32V projects are C only).")
            return fail(1, "NO_SOURCES", "No .c files")
        }
        val includeDirs = linkedSetOf(projectRoot.path)
        projectRoot.walkTopDown().onEnter { it == projectRoot || it.name !in skip }
            .filter { it.isFile && it.extension.lowercase() == "h" }
            .forEach { it.parentFile?.let { d -> includeDirs.add(d.path) } }
        includeDirs.add(ch32fun.path)
        includeDirs.add(File(fun_, "extralibs").path)
        // The bare-metal GCC ships no libc headers; ch32fun needs <stdint.h>/<stdio.h> from newlib (bundled copy).
        File(fun_, "newlib-include").takeIf { it.isDirectory }?.let { includeDirs.add(it.path) }

        val flags = compileFlags(board.mcu, board.cpuFreqMhz, includeDirs.toList()) + extraFlags
        val log = StringBuilder()
        fun line(s: String) { log.appendLine(s); emit(s) }

        // ch32fun.c is built from the bundled library, the rest from the project. One gcc call links everything (LTO).
        val inputs = sources.map { it.path } + File(ch32fun, "ch32fun.c").path
        val elf = File(buildDir, "$projectName.elf").also { it.parentFile?.mkdirs() }
        val mapFile = File(buildDir, "$projectName.map")
        line("[CC+LD] gcc ${sources.joinToString(" ") { it.name }} + ch32fun.c")
        val rc = runTool(listOf(gcc.path) + flags + inputs + listOf("-o", elf.path) + linkFlags(ld.path, mapFile.path), projectRoot, ::line)
        if (rc != 0 || !elf.exists()) {
            return Ch32vBuildOutcome(false, if (rc == 0) 1 else rc, if (log.contains("undefined reference")) "LINK_ERROR" else "COMPILE_ERROR",
                emptyList(), parseDiagnostics(log.toString()), "Build failed")
        }

        val hex = File(buildDir, "$projectName.hex")
        val bin = File(buildDir, "$projectName.bin")
        if (runTool(listOf(objcopy.path, "-O", "ihex", elf.path, hex.path), projectRoot, ::line) != 0 || !hex.exists() ||
            runTool(listOf(objcopy.path, "-O", "binary", elf.path, bin.path), projectRoot, ::line) != 0 || !bin.exists()) {
            line("[ERROR] objcopy failed to produce the .hex/.bin files.")
            return Ch32vBuildOutcome(false, 1, "NO_ARTIFACT", emptyList(), parseDiagnostics(log.toString()), "objcopy failed")
        }
        val image = try { IntelHexImage.parse(hex.readText()) } catch (e: IllegalArgumentException) { null }
        if (image == null || image.isEmpty) {
            line("[ERROR] The build produced an empty or unreadable HEX file.")
            return Ch32vBuildOutcome(false, 1, "NO_ARTIFACT", emptyList(), parseDiagnostics(log.toString()), "Bad HEX")
        }
        val sizeOut = StringBuilder()
        if (size.exists()) runTool(listOf(size.path, elf.path), projectRoot) { sizeOut.appendLine(it) }
        val sz = Ch32vReport.parseSize(sizeOut.toString())
        if (sz != null) Ch32vReport.summary(sz, board.flashKb * 1024L, board.ramKb * 1024L).forEach(::line) else line(sizeOut.toString().trim())
        if (nm.exists()) {
            val nmOut = StringBuilder()
            runTool(listOf(nm.path, "-S", "-C", elf.path), projectRoot) { nmOut.appendLine(it) }
            Ch32vReport.symbolLines(Ch32vReport.parseSymbols(nmOut.toString())).forEach(::line)
        }
        line("[IMG] Generated ${hex.name} and ${bin.name} (${image.totalBytes} bytes)")
        val flashLimit = board.flashKb * 1024
        val note = if (image.totalBytes > flashLimit) "Too big: ${image.totalBytes} bytes, flash is $flashLimit" else "Flash payload: ${image.totalBytes} of $flashLimit bytes"
        if (image.totalBytes > flashLimit) line("[WARN] $note")
        val artifacts = listOf(
            BuildArtifact(hex.name, hex.absolutePath, "IHEX", hex.length(), image.totalBytes <= flashLimit, note),
            BuildArtifact(bin.name, bin.absolutePath, "BIN", bin.length(), image.totalBytes <= flashLimit, note),
            BuildArtifact(elf.name, elf.absolutePath, "ELF", elf.length(), true, "Debug symbols"),
        ) + (if (mapFile.exists()) listOf(BuildArtifact(mapFile.name, mapFile.absolutePath, "MAP", mapFile.length(), true, "Linker map")) else emptyList())
        return Ch32vBuildOutcome(true, 0, null, artifacts, parseDiagnostics(log.toString()), "Built ${hex.name} (${image.totalBytes} bytes)")
    }

    private fun fail(code: Int, category: String, summary: String) = Ch32vBuildOutcome(false, code, category, emptyList(), emptyList(), summary)

    fun runTool(command: List<String>, workDir: File, onLine: (String) -> Unit): Int {
        tmpDir.mkdirs()
        val pb = ProcessBuilder(command).directory(workDir).redirectErrorStream(true)
        val env = pb.environment()
        // The bundled programs are symlinks into the app's library folder, so GCC cannot work out its own install
        // prefix from argv[0]. Point it at the real folders instead.
        val bin = File(root, "bin").absolutePath
        val toolBin = File(root, "$PREFIX/bin").absolutePath
        val libexec = File(root, "libexec").takeIf { it.isDirectory }?.walkTopDown()?.maxDepth(4)
            ?.filter { it.isDirectory }?.map { it.absolutePath }?.toList() ?: emptyList()
        env["COMPILER_PATH"] = (listOf(bin, toolBin) + libexec).distinct().joinToString(":")
        env["GCC_EXEC_PREFIX"] = File(root, "lib/gcc/").absolutePath + "/"
        env["PATH"] = "$bin:$toolBin:" + (env["PATH"] ?: "/system/bin")
        env["TMPDIR"] = tmpDir.absolutePath; env["TMP"] = tmpDir.absolutePath; env["TEMP"] = tmpDir.absolutePath
        val proc = pb.start()
        BufferedReader(InputStreamReader(proc.inputStream)).use { r ->
            var l = r.readLine()
            while (l != null) { onLine(l); l = r.readLine() }
        }
        return proc.waitFor()
    }
}
