package com.example.ardroid.boardmanager

import com.example.ardroid.core.model.BoardPackageInfo
import com.example.ardroid.core.model.ToolchainInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

data class ParsedPackageIndex(
    val packages: List<BoardPackageInfo>,
    val tools: List<ToolchainInfo>,
)

/**
 * Pins a platform to a major line (and optionally an exact release).
 * The Espressif index lists 4.x first, but 4.x needs GCC 15 / IDF 6 and breaks many sketches,
 * so esp32:esp32 is held on the 3.x line (exact pin preferred, otherwise highest stable 3.x).
 */
data class PlatformPolicy(val major: Int, val preferredVersion: String? = null)

object PackageIndexParser {

    val PLATFORM_POLICIES: Map<String, PlatformPolicy> = mapOf(
        "esp32:esp32" to PlatformPolicy(major = 3, preferredVersion = "3.3.4"),
    )

    private fun isStable(version: String) = !version.contains('-') && !version.contains("rc", true) &&
        !version.contains("alpha", true) && !version.contains("beta", true)

    private fun majorOf(version: String): Int? =
        version.split(Regex("[^0-9]+")).firstOrNull { it.isNotEmpty() }?.toIntOrNull()

    /** Returns true if [candidate] should replace [existing] under the platform's policy. */
    private fun shouldReplace(pkgId: String, candidate: String, existing: String?): Boolean {
        val policy = PLATFORM_POLICIES[pkgId]
        if (policy == null) return existing == null || compareVersions(candidate, existing) > 0
        if (!isStable(candidate) || majorOf(candidate) != policy.major) return false
        if (existing == null) return true
        if (policy.preferredVersion != null) {
            if (candidate == policy.preferredVersion) return true
            if (existing == policy.preferredVersion) return false
        }
        return compareVersions(candidate, existing) > 0
    }

    private val jsonParser = Json { ignoreUnknownKeys = true }

    fun parse(jsonText: String, sourceIndexUrl: String): ParsedPackageIndex {
        val root = jsonParser.parseToJsonElement(jsonText).jsonObject
        val packagesArray = root["packages"] as? JsonArray ?: return ParsedPackageIndex(emptyList(), emptyList())

        val latestPlatforms = linkedMapOf<String, Pair<BoardPackageInfo, String>>()
        val parsedTools = linkedMapOf<String, ToolchainInfo>()
        // Every tool release keyed "<packager>:<name>@<version>" so a pinned core can ask for its exact tools.
        val toolsByVersion = linkedMapOf<String, ToolchainInfo>()
        // Selected platform -> its toolsDependencies as (packager, name, version)
        val platformDeps = linkedMapOf<String, List<Triple<String, String, String>>>()

        for (pkgElem in packagesArray) {
            val pkgObj = pkgElem as? JsonObject ?: continue
            val pkgName = pkgObj.str("name", "unknown")
            val maintainer = pkgObj.str("maintainer", pkgName)

            val platformsArr = pkgObj["platforms"] as? JsonArray
            if (platformsArr != null) {
                for (platElem in platformsArr) {
                    val plat = platElem as? JsonObject ?: continue
                    val arch = plat.str("architecture", "")
                    // Exclude STM32 per initial version specification
                    if (arch.contains("stm32", ignoreCase = true)) continue
                    if (arch !in setOf("avr", "esp32", "rp2040")) continue

                    val version = plat.str("version", "0.0.0")
                    val pkgId = "$pkgName:$arch"

                    val boardsArr = plat["boards"] as? JsonArray
                    val boardNames = buildList {
                        if (boardsArr != null) {
                            for (bElem in boardsArr) {
                                val bName = (bElem as? JsonObject)?.str("name", "").orEmpty()
                                if (bName.isNotBlank()) add(bName)
                            }
                        }
                    }

                    val depsArr = plat["toolsDependencies"] as? JsonArray
                    val depTriples = mutableListOf<Triple<String, String, String>>()
                    val reqTools = buildList {
                        if (depsArr != null) {
                            for (dElem in depsArr) {
                                val dep = dElem as? JsonObject ?: continue
                                val tName = dep.str("name", "")
                                val tVer = dep.str("version", "")
                                if (tName.isNotBlank()) {
                                    add("$tName@$tVer")
                                    depTriples.add(Triple(dep.str("packager", pkgName), tName, tVer))
                                }
                            }
                        }
                    }

                    val checksum = plat.str("checksum", "")
                        .removePrefix("SHA-256:")
                        .trim()

                    val sizeVal = plat["size"]?.jsonPrimitive?.longOrNull
                        ?: plat["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                        ?: 0L

                    val info = BoardPackageInfo(
                        packageId = pkgId,
                        maintainer = maintainer,
                        name = plat.str("name", "$pkgName $arch"),
                        architecture = arch,
                        version = version,
                        description = "${plat.str("category", "Embedded")} core for $arch (${boardNames.size} boards declared in index)",
                        indexUrl = sourceIndexUrl,
                        archiveUrl = plat.str("url", ""),
                        archiveSizeBytes = sizeVal,
                        sha256 = checksum,
                        requiredTools = reqTools,
                        supportedBoardNames = boardNames,
                    )

                    val existing = latestPlatforms[pkgId]
                    if (shouldReplace(pkgId, version, existing?.second)) {
                        latestPlatforms[pkgId] = info to version
                        platformDeps[pkgId] = depTriples.toList()
                    }
                }
            }

            val toolsArr = pkgObj["tools"] as? JsonArray
            if (toolsArr != null) {
                for (tElem in toolsArr) {
                    val toolObj = tElem as? JsonObject ?: continue
                    val toolName = toolObj.str("name", "")
                    val toolVersion = toolObj.str("version", "")
                    if (toolName.isBlank()) continue
                    val systemsArr = toolObj["systems"] as? JsonArray ?: continue

                    var arm64HostUrl = ""
                    var arm64Size = 0L
                    var arm64Sha = ""
                    var hostLabel = ""

                    for (sElem in systemsArr) {
                        val sysObj = sElem as? JsonObject ?: continue
                        val host = sysObj.str("host", "")
                        val isArm64 = host.contains("aarch64", true) || host.contains("arm64", true)
                        val isAll = host.equals("all", true) || host.equals("any", true)
                        if (isArm64 || (isAll && arm64HostUrl.isEmpty())) {
                            if (host.contains("linux", true) || hostLabel.isEmpty() || !hostLabel.contains("linux", true)) {
                                hostLabel = host
                                arm64HostUrl = sysObj.str("url", "")
                                arm64Size = sysObj["size"]?.jsonPrimitive?.longOrNull
                                    ?: sysObj["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                                    ?: 0L
                                arm64Sha = sysObj.str("checksum", "").removePrefix("SHA-256:").trim()
                            }
                        }
                    }

                    if (arm64HostUrl.isNotBlank()) {
                        val id = "$pkgName:$toolName"
                        val existing = parsedTools[id]
                        val newInfo = ToolchainInfo(
                            id = id,
                            name = toolName,
                            targetArch = hostLabel.ifEmpty { "aarch64-linux-gnu" },
                            version = toolVersion,
                            description = "Upstream tool from $pkgName index ($hostLabel)",
                            binaries = inferBinariesForTool(toolName),
                            downloadUrl = arm64HostUrl,
                            sha256 = arm64Sha,
                            sizeBytes = arm64Size,
                        )
                        toolsByVersion["$id@$toolVersion"] = newInfo
                        if (existing == null || compareVersions(toolVersion, existing.version) > 0) {
                            parsedTools[id] = ToolchainInfo(
                                id = id,
                                name = toolName,
                                targetArch = hostLabel.ifEmpty { "aarch64-linux-gnu" },
                                version = toolVersion,
                                description = "Upstream tool from $pkgName index ($hostLabel)",
                                binaries = inferBinariesForTool(toolName),
                                downloadUrl = arm64HostUrl,
                                sha256 = arm64Sha,
                                sizeBytes = arm64Size,
                            )
                        }
                    }
                }
            }
        }

        // A pinned platform must use the tool releases it declares, not the newest ones in the index
        // (otherwise a 3.x core gets 4.x SDK libs / GCC 15 flags).
        for ((pkgId, deps) in platformDeps) {
            if (pkgId !in PLATFORM_POLICIES) continue
            for ((packager, tName, tVer) in deps) {
                val id = "$packager:$tName"
                toolsByVersion["$id@$tVer"]?.let { parsedTools[id] = it }
            }
        }

        return ParsedPackageIndex(
            packages = latestPlatforms.values.map { it.first },
            tools = parsedTools.values.toList(),
        )
    }

    private fun JsonObject.str(key: String, default: String = ""): String =
        this[key]?.jsonPrimitive?.contentOrNull ?: default

    private fun inferBinariesForTool(toolName: String): List<String> = when {
        toolName.contains("avr-gcc", true) -> listOf("avr-gcc", "avr-g++", "avr-ar", "avr-objcopy", "avr-size")
        toolName.contains("avrdude", true) -> listOf("avrdude")
        toolName.equals("esp-x32", true) || toolName.contains("xtensa-esp", true) -> listOf(
            "xtensa-esp32s3-elf-g++",
            "xtensa-esp-elf-g++",
            "xtensa-esp32-elf-g++",
            "xtensa-esp32s3-elf-gcc",
            "xtensa-esp-elf-gcc",
            "xtensa-esp32s3-elf-gcc-ar",
            "xtensa-esp-elf-gcc-ar",
            "xtensa-esp32s3-elf-size",
            "xtensa-esp-elf-size",
        )
        toolName.equals("esp-rv32", true) || toolName.contains("riscv32-esp", true) -> listOf(
            "riscv32-esp-elf-g++",
            "riscv32-esp-elf-gcc",
            "riscv32-esp-elf-gcc-ar",
            "riscv32-esp-elf-size",
        )
        toolName.endsWith("-libs", true) -> listOf(toolName)
        toolName.contains("arm-none-eabi", true) || toolName.contains("pqt-gcc", true) -> listOf("arm-none-eabi-gcc", "arm-none-eabi-g++", "arm-none-eabi-objcopy")
        toolName.contains("esptool", true) -> listOf("esptool", "esptool.py")
        toolName.contains("picotool", true) -> listOf("picotool")
        toolName.contains("cmake", true) -> listOf("cmake")
        toolName.contains("ninja", true) -> listOf("ninja")
        else -> listOf(toolName)
    }

    fun compareVersions(v1: String, v2: String): Int {
        val p1 = v1.split(Regex("[^0-9]+")).mapNotNull { it.toIntOrNull() }
        val p2 = v2.split(Regex("[^0-9]+")).mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(p1.size, p2.size)
        for (i in 0 until maxLen) {
            val a = p1.getOrElse(i) { 0 }
            val b = p2.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return v1.compareTo(v2)
    }
}
