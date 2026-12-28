package com.example.ardroid.project

import com.example.ardroid.core.model.PlatformFamily
import com.example.ardroid.core.model.ProjectBuildSystem
import com.example.ardroid.core.model.ProjectFileItem
import com.example.ardroid.storage.ProjectDao
import com.example.ardroid.storage.ProjectEntity
import com.example.ardroid.storage.WorkspaceStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class ProjectManager(
    private val projectDao: ProjectDao,
    private val storage: WorkspaceStorageManager,
) {
    val projectsFlow: Flow<List<ProjectEntity>> = projectDao.observeAll()

    suspend fun ensureStarterProjectsIfEmpty() = withContext(Dispatchers.IO) {
        // Only create starter workspace project on very first launch if directory is empty
        val existingDirs = storage.projectsDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        if (existingDirs.isEmpty()) {
            createProject(
                name = "Blink_AVR",
                family = PlatformFamily.ARDUINO_AVR,
                buildSystem = ProjectBuildSystem.ARDUINO_SKETCH,
                boardId = "arduino:avr:uno",
            )
        }
    }

    suspend fun createProject(
        name: String,
        family: PlatformFamily,
        buildSystem: ProjectBuildSystem,
        boardId: String,
    ): ProjectEntity = withContext(Dispatchers.IO) {
        val sanitized = name.trim().replace(Regex("[^A-Za-z0-9_\\-]"), "_").ifEmpty { "Sketch" }
        val id = "${sanitized}_${UUID.randomUUID().toString().take(6)}"
        val projectRoot = File(storage.projectsDir, id).apply { mkdirs() }

        val activeFile = when (buildSystem) {
            ProjectBuildSystem.ARDUINO_SKETCH -> {
                val mainName = "$sanitized.ino"
                val code = when (family) {
                    PlatformFamily.ARDUINO_AVR -> """
                        |// ARDROID Arduino AVR Sketch
                        |// Target Board: $boardId
                        |
                        |const uint8_t STATUS_LED = LED_BUILTIN;
                        |unsigned long lastToggleMs = 0;
                        |bool ledState = false;
                        |
                        |void printHeartbeat(bool state);
                        |
                        |void setup() {
                        |    pinMode(STATUS_LED, OUTPUT);
                        |    Serial.begin(115200);
                        |    Serial.println("ARDROID AVR firmware initialized");
                        |}
                        |
                        |void loop() {
                        |    unsigned long now = millis();
                        |    if (now - lastToggleMs >= 500) {
                        |        lastToggleMs = now;
                        |        ledState = !ledState;
                        |        digitalWrite(STATUS_LED, ledState ? HIGH : LOW);
                        |        printHeartbeat(ledState);
                        |    }
                        |}
                        |
                        |void printHeartbeat(bool state) {
                        |    Serial.print("LED=");
                        |    Serial.println(state ? "HIGH" : "LOW");
                        |}
                    """.trimMargin()
                    PlatformFamily.ESP32 -> """
                        |#include <Arduino.h>
                        |
                        |#ifndef LED_BUILTIN
                        |#define LED_BUILTIN 2
                        |#endif
                        |
                        |void setup() {
                        |    pinMode(LED_BUILTIN, OUTPUT);
                        |    Serial.begin(115200);
                        |    delay(100);
                        |    Serial.printf("ESP32 Chip: %s Rev %d (%d cores)\n",
                        |                  ESP.getChipModel(), ESP.getChipRevision(), ESP.getChipCores());
                        |}
                        |
                        |void loop() {
                        |    digitalWrite(LED_BUILTIN, HIGH);
                        |    delay(250);
                        |    digitalWrite(LED_BUILTIN, LOW);
                        |    delay(750);
                        |    Serial.printf("Free Heap: %u bytes\n", ESP.getFreeHeap());
                        |}
                    """.trimMargin()
                    PlatformFamily.CH32V -> """
                        |// CH32V projects use the "CH32V C (ch32fun)" build system, not Arduino sketches.
                        |void setup() {}
                        |void loop() {}
                    """.trimMargin()
                    PlatformFamily.STM8 -> """
                        |// STM8 projects use the "STM8 C (SDCC)" build system, not Arduino sketches.
                        |void setup() {}
                        |void loop() {}
                    """.trimMargin()
                    PlatformFamily.RP_PICO, PlatformFamily.RP_PICO2 -> """
                        |#include <Arduino.h>
                        |
                        |void setup() {
                        |    pinMode(LED_BUILTIN, OUTPUT);
                        |    Serial.begin(115200);
                        |    Serial.println("Raspberry Pi Pico ready");
                        |}
                        |
                        |void loop() {
                        |    digitalWrite(LED_BUILTIN, !digitalRead(LED_BUILTIN));
                        |    delay(500);
                        |}
                    """.trimMargin()
                }
                File(projectRoot, mainName).writeText(code)
                File(projectRoot, "board_config.h").writeText(
                    """
                    |#pragma once
                    |
                    |#define ARDROID_TARGET_BOARD "$boardId"
                    |#define ARDROID_SERIAL_BAUD 115200
                    """.trimMargin()
                )
                mainName
            }
            ProjectBuildSystem.ESP_IDF_CMAKE -> {
                val mainDir = File(projectRoot, "main").apply { mkdirs() }
                File(projectRoot, "CMakeLists.txt").writeText(
                    """
                    |cmake_minimum_required(VERSION 3.16)
                    |include(${'$'}ENV{IDF_PATH}/tools/cmake/project.cmake)
                    |project($sanitized)
                    """.trimMargin()
                )
                File(mainDir, "CMakeLists.txt").writeText(
                    """
                    |idf_component_register(SRCS "main.c"
                    |                       INCLUDE_DIRS ".")
                    """.trimMargin()
                )
                File(mainDir, "main.c").writeText(
                    """
                    |#include <stdio.h>
                    |#include "freertos/FreeRTOS.h"
                    |#include "freertos/task.h"
                    |#include "esp_chip_info.h"
                    |
                    |void app_main(void) {
                    |    esp_chip_info_t info;
                    |    esp_chip_info(&info);
                    |    printf("ESP-IDF running on %d cores\n", info.cores);
                    |    while (1) {
                    |        vTaskDelay(pdMS_TO_TICKS(1000));
                    |    }
                    |}
                    """.trimMargin()
                )
                File(projectRoot, "sdkconfig.defaults").writeText(
                    """
                    |CONFIG_IDF_TARGET="esp32"
                    |CONFIG_ESP_MAIN_TASK_STACK_SIZE=4096
                    """.trimMargin()
                )
                "main/main.c"
            }
            ProjectBuildSystem.SDCC_C -> {
                File(projectRoot, "main.c").writeText(
                    """
                    |// ARDROID STM8 blink (SDCC). Target: $boardId
                    |// LED on PB5 (typical STM8S103F3 / STM8S003F3 breakout board, active low).
                    |#include <stdint.h>
                    |
                    |#define CLK_CKDIVR (*(volatile uint8_t *)0x50C6)
                    |#define PB_ODR     (*(volatile uint8_t *)0x5005)
                    |#define PB_DDR     (*(volatile uint8_t *)0x5007)
                    |#define PB_CR1     (*(volatile uint8_t *)0x5008)
                    |#define LED_BIT    5
                    |
                    |static void delay(volatile uint16_t n) {
                    |    while (n--) {
                    |        volatile uint16_t i = 800;
                    |        while (i--) { }
                    |    }
                    |}
                    |
                    |void main(void) {
                    |    CLK_CKDIVR = 0x00;            // HSI at full 16 MHz
                    |    PB_DDR |= (1 << LED_BIT);     // PB5 output
                    |    PB_CR1 |= (1 << LED_BIT);     // push-pull
                    |    while (1) {
                    |        PB_ODR ^= (1 << LED_BIT);
                    |        delay(500);
                    |    }
                    |}
                    """.trimMargin()
                )
                "main.c"
            }
            ProjectBuildSystem.CH32FUN_C -> {
                File(projectRoot, "funconfig.h").writeText(
                    """
                    |#ifndef _FUNCONFIG_H
                    |#define _FUNCONFIG_H
                    |
                    |#define ${com.example.ardroid.compiler.Ch32vTargets.targetMcuName(boardId.substringAfterLast(':'))} 1
                    |
                    |#endif
                    """.trimMargin() + "\n"
                )
                File(projectRoot, "main.c").writeText(
                    """
                    |// ARDROID CH32V blink (ch32fun). Target: $boardId
                    |// Change the pin to match your board's LED.
                    |#include "ch32fun.h"
                    |
                    |int main() {
                    |    SystemInit();
                    |    funGpioInitAll();
                    |    funPinMode(PD6, GPIO_Speed_10MHz | GPIO_CNF_OUT_PP);
                    |    while (1) {
                    |        funDigitalWrite(PD6, FUN_HIGH);
                    |        Delay_Ms(250);
                    |        funDigitalWrite(PD6, FUN_LOW);
                    |        Delay_Ms(250);
                    |    }
                    |}
                    """.trimMargin() + "\n"
                )
                "main.c"
            }
            ProjectBuildSystem.PICO_SDK_CMAKE -> {
                val mcuTarget = if (family == PlatformFamily.RP_PICO2) "rp2350" else "rp2040"
                val boardFlag = if (family == PlatformFamily.RP_PICO2) "pico2" else "pico"
                File(projectRoot, "CMakeLists.txt").writeText(
                    """
                    |cmake_minimum_required(VERSION 3.13)
                    |set(PICO_BOARD $boardFlag)
                    |set(PICO_PLATFORM $mcuTarget)
                    |include(pico_sdk_import.cmake)
                    |project($sanitized C CXX ASM)
                    |set(CMAKE_C_STANDARD 11)
                    |set(CMAKE_CXX_STANDARD 17)
                    |pico_sdk_init()
                    |
                    |add_executable($sanitized main.c)
                    |target_link_libraries($sanitized pico_stdlib)
                    |pico_enable_stdio_usb($sanitized 1)
                    |pico_enable_stdio_uart($sanitized 0)
                    |pico_add_extra_outputs($sanitized)
                    """.trimMargin()
                )
                File(projectRoot, "main.c").writeText(
                    """
                    |#include <stdio.h>
                    |#include "pico/stdlib.h"
                    |
                    |int main(void) {
                    |    stdio_init_all();
                    |#ifdef PICO_DEFAULT_LED_PIN
                    |    gpio_init(PICO_DEFAULT_LED_PIN);
                    |    gpio_set_dir(PICO_DEFAULT_LED_PIN, GPIO_OUT);
                    |#endif
                    |    while (true) {
                    |#ifdef PICO_DEFAULT_LED_PIN
                    |        gpio_put(PICO_DEFAULT_LED_PIN, 1);
                    |        sleep_ms(250);
                    |        gpio_put(PICO_DEFAULT_LED_PIN, 0);
                    |#endif
                    |        printf("Pico heartbeat\n");
                    |        sleep_ms(750);
                    |    }
                    |    return 0;
                    |}
                    """.trimMargin()
                )
                "main.c"
            }
        }

        val entity = ProjectEntity(
            id = id,
            name = sanitized,
            rootPath = projectRoot.absolutePath,
            platformFamily = family.name,
            buildSystem = buildSystem.name,
            targetBoardId = boardId,
            activeFileRelativePath = activeFile,
        )
        projectDao.upsert(entity)
        entity
    }

    suspend fun getProject(id: String): ProjectEntity? = projectDao.getById(id)

    suspend fun renameProject(project: ProjectEntity, newName: String): ProjectEntity =
        withContext(Dispatchers.IO) {
            val clean = newName.trim().replace(Regex("[^A-Za-z0-9_\\-]"), "_").ifEmpty { project.name }
            val updated = project.copy(name = clean, updatedAt = System.currentTimeMillis())
            projectDao.upsert(updated)
            updated
        }

    suspend fun duplicateProject(project: ProjectEntity): ProjectEntity =
        withContext(Dispatchers.IO) {
            val newName = "${project.name}_copy"
            val newId = "${newName}_${UUID.randomUUID().toString().take(6)}"
            val srcDir = File(project.rootPath)
            val dstDir = File(storage.projectsDir, newId)
            if (srcDir.exists()) {
                srcDir.copyRecursively(dstDir, overwrite = true)
            } else {
                dstDir.mkdirs()
            }
            val copy = project.copy(
                id = newId,
                name = newName,
                rootPath = dstDir.absolutePath,
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
            )
            projectDao.upsert(copy)
            copy
        }

    suspend fun deleteProject(project: ProjectEntity) = withContext(Dispatchers.IO) {
        File(project.rootPath).deleteRecursively()
        projectDao.deleteById(project.id)
    }

    suspend fun updateTargetBoard(project: ProjectEntity, boardId: String, family: PlatformFamily): ProjectEntity =
        withContext(Dispatchers.IO) {
            val updated = project.copy(
                targetBoardId = boardId,
                platformFamily = family.name,
                buildSystem = buildSystemFor(family, project.buildSystem).name,
                updatedAt = System.currentTimeMillis(),
            )
            projectDao.upsert(updated)
            updated
        }

    private fun buildSystemFor(family: PlatformFamily, current: String): ProjectBuildSystem = when (family) {
        PlatformFamily.STM8 -> ProjectBuildSystem.SDCC_C
        PlatformFamily.CH32V -> ProjectBuildSystem.CH32FUN_C
        PlatformFamily.ESP32 ->
            if (current == ProjectBuildSystem.ESP_IDF_CMAKE.name) ProjectBuildSystem.ESP_IDF_CMAKE else ProjectBuildSystem.ARDUINO_SKETCH
        PlatformFamily.RP_PICO, PlatformFamily.RP_PICO2 ->
            if (current == ProjectBuildSystem.PICO_SDK_CMAKE.name) ProjectBuildSystem.PICO_SDK_CMAKE else ProjectBuildSystem.ARDUINO_SKETCH
        PlatformFamily.ARDUINO_AVR -> ProjectBuildSystem.ARDUINO_SKETCH
    }

    /** Changing board does not convert source code; say so when the new build system has nothing to compile. */
    fun missingSourceWarning(project: ProjectEntity): String? {
        val files = File(project.rootPath).walkTopDown().filter { it.isFile }.map { it.extension.lowercase() }.toSet()
        return when (project.buildSystem) {
            ProjectBuildSystem.SDCC_C.name, ProjectBuildSystem.CH32FUN_C.name ->
                if ("c" !in files) "This board needs .c source files; .ino sketches are not converted" else null
            ProjectBuildSystem.ARDUINO_SKETCH.name ->
                if ("ino" !in files && "cpp" !in files) "This board needs an .ino or .cpp file" else null
            else -> null
        }
    }

    suspend fun updateCustomBuildFlags(project: ProjectEntity, flags: String): ProjectEntity =
        withContext(Dispatchers.IO) {
            val updated = project.copy(
                customBuildFlags = flags,
                updatedAt = System.currentTimeMillis(),
            )
            projectDao.upsert(updated)
            updated
        }

    suspend fun listProjectFiles(project: ProjectEntity): List<ProjectFileItem> =
        withContext(Dispatchers.IO) {
            val root = File(project.rootPath)
            if (!root.exists()) return@withContext emptyList()
            val base = root.canonicalPath
            root.walkTopDown()
                .filter { it != root && !it.name.startsWith(".") }
                .map { f ->
                    val rel = f.canonicalPath.removePrefix(base).trimStart(File.separatorChar)
                    ProjectFileItem(
                        relativePath = rel,
                        name = f.name,
                        isDirectory = f.isDirectory,
                        sizeBytes = if (f.isFile) f.length() else 0L,
                        lastModified = f.lastModified(),
                    )
                }
                .sortedWith(compareBy<ProjectFileItem> { !it.isDirectory }.thenBy { it.relativePath.lowercase() })
                .toList()
        }

    suspend fun readFile(project: ProjectEntity, relativePath: String): String =
        withContext(Dispatchers.IO) {
            val file = resolveSafeFile(project, relativePath)
            if (file.exists() && file.isFile) file.readText() else ""
        }

    suspend fun writeFile(project: ProjectEntity, relativePath: String, content: String) =
        withContext(Dispatchers.IO) {
            val file = resolveSafeFile(project, relativePath)
            file.parentFile?.mkdirs()
            file.writeText(content)
            projectDao.upsert(
                project.copy(
                    activeFileRelativePath = relativePath,
                    updatedAt = System.currentTimeMillis(),
                )
            )
        }

    suspend fun createFileOrFolder(
        project: ProjectEntity,
        relativePath: String,
        isDirectory: Boolean,
        initialContent: String = "",
    ): ProjectFileItem = withContext(Dispatchers.IO) {
        val target = resolveSafeFile(project, relativePath)
        if (isDirectory) {
            target.mkdirs()
        } else {
            target.parentFile?.mkdirs()
            if (!target.exists()) {
                target.writeText(initialContent)
            }
        }
        ProjectFileItem(
            relativePath = relativePath.trimStart('/'),
            name = target.name,
            isDirectory = isDirectory,
            sizeBytes = if (isDirectory) 0L else target.length(),
            lastModified = target.lastModified(),
        )
    }

    suspend fun deleteFile(project: ProjectEntity, relativePath: String): Boolean =
        withContext(Dispatchers.IO) {
            val target = resolveSafeFile(project, relativePath)
            if (target.exists()) target.deleteRecursively() else false
        }

    suspend fun exportProjectZip(project: ProjectEntity, outputStream: OutputStream) {
        storage.zipDirectoryToStream(File(project.rootPath), outputStream)
    }

    suspend fun importProjectZip(name: String, inputStream: InputStream, boardOverride: String? = null): ProjectEntity =
        withContext(Dispatchers.IO) {
            val clean = name.trim().replace(Regex("[^A-Za-z0-9_\\-]"), "_").ifEmpty { "Imported" }
            val id = "${clean}_${UUID.randomUUID().toString().take(6)}"
            val destDir = File(storage.projectsDir, id)
            storage.unzipStreamToDirectory(inputStream, destDir)

            // Zips from GitHub etc. wrap everything in one folder ("repo-main/"): use that folder as the project root.
            var projectRoot = destDir
            while (true) {
                val kids = projectRoot.listFiles()?.filter { !it.name.startsWith(".") && it.name != "__MACOSX" } ?: break
                if (kids.size == 1 && kids[0].isDirectory) projectRoot = kids[0] else break
            }

            val skipDirNames = setOf(".git", ".github", ".pio", ".vscode", "node_modules", "examples", "example", "test", "tests")
            val allFiles = projectRoot.walkTopDown()
                .onEnter { d -> d == projectRoot || d.name !in skipDirNames }
                .filter { it.isFile }
                .toList()
            val sourceExts = setOf("ino", "cpp", "c", "h", "hpp")
            val hasPicoCmake = allFiles.any { it.name == "CMakeLists.txt" && it.readText().contains("pico_sdk_init") }
            val hasEspIdfCmake = allFiles.any { it.name == "CMakeLists.txt" && it.readText().contains("idf_component_register") }
            // A ch32fun project: funconfig.h next to the sources, or sources that include ch32fun.h.
            val looksCh32v = allFiles.any { it.name == "funconfig.h" } ||
                allFiles.any { it.extension.equals("c", true) && it.readText().take(20_000).contains("ch32fun.h") }
            val ch32vText = allFiles.filter { it.name == "funconfig.h" || it.name.equals("Makefile", true) }.joinToString("\n") { it.readText() }
            val ch32vBoardId = "ch32v:ch32fun:" + (com.example.ardroid.compiler.Ch32vTargets.all
                .firstOrNull { t -> Regex(t.family, RegexOption.IGNORE_CASE).containsMatchIn(ch32vText) }?.prefix ?: "ch32v003f4p6")
            val looksStm8 = !looksCh32v && allFiles.none { it.extension.lowercase() in setOf("ino", "cpp") } &&
                allFiles.filter { it.extension.lowercase() in setOf("c", "h") }.take(80).any {
                    Regex("""#\s*include\s*[<"]stm8\w*\.h[>"]|\b__interrupt\b|ARDROID STM8""").containsMatchIn(it.readText().take(20_000))
                }
            val stm8Text = allFiles.filter { it.extension.lowercase() in setOf("c", "h") || it.name.equals("Makefile", true) }
                .take(80).joinToString("\n") { it.readText().take(20_000) }.lowercase()
            val stm8BoardId = "stm8:sdcc:" + when {
                "stm8s105" in stm8Text -> "stm8s105k4"
                "stm8s003" in stm8Text -> "stm8s003f3"
                else -> "stm8s103f3"
            }
            val firstSource = allFiles.firstOrNull { it.extension.equals("ino", true) }
                ?: allFiles.firstOrNull { it.name.equals("main.cpp", true) }
                ?: allFiles.firstOrNull { it.extension.lowercase() == "cpp" }
                ?: allFiles.firstOrNull { it.extension.lowercase() in sourceExts }
            val wantsC = looksCh32v || looksStm8 || boardOverride?.substringBefore(':') in setOf("ch32v", "stm8")
            val mainC = if (wantsC) allFiles.firstOrNull { it.extension.equals("c", true) && Regex("""\b(int|void)\s+main\s*\(""").containsMatchIn(it.readText()) } else null
            val relMain = (mainC ?: firstSource)?.canonicalPath
                ?.removePrefix(projectRoot.canonicalPath)
                ?.trimStart(File.separatorChar)
                ?: allFiles.firstOrNull()?.name ?: "main.ino"

            // ESP32 hints: platformio.ini, sdkconfig, or ESP32-only headers (WiFi.h, esp_*.h, FreeRTOS, BLE ...)
            val pioText = File(projectRoot, "platformio.ini").takeIf { it.isFile }?.readText().orEmpty().lowercase()
            val sourceSample = allFiles.filter { it.extension.lowercase() in sourceExts }.take(80)
                .joinToString("\n") { it.readText().take(20_000) }
            val esp32Headers = Regex(
                """#\s*include\s*[<"](WiFi|WiFiClient|WiFiClientSecure|WebServer|AsyncTCP|ESPAsyncWebServer|HTTPClient|ESPmDNS|BluetoothSerial|BLEDevice|SPIFFS|LittleFS|Preferences|Update|esp_[A-Za-z0-9_]+|freertos/[A-Za-z_]+|driver/[A-Za-z_]+)\.h[>"]"""
            )
            val looksEsp32 = pioText.contains("espressif32") || pioText.contains("esp32") ||
                File(projectRoot, "sdkconfig").isFile || esp32Headers.containsMatchIn(sourceSample)
            val esp32BoardId = when {
                pioText.contains("s3") -> "esp32:esp32:esp32s3"
                pioText.contains("c3") -> "esp32:esp32:esp32c3"
                pioText.contains("c6") -> "esp32:esp32:esp32c6"
                pioText.contains("s2") -> "esp32:esp32:esp32s2"
                else -> "esp32:esp32:esp32"
            }

            val (family, buildSystem, boardId) = when {
                looksCh32v && !hasPicoCmake && !hasEspIdfCmake ->
                    Triple(PlatformFamily.CH32V, ProjectBuildSystem.CH32FUN_C, ch32vBoardId)
                looksStm8 && !hasPicoCmake && !hasEspIdfCmake ->
                    Triple(PlatformFamily.STM8, ProjectBuildSystem.SDCC_C, stm8BoardId)
                hasPicoCmake -> Triple(PlatformFamily.RP_PICO, ProjectBuildSystem.PICO_SDK_CMAKE, "rp2040:rp2040:rpipico")
                hasEspIdfCmake -> Triple(PlatformFamily.ESP32, ProjectBuildSystem.ESP_IDF_CMAKE, esp32BoardId)
                looksEsp32 -> Triple(PlatformFamily.ESP32, ProjectBuildSystem.ARDUINO_SKETCH, esp32BoardId)
                else -> Triple(PlatformFamily.ARDUINO_AVR, ProjectBuildSystem.ARDUINO_SKETCH, "arduino:avr:uno")
            }

            val chosenFamily = when (boardOverride?.substringBefore(':')) {
                "arduino" -> PlatformFamily.ARDUINO_AVR
                "esp32" -> PlatformFamily.ESP32
                "rp2040" -> PlatformFamily.RP_PICO
                "ch32v" -> PlatformFamily.CH32V
                "stm8" -> PlatformFamily.STM8
                else -> family
            }
            val chosenSystem = when {
                chosenFamily == family -> buildSystem
                chosenFamily == PlatformFamily.CH32V -> ProjectBuildSystem.CH32FUN_C
                chosenFamily == PlatformFamily.STM8 -> ProjectBuildSystem.SDCC_C
                else -> ProjectBuildSystem.ARDUINO_SKETCH
            }

            val entity = ProjectEntity(
                id = id,
                name = clean,
                rootPath = projectRoot.absolutePath,
                platformFamily = chosenFamily.name,
                buildSystem = chosenSystem.name,
                targetBoardId = boardOverride ?: boardId,
                activeFileRelativePath = relMain,
            )
            projectDao.upsert(entity)
            entity
        }

    private fun resolveSafeFile(project: ProjectEntity, relativePath: String): File {
        val root = File(project.rootPath)
        val candidate = File(root, relativePath.trimStart('/'))
        val rootCanon = root.canonicalPath
        val candCanon = candidate.canonicalPath
        if (candCanon != rootCanon && !candCanon.startsWith(rootCanon + File.separator)) {
            throw SecurityException("Path escapes project directory: $relativePath")
        }
        return candidate
    }
}
