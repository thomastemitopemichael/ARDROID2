package com.example.ardroid.boardmanager

import com.example.ardroid.core.model.BoardPackageInfo
import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.PlatformFamily
import com.example.ardroid.core.model.ToolchainInfo
import com.example.ardroid.storage.ArchiveExtractor
import com.example.ardroid.storage.InstalledPackageDao
import com.example.ardroid.storage.InstalledPackageEntity
import com.example.ardroid.storage.WorkspaceStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

class BoardRepository(
    private val installedPackageDao: InstalledPackageDao,
    private val storage: WorkspaceStorageManager,
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /** Serialises every reload/install/remove so concurrent callers cannot interleave and publish half-built lists. */
    private val stateLock = Mutex()

    val installedPackagesFlow: Flow<List<InstalledPackageEntity>> = installedPackageDao.observeAll()

    private val _packages = MutableStateFlow<List<BoardPackageInfo>>(defaultManifestPackages())
    val packagesFlow: StateFlow<List<BoardPackageInfo>> = _packages.asStateFlow()

    private val _boards = MutableStateFlow<List<BoardSpec>>(baselineBoardCatalog())
    val boardsFlow: StateFlow<List<BoardSpec>> = _boards.asStateFlow()

    private val _indexToolchains = MutableStateFlow<List<ToolchainInfo>>(emptyList())
    val indexToolchainsFlow: StateFlow<List<ToolchainInfo>> = _indexToolchains.asStateFlow()

    private val _esp32MissingChipLibs = MutableStateFlow<List<String>>(emptyList())
    val esp32MissingChipLibsFlow: StateFlow<List<String>> = _esp32MissingChipLibs.asStateFlow()

    companion object {
        private val BOARDS_TXT_SKIP_DIRS = setOf(
            "tools", "libraries", "cores", "variants", "examples", "docs", "bootloaders", ".git",
        )

        val OFFICIAL_INDEX_URLS = listOf(
            "https://downloads.arduino.cc/packages/package_index.json",
            "https://espressif.github.io/arduino-esp32/package_esp32_index.json",
            "https://github.com/earlephilhower/arduino-pico/releases/download/global/package_rp2040_index.json",
            "https://raw.githubusercontent.com/dbuezas/lgt8fx/master/package_lgt8fx_index.json",
        )
    }

    suspend fun loadCachedIndexesAndInstalledBoards() = withContext(Dispatchers.IO) {
        stateLock.withLock { reloadLocked() }
    }

    /** True when the install folder still holds a usable package (not deleted, not a half-extracted leftover). */
    private fun isInstallIntact(entity: InstalledPackageEntity): Boolean {
        val dir = File(entity.installPath)
        if (!dir.isDirectory) return false
        return dir.walkTopDown().maxDepth(4)
            .onEnter { it == dir || it.name !in BOARDS_TXT_SKIP_DIRS }
            .any { it.isFile && (it.name == "boards.txt" || it.name == "platform.txt") }
    }

    private suspend fun reloadLocked() {
        val allRows = installedPackageDao.getAll()
        // Self-heal: a row whose files are gone (interrupted install, storage cleaned) would show as installed
        // but contribute no boards. Drop it so the package shows as not installed and can be installed again.
        val installedList = allRows.filter { row ->
            val ok = isInstallIntact(row)
            if (!ok) runCatching { installedPackageDao.deleteById(row.packageId) }
            ok
        }
        val installedById = installedList.associateBy { it.packageId }

        val aggregatedPackages = linkedMapOf<String, BoardPackageInfo>()
        defaultManifestPackages().forEach { aggregatedPackages[it.packageId] = it }

        val aggregatedTools = linkedMapOf<String, ToolchainInfo>()
        val cacheFiles = storage.indexesDir.listFiles()?.filter { it.name.endsWith(".json") }.orEmpty()
        for (cacheFile in cacheFiles) {
            runCatching {
                val parsed = PackageIndexParser.parse(cacheFile.readText(), cacheFile.name)
                parsed.packages.forEach { pkg -> aggregatedPackages[pkg.packageId] = pkg }
                parsed.tools.forEach { t -> aggregatedTools[t.id] = t }
            }
        }

        // An installed package must stay listed even when its index file is not cached (first start offline,
        // index download failed, cache cleared). Previously it vanished from the Boards screen until a refresh.
        for (row in installedList) {
            if (row.packageId !in aggregatedPackages) {
                aggregatedPackages[row.packageId] = BoardPackageInfo(
                    packageId = row.packageId,
                    maintainer = row.maintainer,
                    name = row.name,
                    architecture = row.architecture,
                    version = row.version,
                    description = "Installed package (package index not cached; refresh the index to check for updates).",
                    indexUrl = "",
                    archiveUrl = "",
                    archiveSizeBytes = 0L,
                    sha256 = row.sha256,
                    requiredTools = emptyList(),
                    supportedBoardNames = emptyList(),
                )
            }
        }

        val finalPackages = aggregatedPackages.values.map { pkg ->
            val inst = installedById[pkg.packageId]
            if (inst != null) {
                val pinned = PackageIndexParser.PLATFORM_POLICIES[pkg.packageId]
                // For a pinned platform, an installed release on another major line (e.g. 4.x) must be reinstalled.
                val hasUpdate = if (pinned != null && inst.version.substringBefore('.').toIntOrNull() != pinned.major) {
                    pkg.version != inst.version
                } else {
                    PackageIndexParser.compareVersions(pkg.version, inst.version) > 0
                }
                pkg.copy(
                    isInstalled = true,
                    installedPath = inst.installPath,
                    updateAvailableVersion = if (hasUpdate) pkg.version else null,
                    version = inst.version,
                )
            } else {
                pkg
            }
        }
        _packages.value = finalPackages
        _indexToolchains.value = aggregatedTools.values.toList()

        // Rebuild board catalog from installed boards.txt first, plus catalog fallback
        val boardsMap = linkedMapOf<String, BoardSpec>()
        baselineBoardCatalog().forEach { boardsMap[it.id] = it }

        for (inst in installedList) {
            val pkgDir = File(inst.installPath)
            // boards.txt sits at (or just below) the package root. Do not walk whole cores (the ESP32 core has tens of
            // thousands of files): limit depth and skip the big data folders so the board list is ready quickly.
            val boardsTxtFiles = runCatching {
                pkgDir.walkTopDown()
                    .maxDepth(4)
                    .onEnter { it == pkgDir || it.name !in BOARDS_TXT_SKIP_DIRS }
                    .filter { it.isFile && it.name == "boards.txt" }
                    .toList()
            }.getOrDefault(emptyList())
            for (bt in boardsTxtFiles) {
                val family = when (inst.architecture) {
                    "esp32" -> PlatformFamily.ESP32
                    "rp2040" -> PlatformFamily.RP_PICO
                    else -> PlatformFamily.ARDUINO_AVR
                }
                // One unreadable or odd boards.txt must not abort the whole rebuild (it used to leave the list at
                // the baseline catalog, so the LGT8F boards were missing until a reinstall).
                val parsedBoards = runCatching {
                    BoardsTxtParser.parseBoardsFromTxt(
                        boardsTxtContent = bt.readText(),
                        packageId = inst.packageId,
                        family = family,
                        architecture = inst.architecture,
                        isDefinitionInstalled = true,
                    )
                }.getOrDefault(emptyList())
                parsedBoards.forEach { b -> boardsMap[b.id] = b }
            }
            // Publish after each package so installed boards (e.g. LGT8F328) show up as soon as they are parsed.
            _boards.value = boardsMap.values.toList()
        }
        _boards.value = boardsMap.values.toList()
        _esp32MissingChipLibs.value = computeMissingEsp32ChipLibs(installedById.containsKey("esp32:esp32"))
    }

    private fun computeMissingEsp32ChipLibs(esp32CoreInstalled: Boolean): List<String> {
        if (!esp32CoreInstalled) return emptyList()
        val requiredMcus = listOf("esp32s3", "esp32")
        return requiredMcus.filter { mcu -> findEsp32SdkDirForMcu(mcu) == null }
            .map { "${it}-libs" }
    }

    suspend fun refreshRemoteIndexes(onStatus: (String) -> Unit): Result<Int> = withContext(Dispatchers.IO) {
        if (!storage.isOnline()) {
            return@withContext Result.failure(IllegalStateException("Offline: using cached package indexes."))
        }
        var updatedCount = 0
        val errors = mutableListOf<String>()
        for ((idx, url) in OFFICIAL_INDEX_URLS.withIndex()) {
            val fileName = url.substringAfterLast('/')
            onStatus("Fetching $fileName (${idx + 1}/${OFFICIAL_INDEX_URLS.size})...")
            try {
                val req = Request.Builder().url(url).header("User-Agent", "ARDROID-IDE/1.0").build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        errors.add("$fileName: HTTP ${resp.code}")
                        return@use
                    }
                    val body = resp.body?.string().orEmpty()
                    if (body.isNotBlank()) {
                        File(storage.indexesDir, fileName).writeText(body)
                        updatedCount++
                    }
                }
            } catch (t: Throwable) {
                errors.add("$fileName: ${t.message}")
            }
        }
        loadCachedIndexesAndInstalledBoards()
        if (updatedCount == 0 && errors.isNotEmpty()) {
            Result.failure(IllegalStateException(errors.joinToString("; ")))
        } else {
            Result.success(updatedCount)
        }
    }

    suspend fun installOrUpdatePackage(
        pkg: BoardPackageInfo,
        onProgress: (Float, String) -> Unit,
    ): Result<InstalledPackageEntity> = withContext(Dispatchers.IO) {
        if (!storage.isOnline()) {
            return@withContext Result.failure(IllegalStateException("Internet connection required to download ${pkg.name}"))
        }
        if (pkg.archiveUrl.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Package index has no archive URL; refresh remote indexes first."))
        }
        if (!storage.hasMinimumFreeSpace(maxOf(32L * 1024 * 1024, pkg.archiveSizeBytes * 3))) {
            return@withContext Result.failure(IllegalStateException("Insufficient storage space to install ${pkg.name}"))
        }

        val safeDirName = pkg.packageId.replace(":", "_")
        val archiveFile = File(storage.tempCacheDir, pkg.archiveUrl.substringAfterLast('/'))
        val destDir = File(storage.packagesDir, safeDirName)

        try {
            onProgress(0.05f, "Downloading ${pkg.name} (${WorkspaceStorageManager.formatBytes(pkg.archiveSizeBytes)})...")
            val req = Request.Builder().url(pkg.archiveUrl).header("User-Agent", "ARDROID-IDE/1.0").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("Download failed: HTTP ${resp.code}"))
                }
                val body = resp.body ?: return@withContext Result.failure(IllegalStateException("Empty HTTP body"))
                val total = resp.body?.contentLength()?.takeIf { it > 0 } ?: pkg.archiveSizeBytes
                var downloaded = 0L
                archiveFile.outputStream().use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(16384)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            downloaded += read
                            if (total > 0) {
                                val pct = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) * 0.65f
                                onProgress(pct, "Downloaded ${WorkspaceStorageManager.formatBytes(downloaded)}")
                            }
                        }
                    }
                }
            }

            if (pkg.sha256.isNotBlank()) {
                onProgress(0.70f, "Verifying SHA-256 checksum...")
                val actualSha = storage.computeSha256(archiveFile)
                if (!actualSha.equals(pkg.sha256, ignoreCase = true)) {
                    archiveFile.delete()
                    return@withContext Result.failure(
                        IllegalStateException("SHA-256 mismatch: expected ${pkg.sha256.take(12)}..., got ${actualSha.take(12)}...")
                    )
                }
            }

            onProgress(0.75f, "Extracting core files...")
            // Extract beside the final folder and swap in only when complete. The old code wiped the working
            // install first, so an interrupted extract left a broken package that still looked installed.
            val stagingDir = File(storage.packagesDir, "$safeDirName.installing")
            stagingDir.deleteRecursively()
            stagingDir.mkdirs()
            extractArchive(archiveFile, stagingDir)
            archiveFile.delete()
            val hasDefinition = stagingDir.walkTopDown().maxDepth(4)
                .onEnter { it == stagingDir || it.name !in BOARDS_TXT_SKIP_DIRS }
                .any { it.isFile && (it.name == "boards.txt" || it.name == "platform.txt") }
            if (!hasDefinition) {
                stagingDir.deleteRecursively()
                return@withContext Result.failure(IllegalStateException("Downloaded archive for ${pkg.name} has no boards.txt/platform.txt (corrupt or incomplete). Try again."))
            }
            destDir.deleteRecursively()
            if (!stagingDir.renameTo(destDir)) {
                stagingDir.copyRecursively(destDir, overwrite = true)
                stagingDir.deleteRecursively()
            }

            // For esp32:esp32, install precompiled chip SDK libs (e.g. esp32s3-libs, esp32-libs)
            if (pkg.architecture.equals("esp32", ignoreCase = true)) {
                purgeStaleEsp32SdkLibs()
                val defaultChipLibs = listOf("esp32s3-libs", "esp32-libs")
                val declaredLibs = pkg.requiredTools
                    .map { it.substringBefore('@') }
                    .filter { it in defaultChipLibs || it == "esp32-arduino-libs" }
                    .flatMap { if (it == "esp32-arduino-libs") defaultChipLibs else listOf(it) }
                    .distinct()
                    .ifEmpty { defaultChipLibs }
                for ((libIdx, libName) in declaredLibs.withIndex()) {
                    val mcu = libName.removeSuffix("-libs").lowercase()
                    val toolInfo = findChipLibsTool(mcu) ?: continue
                    val targetLibsRoot = File(destDir, "tools/esp32-arduino-libs")
                    val existing = findEsp32SdkDirForMcu(mcu)
                    if (existing == null || !File(existing, "flags/defines").isFile) {
                        val basePct = 0.80f + libIdx * 0.09f
                        onProgress(basePct, "Downloading ${toolInfo.name} v${toolInfo.version} (${WorkspaceStorageManager.formatBytes(toolInfo.sizeBytes)})...")
                        downloadAndExtractChipLibs(toolInfo, targetLibsRoot, mcu)
                    }
                }
            }

            val sizeOnDisk = storage.directorySize(destDir)
            val entity = InstalledPackageEntity(
                packageId = pkg.packageId,
                maintainer = pkg.maintainer,
                name = pkg.name,
                architecture = pkg.architecture,
                version = pkg.updateAvailableVersion ?: pkg.version,
                installPath = destDir.absolutePath,
                sizeBytes = sizeOnDisk,
                sha256 = pkg.sha256,
            )
            stateLock.withLock {
                installedPackageDao.upsert(entity)
                reloadLocked()
            }
            onProgress(1.0f, "Installed ${pkg.name} v${entity.version}")
            Result.success(entity)
        } catch (t: Throwable) {
            archiveFile.delete()
            Result.failure(t)
        }
    }

    /** 3.x ships one combined "esp32-arduino-libs" archive; 4.x ships per-chip "<mcu>-libs". */
    private fun findChipLibsTool(mcu: String): ToolchainInfo? {
        val tools = _indexToolchains.value
        // The pinned 3.x core declares esp32-arduino-libs; per-chip "<mcu>-libs" entries in the index belong to 4.x.
        return tools.firstOrNull { it.name.equals("esp32-arduino-libs", true) && it.downloadUrl.isNotBlank() }
            ?: tools.firstOrNull { it.name.equals("${mcu}-libs", true) && it.downloadUrl.isNotBlank() }
    }

    suspend fun removePackage(packageId: String) = withContext(Dispatchers.IO) {
        val safeDirName = packageId.replace(":", "_")
        stateLock.withLock {
            File(storage.packagesDir, safeDirName).deleteRecursively()
            installedPackageDao.deleteById(packageId)
            reloadLocked()
        }
    }

    fun getBoardById(boardId: String): BoardSpec? = _boards.value.firstOrNull { it.id == boardId }

    fun findInstalledPlatformTxt(packageId: String): File? {
        val safeDir = File(storage.packagesDir, packageId.replace(":", "_"))
        if (!safeDir.exists()) return null
        return safeDir.walkTopDown().firstOrNull { it.isFile && it.name == "platform.txt" }
    }

    fun findEsp32SdkDir(board: BoardSpec): File? = findEsp32SdkDirForMcu(board.mcu)

    fun findEsp32SdkDirForMcu(mcuRaw: String): File? {
        val mcu = mcuRaw.lowercase()
        val pkgDir = File(storage.packagesDir, "esp32_esp32")
        val candidates = buildList {
            if (pkgDir.exists()) {
                add(File(pkgDir, "tools/esp32-arduino-libs/$mcu"))
                add(File(pkgDir, "tools/esp32-arduino-libs/${mcu}-libs"))
                add(File(pkgDir, "tools/${mcu}-libs"))
                add(File(pkgDir, "tools/esp32-arduino-libs"))
                pkgDir.walkTopDown().maxDepth(5).filter {
                    it.isDirectory && (it.name.equals(mcu, true) || it.name.equals("${mcu}-libs", true))
                }.forEach { add(it) }
            }
            add(File(storage.toolchainsDir, "esp32_${mcu}-libs/$mcu"))
            add(File(storage.toolchainsDir, "esp32_${mcu}-libs/${mcu}-libs"))
            add(File(storage.toolchainsDir, "esp32_${mcu}-libs"))
        }
        return candidates.firstNotNullOfOrNull { findSdkRootWithFlags(it, mcu)?.takeIf(::sdkMatchesPinnedCore) }
    }

    /** Rejects SDK libs built for GCC 15 (core 4.x) while the esp32 core is pinned to 3.x (GCC 14). */
    private fun sdkMatchesPinnedCore(sdk: File): Boolean {
        val policy = PackageIndexParser.PLATFORM_POLICIES["esp32:esp32"] ?: return true
        if (policy.major >= 4) return true
        return listOf("c_flags", "cpp_flags", "S_flags").none { n ->
            val f = File(sdk, "flags/$n")
            f.isFile && f.readText().let { it.contains("-fzero-init-padding-bits") || it.contains("-fno-malloc-dce") }
        }
    }

    /** Deletes SDK libs left in toolchains/ by an earlier core (e.g. 4.0.0) so they can't be picked up again. */
    private fun purgeStaleEsp32SdkLibs() {
        storage.toolchainsDir.listFiles()?.filter {
            it.isDirectory && (it.name.startsWith("esp32_") && (it.name.endsWith("-libs") || it.name == "esp32_sdk_libs"))
        }?.forEach { dir ->
            val stale = dir.walkTopDown().maxDepth(4).any { d ->
                d.isDirectory && File(d, "flags/defines").isFile && !sdkMatchesPinnedCore(d)
            }
            if (stale) dir.deleteRecursively()
        }
    }

    suspend fun ensureEsp32ChipLibsInstalled(
        board: BoardSpec,
        onStatus: (String) -> Unit,
    ): File? = withContext(Dispatchers.IO) {
        findEsp32SdkDir(board)?.let { return@withContext it }
        val mcu = board.mcu.lowercase()
        val libToolName = "${mcu}-libs"
        val toolInfo = findChipLibsTool(mcu) ?: return@withContext null
        if (!storage.isOnline()) return@withContext null

        val pkgDir = File(storage.packagesDir, board.packageId.replace(":", "_"))
        val destParent = if (pkgDir.exists()) {
            File(pkgDir, "tools/esp32-arduino-libs")
        } else {
            File(storage.toolchainsDir, "esp32_$libToolName")
        }
        onStatus("[SDK] Downloading missing $libToolName v${toolInfo.version}...")
        runCatching { downloadAndExtractChipLibs(toolInfo, destParent, mcu) }
        loadCachedIndexesAndInstalledBoards()
        findEsp32SdkDir(board)
    }

    suspend fun installMissingEsp32ChipLibs(
        mcus: List<String> = listOf("esp32s3", "esp32"),
        onProgress: (Float, String) -> Unit,
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (!storage.isOnline()) {
            return@withContext Result.failure(IllegalStateException("Internet connection required to download ESP32 SDK libraries."))
        }
        if (_indexToolchains.value.none { it.name.endsWith("-libs", true) || it.name.equals("esp32-arduino-libs", true) }) {
            refreshRemoteIndexes { status -> onProgress(0.05f, status) }
        }
        val missing = mcus.map { it.lowercase() }.filter { findEsp32SdkDirForMcu(it) == null }
        if (missing.isEmpty()) {
            loadCachedIndexesAndInstalledBoards()
            return@withContext Result.success(0)
        }
        val pkgDir = File(storage.packagesDir, "esp32_esp32")
        val targetLibsRoot = if (pkgDir.exists()) {
            File(pkgDir, "tools/esp32-arduino-libs")
        } else {
            File(storage.toolchainsDir, "esp32_sdk_libs")
        }
        var installedCount = 0
        for ((idx, mcu) in missing.withIndex()) {
            val libName = "${mcu}-libs"
            val toolInfo = findChipLibsTool(mcu) ?: return@withContext Result.failure(
                IllegalStateException("Index entry for $libName not found. Tap Sync in Board Manager first.")
            )
            onProgress(
                (idx.toFloat() / missing.size.toFloat()).coerceIn(0.05f, 0.9f),
                "Downloading $libName v${toolInfo.version} (${WorkspaceStorageManager.formatBytes(toolInfo.sizeBytes)})...",
            )
            downloadAndExtractChipLibs(toolInfo, targetLibsRoot, mcu)
            installedCount++
        }
        loadCachedIndexesAndInstalledBoards()
        onProgress(1.0f, "Installed $installedCount ESP32 SDK library package(s)")
        Result.success(installedCount)
    }

    fun findEsp32PartitionCsv(board: BoardSpec, partitionsName: String = "default"): File? {
        val platDir = findInstalledPlatformTxt(board.packageId)?.parentFile ?: return null
        val partDir = File(platDir, "tools/partitions")
        if (!partDir.isDirectory) return null
        val exact = File(partDir, "$partitionsName.csv")
        if (exact.isFile) return exact
        return File(partDir, "default.csv").takeIf { it.isFile }
    }

    fun findEsp32BootApp0(board: BoardSpec): File? {
        val platDir = findInstalledPlatformTxt(board.packageId)?.parentFile ?: return null
        return File(platDir, "tools/partitions/boot_app0.bin").takeIf { it.isFile }
    }

    private fun findSdkRootWithFlags(dir: File, mcu: String? = null): File? {
        if (!dir.isDirectory) return null
        if (File(dir, "flags/defines").isFile && File(dir, "lib").isDirectory && File(dir, "ld").isDirectory) {
            if (mcu == null || dir.name.equals(mcu, true) || dir.name.equals("${mcu}-libs", true) ||
                File(dir, "flags/defines").readText().contains("CONFIG_IDF_TARGET_${mcu.uppercase()}", ignoreCase = true) ||
                File(dir, "ld").listFiles()?.any { it.name.contains(mcu, true) } == true
            ) {
                return dir
            }
        }
        val nested = dir.listFiles()?.firstOrNull { sub ->
            sub.isDirectory &&
                File(sub, "flags/defines").isFile &&
                File(sub, "lib").isDirectory &&
                File(sub, "ld").isDirectory &&
                (mcu == null || sub.name.equals(mcu, true) || sub.name.equals("${mcu}-libs", true) ||
                    File(sub, "ld").listFiles()?.any { it.name.contains(mcu, true) } == true)
        }
        return nested
    }

    private fun downloadAndExtractChipLibs(toolInfo: ToolchainInfo, targetRoot: File, mcu: String) {
        val archiveFile = File(storage.tempCacheDir, toolInfo.downloadUrl.substringAfterLast('/'))
        val stageDir = File(storage.tempCacheDir, "sdk_stage_$mcu").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val req = Request.Builder().url(toolInfo.downloadUrl).header("User-Agent", "ARDROID-IDE/1.0").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code} downloading ${toolInfo.name}")
                val body = resp.body ?: error("Empty body downloading ${toolInfo.name}")
                archiveFile.outputStream().use { out -> body.byteStream().use { it.copyTo(out) } }
            }
            if (toolInfo.sha256.isNotBlank()) {
                val actualSha = storage.computeSha256(archiveFile)
                if (!actualSha.equals(toolInfo.sha256, ignoreCase = true)) {
                    error("SHA-256 mismatch for ${toolInfo.name}")
                }
            }
            ArchiveExtractor.extract(archiveFile, stageDir)
            val discoveredSdkRoot = findSdkRootWithFlags(stageDir, mcu)
                ?: stageDir.walkTopDown().maxDepth(5).firstOrNull {
                    it.isDirectory && it.name.equals(mcu, true) &&
                        File(it, "flags/defines").isFile && File(it, "lib").isDirectory
                }
                ?: stageDir.walkTopDown().maxDepth(3).firstOrNull {
                    it.isDirectory && File(it, "flags/defines").isFile && File(it, "lib").isDirectory
                }
            targetRoot.mkdirs()
            val finalMcuDir = File(targetRoot, mcu)
            if (toolInfo.name.equals("esp32-arduino-libs", true)) {
                // One archive holds all chips (esp32, esp32s3, ...): keep each so later chips need no download.
                stageDir.walkTopDown().maxDepth(4).filter {
                    it.isDirectory && File(it, "flags/defines").isFile && File(it, "lib").isDirectory && File(it, "ld").isDirectory
                }.toList().forEach { chipDir ->
                    val dest = File(targetRoot, chipDir.name)
                    dest.deleteRecursively()
                    chipDir.copyRecursively(dest, overwrite = true)
                }
            } else if (discoveredSdkRoot != null) {
                finalMcuDir.deleteRecursively()
                discoveredSdkRoot.copyRecursively(finalMcuDir, overwrite = true)
            } else {
                stageDir.copyRecursively(targetRoot, overwrite = true)
            }
        } finally {
            archiveFile.delete()
            stageDir.deleteRecursively()
        }
    }

    private fun extractArchive(archive: File, destDir: File) {
        ArchiveExtractor.extract(archive, destDir)
    }

    private fun defaultManifestPackages(): List<BoardPackageInfo> = listOf(
        BoardPackageInfo(
            packageId = "arduino:avr",
            maintainer = "Arduino",
            name = "Arduino AVR Boards",
            architecture = "avr",
            version = "1.8.6",
            description = "Official Arduino AVR core (Uno R3, Nano, Mega 2560, Leonardo, Micro). Refresh remote index for latest archive URL.",
            indexUrl = OFFICIAL_INDEX_URLS[0],
            archiveUrl = "https://downloads.arduino.cc/cores/avr-1.8.6.tar.bz2",
            archiveSizeBytes = 5_000_000L,
            sha256 = "",
            requiredTools = listOf("avr-gcc@7.3.0-atmel3.6.1-arduino7", "avrdude@6.3.0-arduino17"),
            supportedBoardNames = listOf("Arduino Uno", "Arduino Nano", "Arduino Mega 2560", "Arduino Leonardo", "Arduino Micro"),
        ),
        BoardPackageInfo(
            packageId = "esp32:esp32",
            maintainer = "Espressif Systems",
            name = "esp32 by Espressif Systems",
            architecture = "esp32",
            version = "3.3.4",
            description = "Official Arduino-ESP32 & ESP-IDF board platform (ESP32, S2, S3, C3, C6). Refresh remote index for exact release archive.",
            indexUrl = OFFICIAL_INDEX_URLS[1],
            archiveUrl = "",
            archiveSizeBytes = 0L,
            sha256 = "",
            requiredTools = listOf("esp-x32", "esp-rv32", "esptool_py"),
            supportedBoardNames = listOf("ESP32 Dev Module", "ESP32-S2 Dev Module", "ESP32-S3 Dev Module", "ESP32-C3 Dev Module", "ESP32-C6 Dev Module"),
        ),
        BoardPackageInfo(
            packageId = "rp2040:rp2040",
            maintainer = "Earle F. Philhower, III",
            name = "Raspberry Pi Pico/RP2040/RP2350",
            architecture = "rp2040",
            version = "4.4.0",
            description = "Community & Pico SDK core for Raspberry Pi Pico, Pico W, Pico 2, and Pico 2 W. Refresh remote index for exact release archive.",
            indexUrl = OFFICIAL_INDEX_URLS[2],
            archiveUrl = "",
            archiveSizeBytes = 0L,
            sha256 = "",
            requiredTools = listOf("pqt-gcc", "pqt-picotool"),
            supportedBoardNames = listOf("Raspberry Pi Pico", "Raspberry Pi Pico W", "Raspberry Pi Pico 2", "Raspberry Pi Pico 2 W"),
        ),
    )

    private fun stm8Board(mcu: String, label: String, flashKb: Int, ramKb: Int) = BoardSpec(
        id = "stm8:sdcc:$mcu",
        name = "$label (SDCC)",
        family = PlatformFamily.STM8,
        packageId = "stm8:sdcc",
        architecture = "stm8",
        mcu = mcu,
        cpuFreqMhz = 16,
        cores = 1,
        flashKb = flashKb,
        ramKb = ramKb,
        usbSupport = "ST-Link V2 (SWIM, 1 wire)",
        uploadProtocol = "stlink-swim",
        uploadSpeed = 0,
        buildBoard = mcu.uppercase(),
        buildCore = "",
        buildVariant = "",
        supportedUploadMethods = listOf("ST-Link V2 SWIM"),
        vendorIds = listOf(0x0483),
        isDefinitionInstalled = true,
    )

    private fun ch32vBoard(mcu: String, label: String, flashKb: Int, ramKb: Int) = BoardSpec(
        id = "ch32v:ch32fun:$mcu",
        name = "$label (ch32fun)",
        family = PlatformFamily.CH32V,
        packageId = "ch32v:ch32fun",
        architecture = "riscv",
        mcu = mcu,
        cpuFreqMhz = com.example.ardroid.compiler.Ch32vTargets.forMcu(mcu)?.cpuMhz ?: 48,
        cores = 1,
        flashKb = flashKb,
        ramKb = ramKb,
        usbSupport = "WCH-LinkE (1 wire SDI)",
        uploadProtocol = "minichlink",
        uploadSpeed = 0,
        buildBoard = mcu.uppercase(),
        buildCore = "",
        buildVariant = "",
        supportedUploadMethods = listOf("WCH-LinkE (minichlink)"),
        vendorIds = listOf(0x1A86),
        isDefinitionInstalled = true,
    )

    private fun baselineBoardCatalog(): List<BoardSpec> = listOf(
        // Generic entries (any package of the family) are used for imported ch32fun projects.
        ch32vBoard("ch32v002", "CH32V002 (any package)", 16, 4),
        ch32vBoard("ch32v004", "CH32V004 (any package)", 32, 6),
        ch32vBoard("ch32v005", "CH32V005 (any package)", 32, 6),
        ch32vBoard("ch32v006", "CH32V006 (any package)", 62, 8),
        ch32vBoard("ch32v007", "CH32V007 (any package)", 62, 8),
        ch32vBoard("ch32v103", "CH32V103 (any package)", 64, 20),
        ch32vBoard("ch32v203", "CH32V203 (any package)", 64, 20),
        ch32vBoard("ch32v208", "CH32V208 (any package)", 128, 64),
        ch32vBoard("ch32v303", "CH32V303 (any package)", 128, 32),
        ch32vBoard("ch32v305", "CH32V305 (any package)", 128, 32),
        ch32vBoard("ch32v307", "CH32V307 (any package)", 256, 64),
        ch32vBoard("ch32x035", "CH32X035 (any package)", 62, 20),
        ch32vBoard("ch32v003", "CH32V003 (any package)", 16, 2),
        ch32vBoard("ch32v003f4p6", "CH32V003F4P6 (TSSOP20)", 16, 2),
        ch32vBoard("ch32v003f4u6", "CH32V003F4U6 (QFN20)", 16, 2),
        ch32vBoard("ch32v003a4m6", "CH32V003A4M6 (SOP16)", 16, 2),
        ch32vBoard("ch32v003j4m6", "CH32V003J4M6 (SOP8)", 16, 2),
        ch32vBoard("ch32v002f4p6", "CH32V002F4P6 (TSSOP20)", 16, 4),
        ch32vBoard("ch32v002f4u6", "CH32V002F4U6 (QFN20)", 16, 4),
        ch32vBoard("ch32v002a4m6", "CH32V002A4M6 (SOP16)", 16, 4),
        ch32vBoard("ch32v002d4u6", "CH32V002D4U6 (QFN12)", 16, 4),
        ch32vBoard("ch32v002j4m6", "CH32V002J4M6 (SOP8)", 16, 4),
        ch32vBoard("ch32v004f6p1", "CH32V004F6P1 (TSSOP20)", 32, 6),
        ch32vBoard("ch32v006k8u6", "CH32V006K8U6 (QFN32)", 62, 8),
        ch32vBoard("ch32v103c8t6", "CH32V103C8T6 (LQFP48)", 64, 20),
        ch32vBoard("ch32v203c8t6", "CH32V203C8T6 (LQFP48)", 64, 20),
        ch32vBoard("ch32v203f8u6", "CH32V203F8U6 (QFN20)", 64, 20),
        ch32vBoard("ch32v203k8t6", "CH32V203K8T6 (LQFP32)", 64, 20),
        ch32vBoard("ch32v208wbu6", "CH32V208WBU6 (QFN68)", 128, 64),
        ch32vBoard("ch32v303cbt6", "CH32V303CBT6 (LQFP48)", 128, 32),
        ch32vBoard("ch32v303rct6", "CH32V303RCT6 (LQFP64)", 256, 64),
        ch32vBoard("ch32v307vct6", "CH32V307VCT6 (LQFP100)", 256, 64),
        ch32vBoard("ch32x035g8u6", "CH32X035G8U6 (QFN28)", 62, 20),
        stm8Board("stm8s003f3", "STM8S003F3", 8, 1),
        stm8Board("stm8s103f3", "STM8S103F3", 8, 1),
        stm8Board("stm8s105k4", "STM8S105K4", 16, 2),
        BoardSpec(
            id = "arduino:avr:uno",
            name = "Arduino Uno R3",
            family = PlatformFamily.ARDUINO_AVR,
            packageId = "arduino:avr",
            architecture = "avr",
            mcu = "atmega328p",
            cpuFreqMhz = 16,
            cores = 1,
            flashKb = 32,
            ramKb = 2,
            usbSupport = "USB-UART Bridge (ATmega16U2)",
            uploadProtocol = "arduino",
            uploadSpeed = 115200,
            buildBoard = "AVR_UNO",
            buildCore = "arduino",
            buildVariant = "standard",
            supportedUploadMethods = listOf("STK500v1 Serial (Optiboot)"),
            vendorIds = listOf(0x2341, 0x2A03, 0x1A86),
        ),
        BoardSpec(
            id = "arduino:avr:nano",
            name = "Arduino Nano (ATmega328P)",
            family = PlatformFamily.ARDUINO_AVR,
            packageId = "arduino:avr",
            architecture = "avr",
            mcu = "atmega328p",
            cpuFreqMhz = 16,
            cores = 1,
            flashKb = 30,
            ramKb = 2,
            usbSupport = "USB-UART (FT232R / CH340)",
            uploadProtocol = "arduino",
            uploadSpeed = 115200,
            buildBoard = "AVR_NANO",
            buildCore = "arduino",
            buildVariant = "eightanaloginputs",
            supportedUploadMethods = listOf("STK500v1 Serial (115200 / 57600 old bootloader)"),
            vendorIds = listOf(0x0403, 0x1A86),
        ),
        BoardSpec(
            id = "arduino:avr:mega",
            name = "Arduino Mega 2560",
            family = PlatformFamily.ARDUINO_AVR,
            packageId = "arduino:avr",
            architecture = "avr",
            mcu = "atmega2560",
            cpuFreqMhz = 16,
            cores = 1,
            flashKb = 253,
            ramKb = 8,
            usbSupport = "USB-UART Bridge (ATmega16U2)",
            uploadProtocol = "wiring",
            uploadSpeed = 115200,
            buildBoard = "AVR_MEGA2560",
            buildCore = "arduino",
            buildVariant = "mega",
            supportedUploadMethods = listOf("STK500v2 Serial (wiring)"),
            vendorIds = listOf(0x2341, 0x2A03),
        ),
        BoardSpec(
            id = "arduino:avr:leonardo",
            name = "Arduino Leonardo",
            family = PlatformFamily.ARDUINO_AVR,
            packageId = "arduino:avr",
            architecture = "avr",
            mcu = "atmega32u4",
            cpuFreqMhz = 16,
            cores = 1,
            flashKb = 28,
            ramKb = 2,
            usbSupport = "Native USB CDC (ATmega32U4)",
            uploadProtocol = "avr109",
            uploadSpeed = 57600,
            buildBoard = "AVR_LEONARDO",
            buildCore = "arduino",
            buildVariant = "leonardo",
            supportedUploadMethods = listOf("AVR109 Native USB CDC (1200bps touch)"),
            vendorIds = listOf(0x2341, 0x2A03),
        ),
        BoardSpec(
            id = "arduino:avr:micro",
            name = "Arduino Micro",
            family = PlatformFamily.ARDUINO_AVR,
            packageId = "arduino:avr",
            architecture = "avr",
            mcu = "atmega32u4",
            cpuFreqMhz = 16,
            cores = 1,
            flashKb = 28,
            ramKb = 2,
            usbSupport = "Native USB CDC (ATmega32U4)",
            uploadProtocol = "avr109",
            uploadSpeed = 57600,
            buildBoard = "AVR_MICRO",
            buildCore = "arduino",
            buildVariant = "micro",
            supportedUploadMethods = listOf("AVR109 Native USB CDC (1200bps touch)"),
            vendorIds = listOf(0x2341, 0x2A03),
        ),
        BoardSpec(
            id = "esp32:esp32:esp32",
            name = "ESP32 Dev Module (WROOM-32)",
            family = PlatformFamily.ESP32,
            packageId = "esp32:esp32",
            architecture = "esp32",
            mcu = "esp32",
            cpuFreqMhz = 240,
            cores = 2,
            flashKb = 4096,
            ramKb = 520,
            psramKb = 0,
            usbSupport = "External USB-UART (CP2102 / CH340)",
            uploadProtocol = "esptool",
            uploadSpeed = 460800,
            buildBoard = "ESP32_DEV",
            buildCore = "esp32",
            buildVariant = "esp32",
            supportedUploadMethods = listOf("ESP32 ROM Serial Bootloader (esptool SLIP)"),
            vendorIds = listOf(0x10C4, 0x1A86, 0x0403),
        ),
        BoardSpec(
            id = "esp32:esp32:esp32wrover",
            name = "ESP32 WROVER Module",
            family = PlatformFamily.ESP32,
            packageId = "esp32:esp32",
            architecture = "esp32",
            mcu = "esp32",
            cpuFreqMhz = 240,
            cores = 2,
            flashKb = 4096,
            ramKb = 520,
            psramKb = 4096,
            usbSupport = "External USB-UART (CP2102 / CH340)",
            uploadProtocol = "esptool",
            uploadSpeed = 460800,
            buildBoard = "ESP32_WROVER",
            buildCore = "esp32",
            buildVariant = "esp32",
            supportedUploadMethods = listOf("ESP32 ROM Serial Bootloader (esptool SLIP)"),
            vendorIds = listOf(0x10C4, 0x1A86),
        ),
        BoardSpec(
            id = "esp32:esp32:esp32s2",
            name = "ESP32-S2 Dev Module",
            family = PlatformFamily.ESP32,
            packageId = "esp32:esp32",
            architecture = "esp32",
            mcu = "esp32s2",
            cpuFreqMhz = 240,
            cores = 1,
            flashKb = 4096,
            ramKb = 320,
            psramKb = 0,
            usbSupport = "Native USB-OTG (CDC / DFU / UF2)",
            uploadProtocol = "esptool",
            uploadSpeed = 460800,
            buildBoard = "ESP32S2_DEV",
            buildCore = "esp32",
            buildVariant = "esp32s2",
            supportedUploadMethods = listOf("ESP32 ROM Serial Bootloader", "Native USB CDC / DFU"),
            vendorIds = listOf(0x303A),
            uf2FamilyId = 0xbfdd4eeeL,
        ),
        BoardSpec(
            id = "esp32:esp32:esp32s3",
            name = "ESP32-S3 Dev Module",
            family = PlatformFamily.ESP32,
            packageId = "esp32:esp32",
            architecture = "esp32",
            mcu = "esp32s3",
            cpuFreqMhz = 240,
            cores = 2,
            flashKb = 8192,
            ramKb = 512,
            psramKb = 8192,
            usbSupport = "Native USB-OTG + USB Serial/JTAG",
            uploadProtocol = "esptool",
            uploadSpeed = 921600,
            buildBoard = "ESP32S3_DEV",
            buildCore = "esp32",
            buildVariant = "esp32s3",
            supportedUploadMethods = listOf("ESP32 ROM Serial Bootloader", "Native USB Serial/JTAG"),
            vendorIds = listOf(0x303A, 0x10C4, 0x1A86),
            uf2FamilyId = 0xc47e5767L,
        ),
        BoardSpec(
            id = "esp32:esp32:esp32s3cam",
            name = "ESP32-S3 CAM (Octal PSRAM)",
            family = PlatformFamily.ESP32,
            packageId = "esp32:esp32",
            architecture = "esp32",
            mcu = "esp32s3",
            cpuFreqMhz = 240,
            cores = 2,
            flashKb = 8192,
            ramKb = 512,
            psramKb = 8192,
            usbSupport = "Native USB-OTG + USB-UART",
            uploadProtocol = "esptool",
            uploadSpeed = 921600,
            buildBoard = "ESP32S3_CAM",
            buildCore = "esp32",
            buildVariant = "esp32s3",
            supportedUploadMethods = listOf("ESP32 ROM Serial Bootloader", "Native USB Serial/JTAG"),
            vendorIds = listOf(0x303A, 0x1A86),
            uf2FamilyId = 0xc47e5767L,
        ),
        BoardSpec(
            id = "esp32:esp32:esp32c3",
            name = "ESP32-C3 Dev Module (RISC-V)",
            family = PlatformFamily.ESP32,
            packageId = "esp32:esp32",
            architecture = "esp32",
            mcu = "esp32c3",
            cpuFreqMhz = 160,
            cores = 1,
            flashKb = 4096,
            ramKb = 400,
            usbSupport = "Native USB Serial/JTAG",
            uploadProtocol = "esptool",
            uploadSpeed = 460800,
            buildBoard = "ESP32C3_DEV",
            buildCore = "esp32",
            buildVariant = "esp32c3",
            supportedUploadMethods = listOf("ESP32 ROM Serial Bootloader", "Native USB Serial/JTAG"),
            vendorIds = listOf(0x303A, 0x10C4, 0x1A86),
        ),
        BoardSpec(
            id = "esp32:esp32:esp32c6",
            name = "ESP32-C6 Dev Module (RISC-V Wi-Fi 6)",
            family = PlatformFamily.ESP32,
            packageId = "esp32:esp32",
            architecture = "esp32",
            mcu = "esp32c6",
            cpuFreqMhz = 160,
            cores = 1,
            flashKb = 4096,
            ramKb = 512,
            usbSupport = "Native USB Serial/JTAG",
            uploadProtocol = "esptool",
            uploadSpeed = 460800,
            buildBoard = "ESP32C6_DEV",
            buildCore = "esp32",
            buildVariant = "esp32c6",
            supportedUploadMethods = listOf("ESP32 ROM Serial Bootloader", "Native USB Serial/JTAG"),
            vendorIds = listOf(0x303A),
        ),
        BoardSpec(
            id = "rp2040:rp2040:rpipico",
            name = "Raspberry Pi Pico",
            family = PlatformFamily.RP_PICO,
            packageId = "rp2040:rp2040",
            architecture = "rp2040",
            mcu = "rp2040",
            cpuFreqMhz = 133,
            cores = 2,
            flashKb = 2048,
            ramKb = 264,
            usbSupport = "Native USB 1.1 CDC + BOOTSEL Mass Storage",
            uploadProtocol = "uf2conv",
            uploadSpeed = 115200,
            buildBoard = "RASPBERRY_PI_PICO",
            buildCore = "rp2040",
            buildVariant = "rpipico",
            supportedUploadMethods = listOf("UF2 Mass Storage (RPI-RP2)", "1200bps CDC Reboot + UF2"),
            vendorIds = listOf(0x2E8A),
            uf2FamilyId = 0xe48bff56L,
        ),
        BoardSpec(
            id = "rp2040:rp2040:rpipicow",
            name = "Raspberry Pi Pico W",
            family = PlatformFamily.RP_PICO,
            packageId = "rp2040:rp2040",
            architecture = "rp2040",
            mcu = "rp2040",
            cpuFreqMhz = 133,
            cores = 2,
            flashKb = 2048,
            ramKb = 264,
            usbSupport = "Native USB 1.1 CDC + CYW43439 Wi-Fi/BLE",
            uploadProtocol = "uf2conv",
            uploadSpeed = 115200,
            buildBoard = "RASPBERRY_PI_PICO_W",
            buildCore = "rp2040",
            buildVariant = "rpipicow",
            supportedUploadMethods = listOf("UF2 Mass Storage (RPI-RP2)", "1200bps CDC Reboot + UF2"),
            vendorIds = listOf(0x2E8A),
            uf2FamilyId = 0xe48bff56L,
        ),
        BoardSpec(
            id = "rp2040:rp2040:rpipico2",
            name = "Raspberry Pi Pico 2 (RP2350)",
            family = PlatformFamily.RP_PICO2,
            packageId = "rp2040:rp2040",
            architecture = "rp2040",
            mcu = "rp2350",
            cpuFreqMhz = 150,
            cores = 2,
            flashKb = 4096,
            ramKb = 520,
            usbSupport = "Native USB 1.1 CDC + RP2350 BOOTSEL",
            uploadProtocol = "uf2conv",
            uploadSpeed = 115200,
            buildBoard = "RASPBERRY_PI_PICO_2",
            buildCore = "rp2040",
            buildVariant = "rpipico2",
            supportedUploadMethods = listOf("UF2 Mass Storage (RP2350)", "1200bps CDC Reboot + UF2"),
            vendorIds = listOf(0x2E8A),
            uf2FamilyId = 0xe48bff59L,
        ),
        BoardSpec(
            id = "rp2040:rp2040:rpipico2w",
            name = "Raspberry Pi Pico 2 W (RP2350)",
            family = PlatformFamily.RP_PICO2,
            packageId = "rp2040:rp2040",
            architecture = "rp2040",
            mcu = "rp2350",
            cpuFreqMhz = 150,
            cores = 2,
            flashKb = 4096,
            ramKb = 520,
            usbSupport = "Native USB 1.1 CDC + CYW43439 Wi-Fi/BLE",
            uploadProtocol = "uf2conv",
            uploadSpeed = 115200,
            buildBoard = "RASPBERRY_PI_PICO_2_W",
            buildCore = "rp2040",
            buildVariant = "rpipico2w",
            supportedUploadMethods = listOf("UF2 Mass Storage (RP2350)", "1200bps CDC Reboot + UF2"),
            vendorIds = listOf(0x2E8A),
            uf2FamilyId = 0xe48bff59L,
        ),
    )
}
