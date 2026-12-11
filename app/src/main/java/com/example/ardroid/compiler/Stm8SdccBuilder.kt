package com.example.ardroid.compiler

import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.BuildArtifact
import com.example.ardroid.core.model.DiagnosticItem
import com.example.ardroid.core.model.DiagnosticSeverity
import com.example.ardroid.stm8.IntelHexImage
import com.example.ardroid.stm8.Stm8Device
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/** What an STM8 build produced; CompilerEngine turns it into a BuildResult. */
data class Stm8BuildOutcome(
    val success: Boolean,
    val exitCode: Int,
    val failureCategory: String?,
    val artifacts: List<BuildArtifact>,
    val diagnostics: List<DiagnosticItem>,
    val summary: String,
)

/** Compiles C for an STM8 with the bundled SDCC and links it into an Intel HEX file. C only: SDCC has no C++. */
class Stm8SdccBuilder(
    private val sdccRoot: File,
    private val tmpDir: File,
) {
    companion object {
        /** `main.c:12: error 20: Undefined identifier 'x'`, `main.c:5: warning 85: ...`, `main.c:7: syntax error: ...` */
        private val diagRegex = Regex("""^(.+?):(\d+):\s*(error|warning|syntax error)\s*(?:\d+)?\s*:?\s*(.*)$""")

        fun parseDiagnostics(output: String): List<DiagnosticItem> = output.lineSequence().mapNotNull { raw ->
            val m = diagRegex.matchEntire(raw.trim()) ?: return@mapNotNull null
            val kind = m.groupValues[3]
            DiagnosticItem(
                file = m.groupValues[1].substringAfterLast('/'),
                line = m.groupValues[2].toIntOrNull() ?: 1,
                column = 1,
                severity = if (kind == "warning") DiagnosticSeverity.WARNING else DiagnosticSeverity.ERROR,
                message = (if (kind == "syntax error") "syntax error: " else "") + m.groupValues[4],
            )
        }.toList()
    }

    fun build(
        projectName: String,
        projectRoot: File,
        buildDir: File,
        board: BoardSpec,
        extraFlags: List<String>,
        emit: (String) -> Unit,
    ): Stm8BuildOutcome {
        val device = Stm8Device.forMcu(board.mcu)
        val sdcc = File(sdccRoot, "bin/sdcc")
        if (!sdcc.exists()) {
            emit("[ERROR] SDCC is not installed in this APK (missing ${sdcc.path}).")
            return fail(127, "MISSING_TOOLCHAIN", "SDCC missing")
        }
        val skip = setOf(".git", ".github", ".vscode", ".idea", "build", "examples", "docs")
        val sources = projectRoot.walkTopDown()
            .onEnter { it == projectRoot || it.name !in skip }
            .filter { it.isFile && it.extension.equals("c", ignoreCase = true) }
            .sortedBy { it.path }
            .toList()
        if (sources.isEmpty()) {
            emit("[ERROR] No .c source files in the project (STM8 projects are C only).")
            return fail(1, "NO_SOURCES", "No .c files")
        }
        val includeDirs = linkedSetOf(projectRoot)
        projectRoot.walkTopDown().onEnter { it == projectRoot || it.name !in skip }
            .filter { it.isFile && it.extension.lowercase() == "h" }
            .forEach { it.parentFile?.let(includeDirs::add) }

        val debug = "--debug" in extraFlags
        val share = File(sdccRoot, "share/sdcc")
        val mcuDefine = "-D" + board.mcu.uppercase().take(8)          // STM8S003, STM8S103, STM8S105
        val common = buildList {
            add("-mstm8")
            add("--std-sdcc11")
            add(mcuDefine)
            add("-DF_CPU=${board.cpuFreqMhz}000000UL")
            add("-I${File(share, "include/stm8").path}")
            add("-I${File(share, "include").path}")
            includeDirs.forEach { add("-I${it.path}") }
            if (debug) add("--debug")
            addAll(extraFlags.filter { it != "--debug" })
        }

        val objDir = File(buildDir, "obj").apply { mkdirs() }
        val outputLines = StringBuilder()
        fun line(s: String) { outputLines.appendLine(s); emit(s) }

        val rels = mutableListOf<File>()
        for (src in sources) {
            val rel = File(objDir, src.nameWithoutExtension + ".rel")
            line("[CC] sdcc ${src.name}")
            val rc = runTool(listOf(sdcc.path, "-c") + common + listOf(src.path, "-o", rel.path), projectRoot, ::line)
            if (rc != 0 || !rel.exists()) {
                return Stm8BuildOutcome(false, if (rc == 0) 1 else rc, "COMPILE_ERROR", emptyList(), parseDiagnostics(outputLines.toString()), "Compile failed")
            }
            rels.add(rel)
        }

        val linkCommon = buildList {
            add("-mstm8")
            add("-L${File(share, "lib/stm8").path}")
            if (device != null) {
                add("--code-size"); add(device.flashSize.toString())
                add("--iram-size"); add(device.ramSize.toString())
            }
            if (debug) add("--debug")
        }
        val ihx = File(buildDir, "$projectName.ihx")
        line("[LD] Linking $projectName.ihx")
        var rc = runTool(listOf(sdcc.path) + linkCommon + listOf("--out-fmt-ihx") + rels.map { it.path } + listOf("-o", ihx.path), projectRoot, ::line)
        if (rc != 0 || !ihx.exists()) {
            return Stm8BuildOutcome(false, if (rc == 0) 1 else rc, "LINK_ERROR", emptyList(), parseDiagnostics(outputLines.toString()), "Link failed")
        }

        val artifacts = mutableListOf<BuildArtifact>()
        val hex = File(buildDir, "$projectName.hex")
        ihx.copyTo(hex, overwrite = true)
        val image = try { IntelHexImage.parse(hex.readText()) } catch (e: IllegalArgumentException) { null }
        if (image == null || image.isEmpty) {
            line("[ERROR] SDCC produced an unreadable or empty HEX file.")
            return Stm8BuildOutcome(false, 1, "NO_ARTIFACT", emptyList(), parseDiagnostics(outputLines.toString()), "Bad HEX")
        }
        line("[IMG] Generated ${hex.name} (${image.totalBytes} bytes)")
        artifacts.add(
            BuildArtifact(
                fileName = hex.name, absolutePath = hex.absolutePath, format = "IHEX", sizeBytes = hex.length(), isValid = true,
                summary = "Flash payload: ${image.totalBytes} bytes" + (device?.let { " (${it.flashSize / 1024} KB max)" } ?: ""),
            )
        )

        if (debug) {
            val elf = File(buildDir, "$projectName.elf")
            line("[LD] Linking $projectName.elf (debug)")
            rc = runTool(listOf(sdcc.path) + linkCommon + listOf("--out-fmt-elf") + rels.map { it.path } + listOf("-o", elf.path), projectRoot, ::line)
            if (rc == 0 && elf.exists()) {
                artifacts.add(BuildArtifact(elf.name, elf.absolutePath, "ELF", elf.length(), true, "Debug symbols"))
            } else {
                line("[WARN] ELF output failed; the HEX file is still usable.")
            }
        }
        return Stm8BuildOutcome(true, 0, null, artifacts, parseDiagnostics(outputLines.toString()), "Built ${hex.name} (${image.totalBytes} bytes)")
    }

    private fun fail(code: Int, category: String, summary: String) =
        Stm8BuildOutcome(false, code, category, emptyList(), emptyList(), summary)

    /** The cc1 symlink/file the APK installs under libexec/, or null if the package does not have one. */
    fun findCc1(): File? = File(sdccRoot, "libexec").takeIf { it.isDirectory }?.walkTopDown()
        ?.firstOrNull { it.name == "cc1" && (it.isFile || java.nio.file.Files.isSymbolicLink(it.toPath())) }

    /** Runs one SDCC process with PATH/SDCC_HOME/TMPDIR set for the bundled layout. Named runTool so it never shadows stdlib run. */
    fun runTool(command: List<String>, workDir: File, onLine: (String) -> Unit): Int {
        tmpDir.mkdirs()
        val pb = ProcessBuilder(command).directory(workDir).redirectErrorStream(true)
        val env = pb.environment()
        env["SDCC_HOME"] = sdccRoot.absolutePath
        env["PATH"] = File(sdccRoot, "bin").absolutePath + ":" + (env["PATH"] ?: "/system/bin")
        // sdcpp is a GCC driver that must start cc1. Point it at the folder holding cc1 so it does not depend on
        // guessing its own install prefix (when it cannot find cc1 Android reports a misleading "Permission denied").
        findCc1()?.parentFile?.let { env["COMPILER_PATH"] = it.absolutePath }
        env["TMPDIR"] = tmpDir.absolutePath
        env["TMP"] = tmpDir.absolutePath
        env["TEMP"] = tmpDir.absolutePath
        val proc = pb.start()
        BufferedReader(InputStreamReader(proc.inputStream)).use { r ->
            var l = r.readLine()
            while (l != null) { onLine(l); l = r.readLine() }
        }
        return proc.waitFor()
    }
}
