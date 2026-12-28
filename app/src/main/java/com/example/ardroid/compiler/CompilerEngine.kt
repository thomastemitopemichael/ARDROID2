package com.example.ardroid.compiler

import android.os.Build
import com.example.ardroid.boardmanager.BoardRepository
import com.example.ardroid.boardmanager.BoardOptions
import com.example.ardroid.boardmanager.BoardOptionsStore
import com.example.ardroid.boardmanager.BoardsTxtParser
import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.BuildArtifact
import com.example.ardroid.core.model.BuildResult
import com.example.ardroid.core.model.DiagnosticItem
import com.example.ardroid.core.model.DiagnosticSeverity
import com.example.ardroid.core.model.PlatformFamily
import com.example.ardroid.core.model.ProjectBuildSystem
import com.example.ardroid.core.nativebridge.NativeBridge
import com.example.ardroid.librarymanager.LibraryRepository
import com.example.ardroid.storage.BuildRecordDao
import com.example.ardroid.storage.BuildRecordEntity
import com.example.ardroid.storage.InstalledLibraryDao
import com.example.ardroid.storage.ProjectEntity
import com.example.ardroid.storage.WorkspaceStorageManager
import com.example.ardroid.toolchain.ToolchainManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicReference

class CompilerEngine(
    private val storage: WorkspaceStorageManager,
    private val boardRepository: BoardRepository,
    private val libraryRepository: LibraryRepository,
    private val installedLibraryDao: InstalledLibraryDao,
    private val toolchainManager: ToolchainManager,
    private val buildRecordDao: BuildRecordDao,
) {
    private val activeProcess = AtomicReference<Process?>(null)

    fun cancelCurrentBuild() {
        activeProcess.getAndSet(null)?.let { proc ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    proc.destroyForcibly()
                } else {
                    proc.destroy()
                }
            }
        }
    }

    suspend fun compileProject(
        project: ProjectEntity,
        board: BoardSpec,
        customToolchainDir: String,
        onLogLine: (String) -> Unit,
    ): BuildResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val console = StringBuilder()
        fun emit(line: String) {
            console.appendLine(line)
            onLogLine(line)
        }

        val buildSystem = runCatching { ProjectBuildSystem.valueOf(project.buildSystem) }
            .getOrDefault(ProjectBuildSystem.ARDUINO_SKETCH)
        val projectRoot = File(project.rootPath)
        val buildOutDir = File(storage.buildsDir, project.id).apply {
            deleteRecursively()
            mkdirs()
        }
        val objDir = File(buildOutDir, "obj").apply { mkdirs() }
        val sketchOutDir = File(buildOutDir, "sketch").apply { mkdirs() }

        emit("=== ARDROID Local Build Pipeline ===")
        emit("Project: ${project.name} (${buildSystem.label})")
        emit("Target Board: ${board.name} [${board.id}]")
        emit("MCU: ${board.mcu} @ ${board.cpuFreqMhz} MHz | Flash: ${board.flashKb} KB | RAM: ${board.ramKb} KB")
        emit("Native Engine: ${NativeBridge.engineInfo()}")

        var preprocessedPath: String? = null
        val diagnostics = mutableListOf<DiagnosticItem>()
        val artifacts = mutableListOf<BuildArtifact>()

        try {
            currentCoroutineContext().ensureActive()

            if (board.family == PlatformFamily.STM8 || buildSystem == ProjectBuildSystem.SDCC_C) {
                return@withContext compileStm8(project, board, buildSystem, projectRoot, buildOutDir, startMs, console, ::emit)
            }
            if (board.family == PlatformFamily.CH32V || buildSystem == ProjectBuildSystem.CH32FUN_C) {
                return@withContext compileCh32v(project, board, buildSystem, projectRoot, buildOutDir, startMs, console, ::emit)
            }

            // Step 1: Collect source files
            // Skip VCS/IDE/test folders so imported repositories don't pull in unrelated sources.
            val skipDirNames = setOf(".git", ".github", ".pio", ".vscode", ".idea", "node_modules", "examples", "example", "test", "tests", "docs", "doc")
            val allFiles = projectRoot.walkTopDown()
                .onEnter { d -> d == projectRoot || d.name !in skipDirNames }
                .filter { it.isFile }
                .toList()
            val inoFiles = allFiles.filter { it.extension.equals("ino", true) }
                .sortedWith(compareBy<File> { !it.name.equals("${project.name}.ino", true) }.thenBy { it.name })
            val cFiles = allFiles.filter { it.extension.equals("c", true) }
            val cppFiles = allFiles.filter { it.extension.lowercase() in setOf("cpp", "cxx") }
            val headerFiles = allFiles.filter { it.extension.lowercase() in setOf("h", "hpp") }

            // Step 2: Preprocess .ino sketch using C++20 native preprocessor
            val detectedIncludes = linkedSetOf<String>()
            if (buildSystem == ProjectBuildSystem.ARDUINO_SKETCH && inoFiles.isNotEmpty()) {
                val combined = buildString {
                    for (f in inoFiles) {
                        append("// File: ${f.name}\n")
                        append(f.readText())
                        append("\n")
                    }
                }
                val preprocessed = NativeBridge.preprocessSketch(project.name, combined, 0)
                val outCpp = File(sketchOutDir, "${project.name}.ino.cpp")
                outCpp.writeText(preprocessed)
                preprocessedPath = outCpp.absolutePath
                emit("[PREPROC] Generated ${outCpp.name} (${preprocessed.length} bytes)")

            }

            // Scan every project source (not only the .ino files) so includes inside src/*.cpp and headers are found too.
            val includeRegex = Regex("""^\s*#\s*include\s*[<"]([^>"]+)[>"]""", RegexOption.MULTILINE)
            (inoFiles + cFiles + cppFiles + headerFiles).forEach { f ->
                includeRegex.findAll(f.readText()).forEach { m -> detectedIncludes.add(m.groupValues[1]) }
            }

            // Step 3: Resolve libraries: the project's own headers, libraries bundled with the board core
            // (WiFi, Wire, SPI, ...), and installed libraries, following includes transitively.
            val installedLibs = installedLibraryDao.getAll()
            val libIncludeDirs = mutableListOf<File>()
            val matchedLibRoots = linkedSetOf<File>()

            // Folders holding the project's own headers, so #include "x.h" works from any source file (src/, include/, ...).
            val projectIncludeDirs = linkedSetOf<File>().apply {
                add(projectRoot)
                for (n in listOf("src", "include", "inc")) File(projectRoot, n).takeIf { it.isDirectory }?.let { add(it) }
                headerFiles.forEach { h -> h.parentFile?.let { add(it) } }
            }
            projectIncludeDirs.filter { it != projectRoot }.forEach { libIncludeDirs.add(it) }

            val platformLibsDir = boardRepository.findInstalledPlatformTxt(board.packageId)?.parentFile?.let { File(it, "libraries") }
            val coreLibRoots = platformLibsDir?.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: emptyList()

            fun libSrcDir(root: File): File = File(root, "src").takeIf { it.isDirectory } ?: root
            fun libProvides(root: File, inc: String): Boolean =
                File(libSrcDir(root), inc).isFile || File(root, inc).isFile || File(root, "utility/$inc").isFile
            fun scanLibIncludes(root: File): Set<String> {
                val out = linkedSetOf<String>()
                libSrcDir(root).walkTopDown()
                    .onEnter { d -> d.name != "examples" }
                    .filter { it.isFile && it.extension.lowercase() in setOf("h", "hpp", "c", "cpp", "cxx") && it.length() < 400_000 }
                    .take(400)
                    .forEach { f -> includeRegex.findAll(f.readText()).forEach { m -> out.add(m.groupValues[1]) } }
                return out
            }

            val pendingIncludes = detectedIncludes.toMutableList()
            val seenIncludes = hashSetOf<String>()
            var pendingIdx = 0
            while (pendingIdx < pendingIncludes.size) {
                val inc = pendingIncludes[pendingIdx++]
                if (!seenIncludes.add(inc)) continue
                if (projectIncludeDirs.any { File(it, inc).isFile }) continue
                val coreLib = coreLibRoots.firstOrNull { libProvides(it, inc) }
                // Several installed libraries may provide this header: prefer a matching name, then a matching architecture.
                val providers = installedLibs.filter { libProvides(File(it.installPath), inc) }
                val header = inc.substringAfterLast('/').substringBeforeLast('.')
                val best = providers.sortedWith(
                    compareByDescending<com.example.ardroid.storage.InstalledLibraryEntity> { it.name.replace(' ', '_').equals(header, ignoreCase = true) }
                        .thenByDescending { lib -> lib.architectures.split(',').any { it.trim() == "*" || it.trim().equals(board.architecture, ignoreCase = true) } }
                        .thenBy { it.name.lowercase() },
                ).firstOrNull()
                val installed = if (coreLib == null) best else null
                val ignored = providers.filter { it != installed }.map { "${it.name} v${it.version}" }
                if (ignored.isNotEmpty()) {
                    val used = installed?.let { "${it.name} v${it.version}" } ?: "${coreLib?.name} (board core)"
                    emit("[WARN] Library conflict for <$inc>: using $used, ignoring ${ignored.joinToString()}")
                }
                val libRoot = coreLib ?: installed?.let { File(it.installPath) } ?: continue
                if (!matchedLibRoots.add(libRoot)) continue
                val srcDir = libSrcDir(libRoot)
                if (libIncludeDirs.none { it.absolutePath == srcDir.absolutePath }) libIncludeDirs.add(srcDir)
                File(libRoot, "utility").takeIf { it.isDirectory && !File(libRoot, "src").isDirectory }?.let { u ->
                    if (libIncludeDirs.none { it.absolutePath == u.absolutePath }) libIncludeDirs.add(u)
                }
                if (coreLib != null) {
                    emit("[LIB] Resolved <$inc> -> ${libRoot.name} (bundled with the board core)")
                } else if (installed != null) {
                    val archs = installed.architectures.split(',').map { it.trim().lowercase() }
                    if (archs.isNotEmpty() && !archs.contains("*") && !archs.contains(board.architecture.lowercase())) {
                        emit("[WARN] Library '${installed.name}' declares architectures ${installed.architectures}, may be incompatible with ${board.architecture}")
                    } else {
                        emit("[LIB] Resolved <$inc> -> ${installed.name} v${installed.version}")
                    }
                }
                pendingIncludes.addAll(scanLibIncludes(libRoot))
            }

            // Step 4: Check board package core & platform.txt
            val platformTxtFile = boardRepository.findInstalledPlatformTxt(board.packageId)
            val platformProps = if (platformTxtFile != null) {
                emit("[CORE] Loaded platform.txt: ${platformTxtFile.absolutePath}")
                BoardsTxtParser.parseKeyValueFile(platformTxtFile.readText())
            } else {
                emit("[CORE] Board package '${board.packageId}' is not installed locally in packagesDir.")
                emptyMap()
            }

            // AVR cores: apply the chosen board menu options (clock, variant, ...) from boards.txt.
            val boardKey = board.id.substringAfterLast(':')
            val avrKv: Map<String, String> = platformTxtFile?.parentFile?.let { File(it, "boards.txt") }
                ?.takeIf { board.family == PlatformFamily.ARDUINO_AVR && it.isFile }
                ?.let {
                    BoardOptions.effectiveKv(
                        BoardsTxtParser.parseKeyValueFile(it.readText()), boardKey,
                        BoardOptionsStore.load(projectRoot, board.id),
                    )
                }.orEmpty()
            fun avrProp(key: String, fallback: String): String = avrKv["$boardKey.$key"] ?: fallback
            val avrMcu = avrProp("build.mcu", board.mcu)

            val coreDir = platformTxtFile?.parentFile?.let { File(it, "cores/${avrProp("build.core", board.buildCore)}") }
            val variantDir = platformTxtFile?.parentFile?.let { File(it, "variants/${avrProp("build.variant", board.buildVariant)}") }

            // Step 5: Locate required executable toolchain binaries
            val compilerCandidates = when (board.family) {
                PlatformFamily.ARDUINO_AVR -> listOf("avr-g++")
                PlatformFamily.ESP32 -> {
                    val mcu = board.mcu.lowercase()
                    when {
                        mcu.contains("c3") || mcu.contains("c6") || mcu.contains("c2") ||
                            mcu.contains("h2") || mcu.contains("c5") || mcu.contains("p4") -> listOf("riscv32-esp-elf-g++")
                        mcu.contains("s3") -> listOf("xtensa-esp32s3-elf-g++", "xtensa-esp-elf-g++")
                        mcu.contains("s2") -> listOf("xtensa-esp32s2-elf-g++", "xtensa-esp-elf-g++")
                        else -> listOf("xtensa-esp32-elf-g++", "xtensa-esp-elf-g++")
                    }
                }
                PlatformFamily.RP_PICO, PlatformFamily.RP_PICO2 -> {
                    if (buildSystem == ProjectBuildSystem.PICO_SDK_CMAKE) listOf("cmake") else listOf("arm-none-eabi-g++")
                }
                PlatformFamily.STM8 -> listOf("sdcc") // handled earlier by compileStm8; kept for exhaustiveness
                PlatformFamily.CH32V -> listOf("riscv32-unknown-elf-gcc") // handled earlier by compileCh32v
            }
            val requiredCompilerBin = compilerCandidates.first()

            val avrCoreInstalled = coreDir != null && File(coreDir, "Arduino.h").isFile
            val compilerExec = if (board.family == PlatformFamily.ARDUINO_AVR && !avrCoreInstalled) null
                else toolchainManager.resolveFirstExecutable(compilerCandidates, customToolchainDir)
            if (board.packageId == "lgt8fx:avr" && (!avrCoreInstalled || compilerExec == null)) {
                emit(if (!avrCoreInstalled) "[ERROR] Install 'LGT8fx Boards' in the Boards tab first."
                    else "[ERROR] This APK has no AVR compiler. Run the 'Build AVR Bionic Toolchain' workflow, then rebuild the APK.")
                return@withContext recordAndReturn(
                    project, board, buildSystem, false, 127, startMs, console.toString(),
                    diagnostics, artifacts, preprocessedPath, "MISSING_TOOLCHAIN",
                )
            }
            val builtinCompilerExec = if (
                compilerExec == null &&
                buildSystem != ProjectBuildSystem.PICO_SDK_CMAKE &&
                buildSystem != ProjectBuildSystem.ESP_IDF_CMAKE &&
                board.family in setOf(PlatformFamily.ARDUINO_AVR, PlatformFamily.RP_PICO, PlatformFamily.RP_PICO2)
            ) {
                toolchainManager.resolveExecutable("ardroid-avrcc", customToolchainDir)
            } else null

            if (compilerExec == null && builtinCompilerExec != null) {
                val elfInfo = NativeBridge.inspectElf(builtinCompilerExec.absolutePath)
                val probe = NativeBridge.probeAndRun(
                    builtinCompilerExec.absolutePath,
                    listOf("--version"),
                    buildOutDir.absolutePath,
                )
                if (!probe.execveSucceeded) {
                    emit("[ERROR] Bundled NDK compiler execve() failed: ${probe.errorReason}")
                    return@withContext recordAndReturn(
                        project, board, buildSystem, false, probe.exitCode, startMs, console.toString(),
                        diagnostics, artifacts, preprocessedPath, "EXECVE_BLOCKED",
                    )
                }
                emit("[TOOLCHAIN] External '$requiredCompilerBin' not installed.")
                emit("[TOOLCHAIN] Using bundled NDK Bionic PIE compiler: ${builtinCompilerExec.name}")
                emit("[ELF] ${elfInfo.summary}")
                emit("[INFO] ${probe.output.lineSequence().firstOrNull().orEmpty()}")
                emit("[SCOPE] Freestanding Arduino/C AVR & RP2040 codegen active (GPIO, delay, Serial, control flow, arithmetic). Unsupported external C++ headers/STL will emit explicit diagnostics.")

                val inputSources = buildList {
                    if (preprocessedPath != null) add(preprocessedPath)
                    cppFiles.forEach { add(it.absolutePath) }
                    cFiles.forEach { add(it.absolutePath) }
                }
                if (inputSources.isEmpty()) {
                    emit("[ERROR] No .ino/.c/.cpp source files in project.")
                    return@withContext recordAndReturn(
                        project, board, buildSystem, false, 1, startMs, console.toString(),
                        diagnostics, artifacts, preprocessedPath, "NO_SOURCES",
                    )
                }

                val primaryOutFile = if (board.family == PlatformFamily.ARDUINO_AVR) {
                    File(buildOutDir, "${project.name}.hex")
                } else {
                    File(buildOutDir, "${project.name}.uf2")
                }

                val cmd = buildList {
                    add(builtinCompilerExec.absolutePath)
                    add("-mmcu=${board.mcu}")
                    add("-DF_CPU=${board.cpuFreqMhz}000000L")
                    add("-DARDUINO=10819")
                    add("-DARDUINO_${board.buildBoard}")
                    add("-I${projectRoot.absolutePath}")
                    libIncludeDirs.forEach { add("-I${it.absolutePath}") }
                    addAll(inputSources)
                    add("-o")
                    add(primaryOutFile.absolutePath)
                }
                emit("[CC] ${builtinCompilerExec.name} -mmcu=${board.mcu} -> ${primaryOutFile.name}")
                val rc = runProcessStreaming(cmd, projectRoot, ::emit)
                parseGccDiagnostics(console.toString(), diagnostics)
                if (rc != 0) {
                    return@withContext recordAndReturn(
                        project, board, buildSystem, false, rc, startMs, console.toString(),
                        diagnostics, artifacts, preprocessedPath, "COMPILE_ERROR",
                    )
                }

                if (board.family == PlatformFamily.ARDUINO_AVR && primaryOutFile.exists()) {
                    val inspect = NativeBridge.inspectIntelHex(primaryOutFile.readText())
                    artifacts.add(
                        BuildArtifact(
                            fileName = primaryOutFile.name,
                            absolutePath = primaryOutFile.absolutePath,
                            format = "IHEX",
                            sizeBytes = primaryOutFile.length(),
                            isValid = inspect.valid,
                            summary = if (inspect.valid) "Flash payload: ${inspect.dataBytes} bytes (${board.flashKb} KB max)" else inspect.errorMessage,
                        )
                    )
                } else if (primaryOutFile.exists()) {
                    val ver = NativeBridge.verifyUf2(primaryOutFile.readBytes())
                    artifacts.add(
                        BuildArtifact(
                            fileName = primaryOutFile.name,
                            absolutePath = primaryOutFile.absolutePath,
                            format = "UF2",
                            sizeBytes = primaryOutFile.length(),
                            isValid = ver.valid,
                            summary = "${ver.blockCount} UF2 blocks (${ver.payloadBytes} bytes @ 0x${ver.baseAddress.toString(16)})",
                        )
                    )
                }

                if (artifacts.isEmpty()) {
                    emit("[ERROR] Bundled compiler exited 0 without producing output artifact.")
                    return@withContext recordAndReturn(
                        project, board, buildSystem, false, 1, startMs, console.toString(),
                        diagnostics, artifacts, preprocessedPath, "NO_ARTIFACT",
                    )
                }
                emit("=== Build Succeeded (${System.currentTimeMillis() - startMs} ms) ===")
                return@withContext recordAndReturn(
                    project, board, buildSystem, true, 0, startMs, console.toString(),
                    diagnostics, artifacts, preprocessedPath, null,
                    verifiedToolchainId = "ardroid:builtin-avrcc",
                    verifiedCompilationSummary = "Compiled ${board.mcu} -> ${primaryOutFile.name} (${primaryOutFile.length()} bytes)",
                )
            }

            if (compilerExec == null) {
                val sdkDirCheck = if (board.family == PlatformFamily.ESP32) boardRepository.findEsp32SdkDir(board) else null
                val msg = buildString {
                    appendLine("[ERROR] Required compiler binary '$requiredCompilerBin' (or compatible alias ${compilerCandidates.joinToString(" / ")}) is not installed or not executable on this device.")
                    appendLine("Board package installed: ${platformTxtFile != null}")
                    if (board.family == PlatformFamily.ESP32) {
                        appendLine("Target SDK libs (${board.mcu}-libs) installed: ${sdkDirCheck != null}")
                        appendLine("ESP32 Note: Official Espressif 'esp-x32' Linux-ARM64 archives target desktop glibc (/lib/ld-linux-aarch64.so.1) rather than Android Bionic (/system/bin/linker64), and upstream NDK Clang does not include the Xtensa backend.")
                    }
                    appendLine("Target SDK W^X note: Android API 29+ forbids executing downloaded binaries from app_data_file (filesDir). Only Bionic PIE executables in nativeLibraryDir (jniLibs) are executable under SELinux W^X.")
                    appendLine("Action: Open Toolchains tab to inspect toolchain compatibility or supply an Android Bionic PIE build in jniLibs / custom toolchain path.")
                }
                emit(msg)
                diagnostics.add(
                    DiagnosticItem(
                        file = project.activeFileRelativePath,
                        line = 1,
                        column = 1,
                        severity = DiagnosticSeverity.ERROR,
                        message = "Missing local compiler binary '$requiredCompilerBin'",
                    )
                )
                return@withContext recordAndReturn(
                    project, board, buildSystem, false, 127, startMs, console.toString(),
                    diagnostics, artifacts, preprocessedPath, "MISSING_TOOLCHAIN",
                )
            }

            // Probe binary via native ELF/execve check first
            val elfInfo = NativeBridge.inspectElf(compilerExec.absolutePath)
            val probe = NativeBridge.probeAndRun(
                compilerExec.absolutePath,
                listOf("--version"),
                buildOutDir.absolutePath,
            )
            if (!probe.execveSucceeded || (elfInfo.validElf && !elfInfo.isBionicCompatible)) {
                emit("[ERROR] Compiler binary at ${compilerExec.absolutePath} is not compatible or blocked on Android.")
                if (elfInfo.summary.isNotBlank()) emit("[ELF] ${elfInfo.summary}")
                if (probe.errorReason.isNotBlank()) emit(probe.errorReason)
                if (board.family == PlatformFamily.ESP32) {
                    val sdkDirCheck = boardRepository.findEsp32SdkDir(board)
                    emit("Board package installed: ${platformTxtFile != null}")
                    emit("Target SDK libs (${board.mcu}-libs) installed: ${sdkDirCheck != null}")
                }
                diagnostics.add(
                    DiagnosticItem(
                        file = project.activeFileRelativePath,
                        line = 1,
                        column = 1,
                        severity = DiagnosticSeverity.ERROR,
                        message = probe.errorReason.ifBlank { "Incompatible ELF / ABI: ${elfInfo.summary}" },
                    )
                )
                return@withContext recordAndReturn(
                    project, board, buildSystem, false, probe.exitCode, startMs, console.toString(),
                    diagnostics, artifacts, preprocessedPath, "EXECVE_BLOCKED",
                )
            }
            emit("[TOOLCHAIN] ${compilerExec.name}: ${probe.output.lineSequence().firstOrNull().orEmpty()}")

            // Step 6: Execute real compilation according to build system
            if (buildSystem == ProjectBuildSystem.PICO_SDK_CMAKE || buildSystem == ProjectBuildSystem.ESP_IDF_CMAKE) {
                val cmakeExec = toolchainManager.resolveExecutable("cmake", customToolchainDir)
                val ninjaExec = toolchainManager.resolveExecutable("ninja", customToolchainDir)
                if (cmakeExec == null) {
                    emit("[ERROR] CMake binary not found for ${buildSystem.label}.")
                    return@withContext recordAndReturn(
                        project, board, buildSystem, false, 127, startMs, console.toString(),
                        diagnostics, artifacts, preprocessedPath, "MISSING_CMAKE",
                    )
                }
                val cmakeArgs = mutableListOf(
                    cmakeExec.absolutePath,
                    "-S", projectRoot.absolutePath,
                    "-B", buildOutDir.absolutePath,
                )
                if (ninjaExec != null) {
                    cmakeArgs.addAll(listOf("-G", "Ninja", "-DCMAKE_MAKE_PROGRAM=${ninjaExec.absolutePath}"))
                }
                val cfgCode = runProcessStreaming(cmakeArgs, projectRoot, ::emit)
                if (cfgCode != 0) {
                    parseGccDiagnostics(console.toString(), diagnostics)
                    return@withContext recordAndReturn(
                        project, board, buildSystem, false, cfgCode, startMs, console.toString(),
                        diagnostics, artifacts, preprocessedPath, "CMAKE_CONFIGURE_FAILED",
                    )
                }
                val buildCode = runProcessStreaming(
                    listOf(cmakeExec.absolutePath, "--build", buildOutDir.absolutePath),
                    projectRoot,
                    ::emit,
                )
                parseGccDiagnostics(console.toString(), diagnostics)
                if (buildCode != 0) {
                    return@withContext recordAndReturn(
                        project, board, buildSystem, false, buildCode, startMs, console.toString(),
                        diagnostics, artifacts, preprocessedPath, "BUILD_FAILED",
                    )
                }
                collectProducedArtifacts(buildOutDir, board, artifacts)
            } else if (board.family == PlatformFamily.ESP32) {
                val espOk = compileEsp32ArduinoProject(
                    project = project,
                    board = board,
                    projectRoot = projectRoot,
                    buildOutDir = buildOutDir,
                    objDir = objDir,
                    preprocessedPath = preprocessedPath,
                    cFiles = cFiles,
                    cppFiles = cppFiles,
                    libIncludeDirs = libIncludeDirs,
                    matchedLibRoots = matchedLibRoots.toList(),
                    coreDir = coreDir,
                    variantDir = variantDir,
                    platformTxtFile = platformTxtFile,
                    compilerExec = compilerExec,
                    customToolchainDir = customToolchainDir,
                    diagnostics = diagnostics,
                    artifacts = artifacts,
                    console = console,
                    emit = ::emit,
                )
                if (!espOk) {
                    val failCat = if (diagnostics.any { it.message.contains("link", true) }) "LINK_ERROR" else "COMPILE_ERROR"
                    return@withContext recordAndReturn(
                        project, board, buildSystem, false, 1, startMs, console.toString(),
                        diagnostics, artifacts, preprocessedPath, failCat,
                    )
                }
            } else {
                // Arduino / C++ direct compilation via resolved GCC toolchain
                val cCompiler = resolveSiblingOrTool(compilerExec, "g++", "gcc", customToolchainDir) ?: compilerExec
                val objcopyExec = resolveSiblingOrTool(compilerExec, "g++", "objcopy", customToolchainDir)

                val commonFlags = buildList {
                    if (board.family == PlatformFamily.ARDUINO_AVR) {
                        add("-mmcu=$avrMcu")
                        add("-DF_CPU=${avrProp("build.f_cpu", "${board.cpuFreqMhz}000000L")}")
                        add("-DARDUINO=10819")
                        add("-DARDUINO_${avrProp("build.board", board.buildBoard)}")
                        add("-DARDUINO_ARCH_AVR")
                        add("-g")
                        // No -flto on Android: LTO needs liblto_plugin.so / lto-wrapper / lto1 located relative to
                        // the real (nativeLibraryDir) binary path, which breaks through our symlinks
                        // ("avr-gcc-ar: Cannot find plugin 'liblto_plugin.so'"). Plain objects + plain ar work.
                        // Menu-dependent defines from boards.txt, with {build.x} placeholders expanded.
                        val extra = Regex("""\{([^}]+)\}""").replace(avrProp("build.extra_flags", "")) { m ->
                            avrProp(m.groupValues[1], "")
                        }
                        addAll(extra.split(Regex("\\s+")).filter { it.isNotBlank() })
                        add("-Os")
                        add("-ffunction-sections")
                        add("-fdata-sections")
                    } else {
                        add("-DF_CPU=${board.cpuFreqMhz}000000L")
                        add("-DARDUINO=10819")
                        add("-DARDUINO_${board.buildBoard}")
                        add("-Os")
                    }
                    add("-I${projectRoot.absolutePath}")
                    if (coreDir != null && coreDir.isDirectory) add("-I${coreDir.absolutePath}")
                    if (variantDir != null && variantDir.isDirectory) add("-I${variantDir.absolutePath}")
                    libIncludeDirs.forEach { add("-I${it.absolutePath}") }
                    if (project.customBuildFlags.isNotBlank()) {
                        addAll(project.customBuildFlags.split(Regex("\\s+")).filter { it.isNotBlank() })
                    }
                    val extraFlags = platformProps["compiler.cpp.flags"]
                    if (!extraFlags.isNullOrBlank()) {
                        emit("[FLAGS] platform.txt compiler.cpp.flags detected")
                    }
                }

                val objectFiles = mutableListOf<File>()
                val libSources = collectLibrarySourceFiles(matchedLibRoots)
                val sourcesToCompile = buildList {
                    if (preprocessedPath != null) add(File(preprocessedPath))
                    addAll(cppFiles)
                    addAll(cFiles)
                    addAll(libSources)
                }.toMutableList()
                // AVR needs the board core (main, digitalWrite, Serial, ...) and variant sources too.
                val coreSources = mutableSetOf<File>()
                if (board.family == PlatformFamily.ARDUINO_AVR) {
                    fun sourcesIn(dir: File?) = dir?.walkTopDown()
                        ?.filter { it.isFile && it.extension in setOf("c", "cpp", "S") }?.toList().orEmpty()
                    coreSources.addAll(sourcesIn(coreDir))
                    sourcesToCompile.addAll(coreSources)
                    sourcesToCompile.addAll(sourcesIn(variantDir))
                }
                val coreObjects = mutableListOf<File>()

                for ((srcIdx, src) in sourcesToCompile.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    val objFile = File(objDir, "${srcIdx}_${src.name}.o")
                    val isC = src.extension.equals("c", true)
                    val isAsm = src.extension == "S"
                    val cc = if (isC || isAsm) cCompiler else compilerExec
                    val cmd = buildList {
                        add(cc.absolutePath)
                        add("-c")
                        if (!isAsm) add(if (isC) "-std=gnu11" else "-std=gnu++17")
                        addAll(commonFlags)
                        if (board.family == PlatformFamily.ARDUINO_AVR && !isAsm) {
                            if (isC) {
                                // Older Arduino C code that GCC 14 would otherwise reject.
                                add("-Wno-error=implicit-function-declaration")
                                add("-Wno-error=int-conversion")
                                add("-Wno-error=incompatible-pointer-types")
                            } else {
                                add("-fpermissive")
                                add("-fno-exceptions")
                                add("-fno-threadsafe-statics")
                                add("-Wno-error=narrowing")
                            }
                        }
                        add(src.absolutePath)
                        add("-o")
                        add(objFile.absolutePath)
                    }
                    emit("[CC] ${cc.name} ${src.name}")
                    val rc = runProcessStreaming(cmd, projectRoot, ::emit)
                    if (rc != 0) {
                        parseGccDiagnostics(console.toString(), diagnostics)
                        return@withContext recordAndReturn(
                            project, board, buildSystem, false, rc, startMs, console.toString(),
                            diagnostics, artifacts, preprocessedPath, "COMPILE_ERROR",
                        )
                    }
                    if (src in coreSources) coreObjects.add(objFile) else objectFiles.add(objFile)
                }

                if (coreObjects.isNotEmpty()) {
                    // Plain binutils ar (avr-ar), same reasoning as the ESP32 path: gcc-ar needs the LTO plugin.
                    val ar = resolveSiblingOrTool(compilerExec, "g++", "ar", customToolchainDir)
                        // Bundled toolchain also ships the target-dir binutils: <root>/avr/bin/ar
                        ?: compilerExec.parentFile?.parentFile?.let { File(it, "avr/bin/ar") }?.takeIf { it.isFile }
                        ?: resolveSiblingOrTool(compilerExec, "g++", "gcc-ar", customToolchainDir)
                    emit("[AR] using ${ar?.name ?: "none"}")
                    val coreArchive = File(buildOutDir, "core.a")
                    val arRc = if (ar == null) 127 else runProcessStreaming(
                        listOf(ar.absolutePath, "rcs", coreArchive.absolutePath) + coreObjects.map { it.absolutePath },
                        projectRoot, ::emit,
                    )
                    if (arRc != 0) {
                        return@withContext recordAndReturn(
                            project, board, buildSystem, false, arRc, startMs, console.toString(),
                            diagnostics, artifacts, preprocessedPath, "LINK_ERROR",
                        )
                    }
                    objectFiles.add(coreArchive)
                }

                // Link ELF
                val elfFile = File(buildOutDir, "${project.name}.elf")
                val linkCmd = buildList {
                    add(cCompiler.absolutePath)
                    if (board.family == PlatformFamily.ARDUINO_AVR) {
                        addAll(listOf("-mmcu=$avrMcu", "-Os", "-g"))
                        // ld locates its default script (ldscripts/<arch>.xn) relative to its real path; ours is a
                        // symlink into nativeLibraryDir, so it looks in the wrong place and -L dirs are not searched for
                        // the default script. Pass the script explicitly. <arch> is the multilib dir for this MCU.
                        val avrLibDir = cCompiler.parentFile?.parentFile?.let { File(it, "avr/lib") }
                        val ldScriptsDir = avrLibDir?.let { File(it, "ldscripts") }
                        if (ldScriptsDir != null && ldScriptsDir.isDirectory) {
                            val mlOut = StringBuilder()
                            runProcessStreaming(
                                listOf(cCompiler.absolutePath, "-mmcu=$avrMcu", "-print-multi-directory"), projectRoot,
                            ) { mlOut.appendLine(it) }
                            val arch = mlOut.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
                                ?.substringBefore('/')?.takeIf { it != "." }
                            val script = arch?.let { File(ldScriptsDir, "$it.xn") }
                            if (script != null && script.isFile) {
                                add("-Wl,-T,${script.absolutePath}")
                                emit("[LD] linker script ${script.name}")
                            } else {
                                add("-Wl,-L${avrLibDir?.absolutePath}")
                                emit("[WARN] no ldscripts/${arch ?: "<arch>"}.xn in ${ldScriptsDir.absolutePath}; found: ${ldScriptsDir.list()?.sorted()?.take(12)}")
                            }
                        } else {
                            emit("[WARN] avr/lib/ldscripts not found in the bundled toolchain (${avrLibDir?.absolutePath})")
                        }
                    }
                    add("-Wl,--gc-sections")
                    add("-o")
                    add(elfFile.absolutePath)
                    objectFiles.forEach { add(it.absolutePath) }
                    add("-lm")
                }
                emit("[LD] Linking ${elfFile.name}")
                val linkRc = runProcessStreaming(linkCmd, projectRoot, ::emit)
                if (linkRc != 0) {
                    parseGccDiagnostics(console.toString(), diagnostics)
                    return@withContext recordAndReturn(
                        project, board, buildSystem, false, linkRc, startMs, console.toString(),
                        diagnostics, artifacts, preprocessedPath, "LINK_ERROR",
                    )
                }

                // Generate HEX / BIN / UF2 via objcopy + native C++ UF2 generator
                if (objcopyExec != null && elfFile.exists()) {
                    if (board.family == PlatformFamily.ARDUINO_AVR) {
                        val hexFile = File(buildOutDir, "${project.name}.hex")
                        val ocRc = runProcessStreaming(
                            listOf(objcopyExec.absolutePath, "-O", "ihex", "-R", ".eeprom", elfFile.absolutePath, hexFile.absolutePath),
                            projectRoot,
                            ::emit,
                        )
                        if (ocRc == 0 && hexFile.exists()) {
                            val inspect = NativeBridge.inspectIntelHex(hexFile.readText())
                            artifacts.add(
                                BuildArtifact(
                                    fileName = hexFile.name,
                                    absolutePath = hexFile.absolutePath,
                                    format = "IHEX",
                                    sizeBytes = hexFile.length(),
                                    isValid = inspect.valid,
                                    summary = if (inspect.valid) "Flash payload: ${inspect.dataBytes} bytes (${board.flashKb} KB max)" else inspect.errorMessage,
                                )
                            )
                        }
                    } else {
                        val binFile = File(buildOutDir, "${project.name}.bin")
                        val ocRc = runProcessStreaming(
                            listOf(objcopyExec.absolutePath, "-O", "binary", elfFile.absolutePath, binFile.absolutePath),
                            projectRoot,
                            ::emit,
                        )
                        if (ocRc == 0 && binFile.exists()) {
                            artifacts.add(
                                BuildArtifact(
                                    fileName = binFile.name,
                                    absolutePath = binFile.absolutePath,
                                    format = "BIN",
                                    sizeBytes = binFile.length(),
                                    isValid = binFile.length() > 0,
                                    summary = "Raw binary: ${binFile.length()} bytes",
                                )
                            )
                            if (board.uf2FamilyId != 0L) {
                                val uf2Bytes = NativeBridge.buildUf2(binFile.readBytes(), 0x10000000L, board.uf2FamilyId)
                                if (uf2Bytes != null) {
                                    val uf2File = File(buildOutDir, "${project.name}.uf2")
                                    uf2File.writeBytes(uf2Bytes)
                                    val ver = NativeBridge.verifyUf2(uf2Bytes)
                                    artifacts.add(
                                        BuildArtifact(
                                            fileName = uf2File.name,
                                            absolutePath = uf2File.absolutePath,
                                            format = "UF2",
                                            sizeBytes = uf2File.length(),
                                            isValid = ver.valid,
                                            summary = "${ver.blockCount} UF2 blocks (${ver.payloadBytes} bytes)",
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (artifacts.isEmpty()) {
                emit("[ERROR] Build finished without producing flashable firmware artifact (.hex/.bin/.uf2).")
                return@withContext recordAndReturn(
                    project, board, buildSystem, false, 1, startMs, console.toString(),
                    diagnostics, artifacts, preprocessedPath, "NO_ARTIFACT",
                )
            }

            val resolvedId = when {
                buildSystem == ProjectBuildSystem.PICO_SDK_CMAKE || buildSystem == ProjectBuildSystem.ESP_IDF_CMAKE -> "common:cmake-ninja"
                board.family == PlatformFamily.ARDUINO_AVR -> "arduino:avr-gcc"
                board.family == PlatformFamily.ESP32 && (board.mcu.contains("c3", true) || board.mcu.contains("c6", true)) -> "esp32:riscv32-esp-elf-gcc"
                board.family == PlatformFamily.ESP32 -> "esp32:xtensa-esp32-elf-gcc"
                else -> "rp2040:arm-none-eabi-gcc"
            }
            val verifiedDeps = if (board.family == PlatformFamily.ESP32) {
                listOf("esp32:${board.mcu.lowercase()}-libs")
            } else emptyList()
            val primaryArt = artifacts.firstOrNull { it.isValid }
            emit("=== Build Succeeded (${System.currentTimeMillis() - startMs} ms) ===")
            recordAndReturn(
                project, board, buildSystem, true, 0, startMs, console.toString(),
                diagnostics, artifacts, preprocessedPath, null,
                verifiedToolchainId = resolvedId,
                verifiedDependencyIds = verifiedDeps,
                verifiedCompilationSummary = "Verified ${board.mcu} -> ${primaryArt?.fileName.orEmpty()} (${primaryArt?.sizeBytes ?: 0} bytes)",
            )
        } catch (ce: CancellationException) {
            cancelCurrentBuild()
            emit("[CANCELLED] Compilation cancelled by user.")
            throw ce
        } catch (t: Throwable) {
            emit("[ERROR] Unexpected build failure: ${t.message}")
            recordAndReturn(
                project, board, buildSystem, false, -1, startMs, console.toString(),
                diagnostics, artifacts, preprocessedPath, "EXCEPTION",
            )
        }
    }

    @Volatile private var xtensaDynConfigPath: String? = null

    private suspend fun compileStm8(
        project: ProjectEntity,
        board: BoardSpec,
        buildSystem: ProjectBuildSystem,
        projectRoot: File,
        buildOutDir: File,
        startMs: Long,
        console: StringBuilder,
        emit: (String) -> Unit,
    ): BuildResult {
        val sdccRoot = toolchainManager.bundledSdccRoot()
        if (sdccRoot == null) {
            emit("[ERROR] This APK has no SDCC. Run the 'Build SDCC (Android ARM64)' workflow, then rebuild the APK.")
            return recordAndReturn(
                project, board, buildSystem, false, 127, startMs, console.toString(),
                emptyList(), emptyList(), null, "MISSING_TOOLCHAIN",
            )
        }
        emit("[TOOLCHAIN] Bundled SDCC at ${sdccRoot.absolutePath}")
        val flags = project.customBuildFlags.split(Regex("\\s+")).filter { it.isNotBlank() }
        val outcome = Stm8SdccBuilder(sdccRoot, File(toolchainManager.appCacheDir(), "sdcc-tmp"))
            .build(project.name, projectRoot, buildOutDir, board, flags, emit)
        if (outcome.success) emit("=== Build Succeeded (${System.currentTimeMillis() - startMs} ms) ===")
        return recordAndReturn(
            project, board, buildSystem, outcome.success, outcome.exitCode, startMs, console.toString(),
            outcome.diagnostics, outcome.artifacts, null, outcome.failureCategory,
            verifiedToolchainId = if (outcome.success) "stm8:sdcc" else null,
            verifiedCompilationSummary = if (outcome.success) outcome.summary else null,
        )
    }

    private suspend fun compileCh32v(
        project: ProjectEntity,
        board: BoardSpec,
        buildSystem: ProjectBuildSystem,
        projectRoot: File,
        buildOutDir: File,
        startMs: Long,
        console: StringBuilder,
        emit: (String) -> Unit,
    ): BuildResult {
        val root = toolchainManager.bundledRiscvRoot()
        if (root == null) {
            emit("[ERROR] This APK has no RISC-V compiler. Run the 'Build RISC-V (CH32V) Android toolchain' workflow, then rebuild the APK.")
            return recordAndReturn(
                project, board, buildSystem, false, 127, startMs, console.toString(),
                emptyList(), emptyList(), null, "MISSING_TOOLCHAIN",
            )
        }
        emit("[TOOLCHAIN] Bundled RISC-V GCC at ${root.absolutePath}")
        val flags = project.customBuildFlags.split(Regex("\\s+")).filter { it.isNotBlank() }
        val outcome = Ch32vBuilder(root, File(toolchainManager.appCacheDir(), "riscv-tmp"))
            .build(project.name, projectRoot, buildOutDir, board, flags, emit)
        if (outcome.success) emit("=== Build Succeeded (${System.currentTimeMillis() - startMs} ms) ===")
        return recordAndReturn(
            project, board, buildSystem, outcome.success, outcome.exitCode, startMs, console.toString(),
            outcome.diagnostics, outcome.artifacts, null, outcome.failureCategory,
            verifiedToolchainId = if (outcome.success) "ch32v:riscv-gcc" else null,
            verifiedCompilationSummary = if (outcome.success) outcome.summary else null,
        )
    }

    private fun runProcessStreaming(
        command: List<String>,
        workDir: File,
        onLine: (String) -> Unit,
    ): Int {
        val pb = ProcessBuilder(command)
            .directory(workDir)
            .redirectErrorStream(true)
        command.firstOrNull()?.let { exe ->
            val binDir = File(exe).parentFile
            if (binDir?.parentFile?.name in setOf("xtensa-bundled", "avr-bundled")) {
                pb.environment()["GCC_EXEC_PREFIX"] = "${binDir?.parent}/lib/gcc/"
                command.firstOrNull { it.startsWith("-mdynconfig=") }?.let {
                    pb.environment()["XTENSA_GNU_CONFIG"] = it.substringAfter("=")
                }
            }
            xtensaDynConfigPath?.let { path ->
                if (command.any { it.startsWith("-mdynconfig=") }) pb.environment()["XTENSA_GNU_CONFIG"] = path
            }
            if (binDir != null) {
                val rootDir = binDir.parentFile ?: binDir
                val libDirs = buildList {
                    add(binDir.absolutePath)
                    File(rootDir, "lib").takeIf { it.isDirectory }?.let { add(it.absolutePath) }
                    pb.environment()["LD_LIBRARY_PATH"]?.takeIf { it.isNotBlank() }?.let { add(it) }
                }
                pb.environment()["LD_LIBRARY_PATH"] = libDirs.joinToString(":")

                val compilerPaths = buildList {
                    add(binDir.absolutePath)
                    File(rootDir, "libexec").takeIf { it.isDirectory }?.walkTopDown()?.maxDepth(4)
                        ?.filter { it.isDirectory }?.forEach { add(it.absolutePath) }
                    pb.environment()["COMPILER_PATH"]?.takeIf { it.isNotBlank() }?.let { add(it) }
                }
                pb.environment()["COMPILER_PATH"] = compilerPaths.distinct().joinToString(":")
            }
        }
        val proc = pb.start()
        activeProcess.set(proc)
        BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
            var line: String? = reader.readLine()
            while (line != null) {
                onLine(line)
                line = reader.readLine()
            }
        }
        val code = proc.waitFor()
        activeProcess.compareAndSet(proc, null)
        return code
    }

    private fun parseGccDiagnostics(output: String, target: MutableList<DiagnosticItem>) {
        val regex = Regex("""^(.+?):(\d+):(?:(\d+):)?\s*(error|fatal error|warning|note):\s*(.+)$""")
        output.lineSequence().forEach { line ->
            val m = regex.matchEntire(line.trim())
            if (m != null) {
                val file = m.groupValues[1].substringAfterLast('/')
                val lineNum = m.groupValues[2].toIntOrNull() ?: 1
                val colNum = m.groupValues[3].toIntOrNull() ?: 1
                val sev = when {
                    m.groupValues[4].contains("error", true) -> DiagnosticSeverity.ERROR
                    m.groupValues[4].contains("warning", true) -> DiagnosticSeverity.WARNING
                    else -> DiagnosticSeverity.NOTE
                }
                target.add(DiagnosticItem(file, lineNum, colNum, sev, m.groupValues[5]))
            }
        }
    }

    private fun collectProducedArtifacts(buildDir: File, board: BoardSpec, out: MutableList<BuildArtifact>) {
        buildDir.walkTopDown().filter { it.isFile }.forEach { f ->
            when (f.extension.lowercase()) {
                "uf2" -> {
                    val v = NativeBridge.verifyUf2(f.readBytes())
                    out.add(BuildArtifact(f.name, f.absolutePath, "UF2", f.length(), v.valid, "${v.blockCount} blocks"))
                }
                "hex" -> {
                    val v = NativeBridge.inspectIntelHex(f.readText())
                    out.add(BuildArtifact(f.name, f.absolutePath, "IHEX", f.length(), v.valid, "${v.dataBytes} bytes"))
                }
                "bin" -> {
                    out.add(BuildArtifact(f.name, f.absolutePath, "BIN", f.length(), f.length() > 0, "${f.length()} bytes (${board.mcu})"))
                }
            }
        }
    }

    private suspend fun recordAndReturn(
        project: ProjectEntity,
        board: BoardSpec,
        buildSystem: ProjectBuildSystem,
        success: Boolean,
        exitCode: Int,
        startMs: Long,
        console: String,
        diagnostics: List<DiagnosticItem>,
        artifacts: List<BuildArtifact>,
        preprocessedCppPath: String?,
        failureCategory: String?,
        verifiedToolchainId: String? = null,
        verifiedDependencyIds: List<String> = emptyList(),
        verifiedCompilationSummary: String? = null,
    ): BuildResult {
        val duration = System.currentTimeMillis() - startMs
        buildRecordDao.insert(
            BuildRecordEntity(
                projectId = project.id,
                boardId = board.id,
                success = success,
                durationMs = duration,
                artifactPath = artifacts.firstOrNull()?.absolutePath,
                summary = if (success) "Built ${artifacts.firstOrNull()?.fileName.orEmpty()}" else (failureCategory ?: "Failed ($exitCode)"),
            )
        )
        return BuildResult(
            success = success,
            exitCode = exitCode,
            durationMs = duration,
            boardName = board.name,
            buildSystem = buildSystem,
            consoleOutput = console,
            diagnostics = diagnostics,
            artifacts = artifacts,
            preprocessedCppPath = preprocessedCppPath,
            failureCategory = failureCategory,
            verifiedToolchainId = verifiedToolchainId,
            verifiedDependencyIds = verifiedDependencyIds,
            verifiedCompilationSummary = verifiedCompilationSummary,
        )
    }

    private suspend fun compileEsp32ArduinoProject(
        project: ProjectEntity,
        board: BoardSpec,
        projectRoot: File,
        buildOutDir: File,
        objDir: File,
        preprocessedPath: String?,
        cFiles: List<File>,
        cppFiles: List<File>,
        libIncludeDirs: List<File>,
        matchedLibRoots: List<File>,
        coreDir: File?,
        variantDir: File?,
        platformTxtFile: File?,
        compilerExec: File,
        customToolchainDir: String,
        diagnostics: MutableList<DiagnosticItem>,
        artifacts: MutableList<BuildArtifact>,
        console: StringBuilder,
        emit: (String) -> Unit,
    ): Boolean {
        val mcu = board.mcu.lowercase()
        val sdkDir = boardRepository.findEsp32SdkDir(board)
            ?: boardRepository.ensureEsp32ChipLibsInstalled(board, emit)
        if (sdkDir == null || !File(sdkDir, "flags/defines").isFile) {
            emit("[ERROR] Missing ESP32 SDK libraries (${mcu}-libs) containing flags/defines, lib/, and ld/.")
            emit("[ACTION] Open Boards Manager and install/update 'esp32 by Espressif Systems' while online.")
            diagnostics.add(
                DiagnosticItem(
                    file = project.activeFileRelativePath,
                    line = 1,
                    column = 1,
                    severity = DiagnosticSeverity.ERROR,
                    message = "Missing ESP32 SDK libraries ($mcu-libs)",
                )
            )
            return false
        }
        emit("[SDK] Using ESP-IDF Arduino libs: ${sdkDir.absolutePath}")

        if (coreDir == null || !coreDir.isDirectory) {
            emit("[ERROR] Missing ESP32 Arduino core directory (${board.buildCore}). Install 'esp32 by Espressif Systems' first.")
            diagnostics.add(
                DiagnosticItem(
                    file = project.activeFileRelativePath,
                    line = 1,
                    column = 1,
                    severity = DiagnosticSeverity.ERROR,
                    message = "Missing ESP32 Arduino core files",
                )
            )
            return false
        }

        // Parse board key settings from boards.txt if installed
        val rawBoardsKv = platformTxtFile?.parentFile?.let { platDir ->
            File(platDir, "boards.txt").takeIf { it.isFile }?.let { BoardsTxtParser.parseKeyValueFile(it.readText()) }
        }.orEmpty()
        val boardKey = board.id.substringAfterLast(':')
        // Apply the board options (PSRAM, flash size, partition scheme, CPU frequency, ...) chosen for this project.
        val savedBoardOptions = BoardOptionsStore.load(File(project.rootPath), board.id)
        // Until the user saves options, keep the plain boards.txt defaults (previous behaviour).
        val boardsKv = if (savedBoardOptions.isEmpty()) rawBoardsKv else BoardOptions.effectiveKv(rawBoardsKv, boardKey, savedBoardOptions)
        if (savedBoardOptions.isNotEmpty()) {
            emit("[OPTIONS] " + savedBoardOptions.entries.joinToString(", ") { "${it.key}=${it.value}" })
        }
        val flashMode = boardsKv["$boardKey.build.flash_mode"] ?: "dio"
        val flashFreq = boardsKv["$boardKey.build.flash_freq"] ?: "80m"
        val flashSize = boardsKv["$boardKey.build.flash_size"] ?: "${(board.flashKb / 1024).coerceAtLeast(4)}MB"
        val boardBootMode = boardsKv["$boardKey.build.boot"] ?: "qio"
        val boardBootFreq = boardsKv["$boardKey.build.boot_freq"] ?: flashFreq
        // BOOTLOADER-HEADER-DIO  (fix for: ESP32 uploads fine but never boots)
        //
        // SYMPTOM  Serial monitor right after upload showed
        //            "mode:QIO, clock div:1" / "load:0x3fff0030,len:4980" / "load:0xb2081c26,len:-1599994334"
        //          followed by endless "rst:0x10 (RTCWDT_RTC_RESET)" loops. The build log also showed
        //          "flash=dio/80m/4MB" while Board options said QIO, which looked like the option was ignored.
        //
        // CAUSE    Two different things are called "flash mode":
        //            1) the bootloader ELF that is linked in  -> bootloader_<boot>_<boot_freq>.elf (qio for the QIO menu entry)
        //            2) the flash mode written in the IMAGE HEADER of bootloader.bin / app.bin -> build.flash_mode
        //          boards.txt deliberately sets  <board>.menu.FlashMode.qio.build.flash_mode=dio  and  ...build.boot=qio.
        //          So "flash=dio" in the log is CORRECT; QIO is selected through the bootloader ELF.
        //          The ROM reads the 2nd-stage bootloader using the mode in that bootloader's header. The old code
        //          wrote the bootloader header from bootMode (= "qio"), so the ROM used QIO before the bootloader had
        //          a chance to enable Quad mode. Flash chips whose Quad-Enable bit is not already set return garbage in
        //          QIO, hence the corrupt segment length and the reset loop. (Our uploader writes the files as-is; the
        //          Arduino IDE never hits this because esptool patches the header to build.flash_mode at write time.)
        //
        // FIX      Keep the bootloader ELF from bootMode/bootFreq (QIO build, the bootloader/app still run QIO), but
        //          write the bootloader image HEADER with flashModeCode / flashFreqCode (DIO + flash_freq for the QIO
        //          entry), same as esptool/Arduino. Expected serial output afterwards: "mode:DIO, clock div:1".
        //          The old "safeBoot" override (force DIO@40MHz when no options were saved) was only a workaround
        //          for this and has been removed.
        //
        // DO NOT write the bootloader header from bootMode/bootFreq again. CI (build-apk.yml guard step) and
        // BootloaderHeaderRegressionTest fail if the espFlash*Code helpers are fed bootMode/bootFreq again.
        val bootMode = boardBootMode
        val bootFreq = boardBootFreq
        val psramType = boardsKv["$boardKey.build.psram_type"] ?: "qspi"
        val requestedMemoryType = "${boardBootMode}_${psramType}"
        val memoryType = if (File(sdkDir, requestedMemoryType).isDirectory) {
            requestedMemoryType
        } else {
            sdkDir.listFiles()?.firstOrNull {
                it.isDirectory && File(it, "sections.ld").isFile
            }?.name ?: "qio_qspi"
        }
        val partitionsName = boardsKv["$boardKey.build.partitions"] ?: "default"
        val usbMode = boardsKv["$boardKey.build.usb_mode"] ?: if (mcu == "esp32s3" || mcu == "esp32c3" || mcu == "esp32c6") "1" else "0"
        val cdcOnBoot = boardsKv["$boardKey.build.cdc_on_boot"] ?: "0"
        val mscOnBoot = boardsKv["$boardKey.build.msc_on_boot"] ?: "0"
        val dfuOnBoot = boardsKv["$boardKey.build.dfu_on_boot"] ?: "0"
        emit("[ESP32] Config: mcu=$mcu memType=$memoryType image-header=$flashMode/$flashFreq/$flashSize bootloader=${bootMode}_${bootFreq} partitions=$partitionsName")

        // Prebuild artifacts: sdkconfig, link_libs.txt, build.opt, file_opts, partitions.bin, bootloader.bin, boot_app0.bin
        val buildOpt = File(buildOutDir, "build.opt").apply { writeText("") }
        val fileOpts = File(buildOutDir, "file_opts").apply { writeText("") }
        File(sdkDir, "sdkconfig").takeIf { it.isFile }?.copyTo(File(buildOutDir, "sdkconfig"), overwrite = true)

        val ldLibsSrc = File(sdkDir, "flags/ld_libs")
        val linkLibsTxt = File(buildOutDir, "link_libs.txt")
        if (ldLibsSrc.isFile) {
            val matterLib = File(sdkDir, "lib/libbt.matter.a")
            val usesMatter = matchedLibRoots.any { it.name.equals("Matter", ignoreCase = true) } && matterLib.isFile
            val content = ldLibsSrc.readText()
            linkLibsTxt.writeText(
                if (usesMatter) content.replace(Regex("""(^| )-lbt( |$)"""), "$1-lbt.matter$2") else content
            )
        } else {
            linkLibsTxt.writeText("")
        }

        val chipId = espChipIdForMcu(mcu)
        val flashModeCode = espFlashModeCode(flashMode)
        val flashSizeCode = espFlashSizeCode(flashSize)
        val flashFreqCode = espFlashFreqCode(flashFreq)

        // Generate partitions.bin natively (no Python required)
        val partitionsCsv = File(projectRoot, "partitions.csv").takeIf { it.isFile }
            ?: boardRepository.findEsp32PartitionCsv(board, partitionsName)
        if (partitionsCsv != null && partitionsCsv.isFile) {
            val outCsvCopy = File(buildOutDir, "partitions.csv")
            partitionsCsv.copyTo(outCsvCopy, overwrite = true)
            val partBinBytes = Esp32PartitionBuilder.buildBinaryFromCsv(partitionsCsv.readText())
            val partBinFile = File(buildOutDir, "${project.name}.partitions.bin")
            partBinFile.writeBytes(partBinBytes)
            emit("[PART] Built ${partBinFile.name} (${partBinBytes.size} bytes) from ${partitionsCsv.name}")
            artifacts.add(
                BuildArtifact(
                    fileName = partBinFile.name,
                    absolutePath = partBinFile.absolutePath,
                    format = "PARTITIONS",
                    sizeBytes = partBinFile.length(),
                    isValid = partBinBytes.size == 3072,
                    summary = "ESP32 partition table (${partitionsCsv.name}, 3072B + MD5)",
                )
            )
        }

        // Generate bootloader.bin natively from bootloader_*.elf if present
        val customBootBin = File(projectRoot, "bootloader.bin").takeIf { it.isFile }
            ?: variantDir?.let { File(it, "bootloader.bin").takeIf { f -> f.isFile } }
        val outBootBin = File(buildOutDir, "${project.name}.bootloader.bin")
        if (customBootBin != null) {
            customBootBin.copyTo(outBootBin, overwrite = true)
            emit("[BOOT] Copied custom bootloader.bin (${outBootBin.length()} bytes)")
        } else {
            val bootElf = File(sdkDir, "bin/bootloader_${bootMode}_${bootFreq}.elf").takeIf { it.isFile }
                ?: File(sdkDir, "bin/bootloader_dio_80m.elf").takeIf { it.isFile }
            if (bootElf != null) {
                val bootRes = NativeBridge.buildEspImageFromElf(
                    elfPath = bootElf.absolutePath,
                    outBinPath = outBootBin.absolutePath,
                    chipId = chipId,
                    // Header written like esptool does at upload time (DIO for the QIO menu entry), NOT the ELF's QIO.
                    flashMode = flashModeCode,
                    flashSizeCode = flashSizeCode,
                    flashFreqCode = flashFreqCode,
                    elfSha256Offset = -1,
                )
                if (bootRes.valid) {
                    emit("[BOOT] Built ${outBootBin.name} (${bootRes.imageSizeBytes} bytes) from ${bootElf.name}")
                }
            }
        }
        if (outBootBin.isFile && outBootBin.length() > 0) {
            artifacts.add(
                BuildArtifact(
                    fileName = outBootBin.name,
                    absolutePath = outBootBin.absolutePath,
                    format = "BOOTLOADER",
                    sizeBytes = outBootBin.length(),
                    isValid = true,
                    summary = "ESP32 2nd-stage bootloader (${outBootBin.length()} bytes)",
                )
            )
        }

        boardRepository.findEsp32BootApp0(board)?.let { bootApp0 ->
            val dest = File(buildOutDir, "boot_app0.bin")
            bootApp0.copyTo(dest, overwrite = true)
            emit("[PART] Copied boot_app0.bin (${dest.length()} bytes)")
        }

        // Resolve sibling compiler tools
        val cCompiler = resolveSiblingOrTool(compilerExec, "g++", "gcc", customToolchainDir) ?: compilerExec
        // Prefer plain binutils `ar`: nothing here uses LTO, and `gcc-ar` needs liblto_plugin.so located
        // relative to its own (symlinked, nativeLibraryDir-resolved) path, which fails on Android
        // ("Cannot load plugin 'liblto_plugin.so'"). Fall back to gcc-ar only if `ar` is missing.
        val arTool = resolveSiblingOrTool(compilerExec, "g++", "ar", customToolchainDir)
            ?: resolveSiblingOrTool(compilerExec, "g++", "gcc-ar", customToolchainDir)
        val sizeTool = resolveSiblingOrTool(compilerExec, "g++", "size", customToolchainDir)
        val dynConfigFile = if (compilerExec.name.contains("xtensa-esp-elf", ignoreCase = true)) {
            toolchainManager.resolveDynConfigPlugin(mcu, customToolchainDir, compilerExec.parentFile)
        } else null
        val dynConfigFlag = if (compilerExec.name.contains("xtensa-esp-elf", ignoreCase = true)) {
            // Keep the flag literal ("xtensa_<mcu>.so"): GCC picks the esp32/esp32s2/esp32s3 multilib by matching
            // this exact string, and an absolute path falls back to the big-endian base multilib (link error
            // "compiled for a big endian system and target is little endian"). The real plugin path goes via
            // XTENSA_GNU_CONFIG, which the compiler/linker driver honours before dlopen'ing the name.
            xtensaDynConfigPath = dynConfigFile?.absolutePath
            "-mdynconfig=xtensa_${mcu.lowercase()}.so"
        } else null

        // Preflight: the SDK flag files must match the compiler generation (core 3.x -> GCC 14, core 4.x -> GCC 15).
        run {
            val versionOut = StringBuilder()
            runProcessStreaming(listOf(compilerExec.absolutePath, "--version"), compilerExec.parentFile ?: buildOutDir) { versionOut.appendLine(it) }
            val gccMajor = Regex("""(\d+)\.\d+\.\d+""").find(versionOut.toString())?.groupValues?.get(1)?.toIntOrNull()
            val gcc15Flags = listOf("c_flags", "cpp_flags", "S_flags").mapNotNull { File(sdkDir, "flags/$it").takeIf { f -> f.isFile } }
                .flatMap { f -> listOf("-fzero-init-padding-bits", "-fno-malloc-dce").filter { f.readText().contains(it) } }
                .distinct()
            if (gccMajor != null && gccMajor < 15 && gcc15Flags.isNotEmpty()) {
                emit("[ERROR] SDK libs need GCC 15 (flags: ${gcc15Flags.joinToString()}) but the compiler is GCC $gccMajor.")
                emit("[ACTION] Remove the esp32 core and install esp32 3.x (3.3.4) in Boards Manager, or use a GCC 15 toolchain.")
                diagnostics.add(
                    DiagnosticItem(
                        file = project.activeFileRelativePath,
                        line = 1,
                        column = 1,
                        severity = DiagnosticSeverity.ERROR,
                        message = "ESP32 core/toolchain mismatch: SDK needs GCC 15, compiler is GCC $gccMajor",
                    )
                )
                return false
            }
        }

        val extraBoardDefines = buildList {
            add("-DF_CPU=${boardsKv["$boardKey.build.f_cpu"]?.takeIf { it.isNotBlank() && !it.contains('{') } ?: "${board.cpuFreqMhz}000000L"}")
            add("-DARDUINO=10819")
            add("-DARDUINO_${board.buildBoard}")
            add("-DARDUINO_ARCH_ESP32")
            add("-DARDUINO_BOARD=\"${board.buildBoard}\"")
            add("-DARDUINO_VARIANT=\"${board.buildVariant}\"")
            add("-DARDUINO_PARTITION_$partitionsName")
            add("-DARDUINO_HOST_OS=\"android\"")
            add("-DARDUINO_FQBN=\"esp32:esp32:$boardKey\"")
            add("-DESP32=ESP32")
            add("-DCORE_DEBUG_LEVEL=${boardsKv["$boardKey.build.code_debug"]?.trim()?.takeIf { it.all(Char::isDigit) && it.isNotEmpty() } ?: "0"}")
            // boards.txt stores these as full flags, e.g. "-DARDUINO_RUNNING_CORE=0".
            add(boardsKv["$boardKey.build.loop_core"]?.trim()?.takeIf { it.startsWith("-D") } ?: "-DARDUINO_RUNNING_CORE=1")
            add(boardsKv["$boardKey.build.event_core"]?.trim()?.takeIf { it.startsWith("-D") } ?: "-DARDUINO_EVENT_RUNNING_CORE=1")
            // Extra defines of the selected options, e.g. "-DBOARD_HAS_PSRAM" for PSRAM.
            boardsKv["$boardKey.build.defines"]?.split(Regex("\\s+"))
                ?.filter { it.startsWith("-") && !it.contains('{') }
                ?.forEach { add(it) }
            if (mcu == "esp32s3" || mcu == "esp32s2") {
                add("-DARDUINO_USB_MODE=$usbMode")
                add("-DARDUINO_USB_CDC_ON_BOOT=$cdcOnBoot")
                add("-DARDUINO_USB_MSC_ON_BOOT=$mscOnBoot")
                add("-DARDUINO_USB_DFU_ON_BOOT=$dfuOnBoot")
            } else if (mcu == "esp32c3" || mcu == "esp32c6" || mcu == "esp32h2") {
                add("-DARDUINO_USB_MODE=1")
                add("-DARDUINO_USB_CDC_ON_BOOT=$cdcOnBoot")
            }
            if (project.customBuildFlags.isNotBlank()) {
                addAll(project.customBuildFlags.split(Regex("\\s+")).filter { it.isNotBlank() })
            }
        }

        val commonIncAndSdkFlags = buildList {
            add("@${File(sdkDir, "flags/defines").absolutePath}")
            add("-I${projectRoot.absolutePath}")
            add("-iprefix")
            add("${File(sdkDir, "include").absolutePath}/")
            add("@${File(sdkDir, "flags/includes").absolutePath}")
            val memInc = File(sdkDir, "$memoryType/include")
            if (memInc.isDirectory) add("-I${memInc.absolutePath}")
            add("-I${coreDir.absolutePath}")
            if (variantDir != null && variantDir.isDirectory) add("-I${variantDir.absolutePath}")
            libIncludeDirs.forEach { add("-I${it.absolutePath}") }
            add("@${buildOpt.absolutePath}")
            add("@${fileOpts.absolutePath}")
        }

        suspend fun compileSingleUnit(src: File, outObj: File): Boolean {
            currentCoroutineContext().ensureActive()
            val ext = src.extension.lowercase()
            val isAsm = ext == "s"
            val isC = ext == "c"
            val cc = if (isC || isAsm) cCompiler else compilerExec
            val cmd = buildList {
                add(cc.absolutePath)
                if (dynConfigFlag != null) add(dynConfigFlag)
                add("-MMD")
                add("-c")
                when {
                    isAsm -> {
                        add("-x")
                        add("assembler-with-cpp")
                        File(sdkDir, "flags/S_flags").takeIf { it.isFile }?.let { add("@${it.absolutePath}") }
                    }
                    isC -> {
                        File(sdkDir, "flags/c_flags").takeIf { it.isFile }?.let { add("@${it.absolutePath}") }
                        add("-Werror=return-type")
                    }
                    else -> {
                        File(sdkDir, "flags/cpp_flags").takeIf { it.isFile }?.let { add("@${it.absolutePath}") }
                        add("-Werror=return-type")
                    }
                }
                add("-w")
                add("-Os")
                addAll(extraBoardDefines)
                addAll(commonIncAndSdkFlags)
                add(src.absolutePath)
                add("-o")
                add(outObj.absolutePath)
            }
            val rc = runProcessStreaming(cmd, projectRoot, emit)
            if (rc != 0) {
                parseGccDiagnostics(console.toString(), diagnostics)
                return false
            }
            return true
        }

        // 1. Compile sketch + project sources + resolved library sources
        val sketchAndLibObjs = mutableListOf<File>()
        val libSources = collectLibrarySourceFiles(matchedLibRoots)
        val projectSources = buildList {
            if (preprocessedPath != null) add(File(preprocessedPath))
            addAll(cppFiles)
            addAll(cFiles)
            addAll(libSources)
        }
        emit("[CC] Compiling ${projectSources.size} sketch & library source unit(s)...")
        for ((idx, src) in projectSources.withIndex()) {
            val obj = File(objDir, "sketch_${idx}_${src.name}.o")
            emit("[CC] ${src.name}")
            if (!compileSingleUnit(src, obj)) return false
            sketchAndLibObjs.add(obj)
        }

        // 2. Compile ESP32 Arduino core + variant sources into core.a
        val coreSources = buildList {
            coreDir.walkTopDown().filter {
                it.isFile && it.extension.lowercase() in setOf("c", "cpp", "cxx", "s")
            }.forEach { add(it) }
            variantDir?.takeIf { it.isDirectory }?.walkTopDown()?.filter {
                it.isFile && it.extension.lowercase() in setOf("c", "cpp", "cxx", "s")
            }?.forEach { add(it) }
        }.sortedBy { it.absolutePath }

        val coreObjDir = File(buildOutDir, "core_obj").apply { mkdirs() }
        val coreObjs = mutableListOf<File>()
        val coreArchive = File(buildOutDir, "core.a")

        // The core only changes when the board, its options, the toolchain or the core sources change, so the
        // archive is cached across builds (and across projects that use the same board options).
        val coreCacheRoot = File(storage.rootDir, "core_cache")
        val coreKey = run {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            fun feed(v: String) { md.update(v.toByteArray()); md.update(0) }
            feed(board.id); feed(compilerExec.absolutePath); feed(compilerExec.length().toString())
            feed(compilerExec.lastModified().toString())
            dynConfigFlag?.let { flag ->
                feed(flag)
                File(flag.removePrefix("@")).takeIf { it.isFile }?.let { feed(it.readText()) }
            }
            extraBoardDefines.forEach { feed(it) }
            commonIncAndSdkFlags.forEach { feed(it) }
            for (f in listOf("flags/c_flags", "flags/cpp_flags", "flags/S_flags")) {
                File(sdkDir, f).takeIf { it.isFile }?.let { feed(it.readText()) }
            }
            coreSources.forEach { feed(it.absolutePath); feed(it.length().toString()); feed(it.lastModified().toString()) }
            md.digest().joinToString("") { "%02x".format(it) }.take(24)
        }
        val cachedCore = File(File(coreCacheRoot, coreKey), "core.a")
        val coreFromCache = cachedCore.isFile && cachedCore.length() > 0
        if (coreFromCache) {
            cachedCore.copyTo(coreArchive, overwrite = true)
            cachedCore.parentFile?.setLastModified(System.currentTimeMillis())
            emit("[CORE] Using cached core (${coreSources.size} files, ${cachedCore.length() / 1024} KB) - skipping core compile")
        } else {
            emit("[CORE] Compiling ${coreSources.size} ESP32 core & variant source file(s)...")
            for ((idx, src) in coreSources.withIndex()) {
                val obj = File(coreObjDir, "core_${idx}_${src.name}.o")
                if (!compileSingleUnit(src, obj)) return false
                coreObjs.add(obj)
            }
        }

        if (!coreFromCache && arTool != null && coreObjs.isNotEmpty()) {
            coreArchive.delete()
            emit("[AR] Archiving core.a (${coreObjs.size} objects) using ${arTool.name}...")
            for (batch in coreObjs.chunked(24)) {
                val arCmd = buildList {
                    add(arTool.absolutePath)
                    add("cr")
                    add(coreArchive.absolutePath)
                    batch.forEach { add(it.absolutePath) }
                }
                val arRc = runProcessStreaming(arCmd, buildOutDir, emit)
                if (arRc != 0) {
                    emit("[ERROR] Archiver failed creating core.a (exit=$arRc)")
                    return false
                }
            }
            if (coreArchive.isFile && coreArchive.length() > 0) {
                runCatching {
                    val dest = File(File(coreCacheRoot, coreKey).apply { mkdirs() }, "core.a")
                    coreArchive.copyTo(dest, overwrite = true)
                    coreCacheRoot.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.lastModified() }
                        ?.drop(4)?.forEach { it.deleteRecursively() }
                }
            }
        }

        // The link passes -Wl,--wrap=esp_bt_*mem_release, so every call to those functions is redirected to
        // __wrap_*. If the core/SDK does not provide the wrapper (e.g. it is gated by a config macro) the link
        // fails with "undefined reference to `__wrap_esp_bt_controller_mem_release'". Provide weak no-op
        // fallbacks (ESP_OK == 0); a real strong definition elsewhere still takes precedence.
        run {
            val stubSrc = File(buildOutDir, "ardroid_wrap_stubs.c")
            stubSrc.writeText(
                """
                __attribute__((weak)) int __wrap_esp_bt_controller_mem_release(int mode) { (void)mode; return 0; }
                __attribute__((weak)) int __wrap_esp_bt_mem_release(int mode) { (void)mode; return 0; }
                """.trimIndent() + "\n"
            )
            val stubObj = File(buildOutDir, "ardroid_wrap_stubs.o")
            if (!compileSingleUnit(stubSrc, stubObj)) return false
            sketchAndLibObjs.add(stubObj)
        }

        // 3. Final Link
        val elfFile = File(buildOutDir, "${project.name}.elf")
        val mapFile = File(buildOutDir, "${project.name}.map")
        val linkCmd = buildList {
            add(compilerExec.absolutePath)
            if (dynConfigFlag != null) add(dynConfigFlag)
            add("-Wl,--Map=${mapFile.absolutePath}")
            add("-L${File(sdkDir, "lib").absolutePath}")
            add("-L${File(sdkDir, "ld").absolutePath}")
            add("-L${File(sdkDir, memoryType).absolutePath}")
            add("-Wl,--wrap=esp_panic_handler")
            add("-Wl,--wrap=esp_bt_mem_release")
            add("-Wl,--wrap=esp_bt_controller_mem_release")
            add("-Wl,--wrap=_Z21esp_matter_mem_callocjj")
            add("-Wl,--wrap=_Z22esp_matter_mem_reallocPvj")
            add("-Wl,--wrap=_Z19esp_matter_mem_freePv")
            File(sdkDir, "flags/ld_flags").takeIf { it.isFile }?.let { add("@${it.absolutePath}") }
            File(sdkDir, "flags/ld_scripts").takeIf { it.isFile }?.let { add("@${it.absolutePath}") }
            add("-Wl,--start-group")
            sketchAndLibObjs.forEach { add(it.absolutePath) }
            if (coreArchive.isFile) {
                add(coreArchive.absolutePath)
            } else {
                coreObjs.forEach { add(it.absolutePath) }
            }
            if (linkLibsTxt.isFile && linkLibsTxt.length() > 0) {
                add("@${linkLibsTxt.absolutePath}")
            }
            add("-Wl,--end-group")
            add("-Wl,-EL")
            add("-o")
            add(elfFile.absolutePath)
        }
        emit("[LD] Linking ${elfFile.name} (${compilerExec.name})...")
        val linkRc = runProcessStreaming(linkCmd, buildOutDir, emit)
        if (linkRc != 0 || !elfFile.isFile) {
            parseGccDiagnostics(console.toString(), diagnostics)
            diagnostics.add(
                DiagnosticItem(
                    file = project.activeFileRelativePath,
                    line = 1,
                    column = 1,
                    severity = DiagnosticSeverity.ERROR,
                    message = "ESP32 linker failed with exit code $linkRc",
                )
            )
            return false
        }

        // 4. Size inspection & ELF-to-BIN native ESP image generation
        if (sizeTool != null) {
            runProcessStreaming(listOf(sizeTool.absolutePath, "-A", elfFile.absolutePath), buildOutDir, emit)
        }

        val binFile = File(buildOutDir, "${project.name}.bin")
        val imgRes = NativeBridge.buildEspImageFromElf(
            elfPath = elfFile.absolutePath,
            outBinPath = binFile.absolutePath,
            chipId = chipId,
            flashMode = flashModeCode,
            flashSizeCode = flashSizeCode,
            flashFreqCode = flashFreqCode,
            elfSha256Offset = 0xb0,
        )
        if (!imgRes.valid || !binFile.isFile) {
            emit("[ERROR] Native elf2image failed: ${imgRes.errorMessage}")
            return false
        }

        emit(
            "[IMG] Generated ${binFile.name} (${imgRes.imageSizeBytes} bytes, " +
                "${imgRes.segmentCount} segments, entry=0x${imgRes.entryPoint.toString(16)}, " +
                "flash=${imgRes.flashBytes}B, staticRAM=${imgRes.ramBytes}B)"
        )
        emit("[SIZE] Sketch uses ${imgRes.flashBytes} bytes, global variables use ${imgRes.ramBytes} bytes")
        artifacts.add(
            BuildArtifact(
                fileName = binFile.name,
                absolutePath = binFile.absolutePath,
                format = "BIN",
                sizeBytes = binFile.length(),
                isValid = true,
                summary = "ESP32-$mcu app image (${imgRes.imageSizeBytes}B, ${imgRes.segmentCount} segs, staticRAM=${imgRes.ramBytes}B)",
            )
        )
        artifacts.add(
            BuildArtifact(
                fileName = elfFile.name,
                absolutePath = elfFile.absolutePath,
                format = "ELF",
                sizeBytes = elfFile.length(),
                isValid = true,
                summary = "Linked ELF32 (${elfFile.length()} bytes)",
            )
        )
        return true
    }

    private fun resolveSiblingOrTool(compilerExec: File, fromSuffix: String, toSuffix: String, customToolchainDir: String): File? {
        val siblingName = compilerExec.name.replace(fromSuffix, toSuffix)
        val sibling = File(compilerExec.parentFile, siblingName)
        if (sibling.isFile) return sibling
        return toolchainManager.resolveExecutable(siblingName, customToolchainDir)
    }

    private fun collectLibrarySourceFiles(libRoots: Collection<File>): List<File> {
        val validExts = setOf("c", "cpp", "cxx", "s")
        val result = mutableListOf<File>()
        for (root in libRoots) {
            val srcDir = File(root, "src")
            if (srcDir.isDirectory) {
                srcDir.walkTopDown().filter {
                    it.isFile && it.extension.lowercase() in validExts
                }.forEach { result.add(it) }
            } else {
                // Arduino 1.0 library layout: sources in root and optional utility/
                root.listFiles()?.filter {
                    it.isFile && it.extension.lowercase() in validExts
                }?.forEach { result.add(it) }
                File(root, "utility").takeIf { it.isDirectory }?.walkTopDown()?.filter {
                    it.isFile && it.extension.lowercase() in validExts
                }?.forEach { result.add(it) }
            }
        }
        return result.sortedBy { it.absolutePath }
    }

    private fun espChipIdForMcu(mcu: String): Int = when {
        mcu.contains("s3") -> 0x0009
        mcu.contains("s2") -> 0x0002
        mcu.contains("c3") -> 0x0005
        mcu.contains("c2") -> 0x000C
        mcu.contains("c6") -> 0x000D
        mcu.contains("h2") -> 0x0010
        else -> 0x0000
    }

    private fun espFlashModeCode(mode: String): Int = when (mode.lowercase()) {
        "qio" -> 0
        "qout" -> 1
        "dio" -> 2
        "dout" -> 3
        else -> 2
    }

    private fun espFlashSizeCode(sizeStr: String): Int = when {
        sizeStr.contains("1MB", true) -> 0
        sizeStr.contains("2MB", true) -> 1
        sizeStr.contains("4MB", true) -> 2
        sizeStr.contains("8MB", true) -> 3
        sizeStr.contains("16MB", true) -> 4
        sizeStr.contains("32MB", true) -> 5
        else -> 2
    }

    private fun espFlashFreqCode(freqStr: String): Int = when {
        freqStr.contains("80", true) || freqStr.contains("120", true) -> 0xF
        freqStr.contains("40", true) -> 0
        freqStr.contains("26", true) -> 1
        freqStr.contains("20", true) -> 2
        else -> 0xF
    }
}
