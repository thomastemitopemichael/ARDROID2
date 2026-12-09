package com.example.ardroid.uploader

import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.BuildArtifact
import java.io.File

/**
 * Lists the binaries of the last successful build that can be exported (saved anywhere, shared),
 * including a "merged" ESP32 flash image that contains bootloader + partition table + boot_app0 + app.
 */
object FirmwareExporter {

    class ExportItem(
        val label: String,
        val detail: String,
        val fileName: String,
        val producer: () -> ByteArray,
    )

    fun items(board: BoardSpec?, projectName: String, artifacts: List<BuildArtifact>): List<ExportItem> {
        val safe = projectName.replace(Regex("[^A-Za-z0-9_.-]"), "_").ifBlank { "firmware" }
        val files = artifacts.map { it to File(it.absolutePath) }.filter { it.second.isFile && it.second.length() > 0 }
        if (files.isEmpty()) return emptyList()
        val mcu = board?.mcu?.lowercase().orEmpty()
        val app = files.firstOrNull { it.first.format == "BIN" }?.second
        val boot = files.firstOrNull { it.first.format == "BOOTLOADER" }?.second
        val part = files.firstOrNull { it.first.format == "PARTITIONS" }?.second
        val out = mutableListOf<ExportItem>()

        if (app != null && (boot != null || part != null)) {
            out.add(
                ExportItem(
                    label = "Merged flash image (.bin)",
                    detail = "Everything in one file. Flash it at address 0x0",
                    fileName = "$safe.merged.bin",
                    producer = { buildMerged(mcu, app, boot, part) },
                )
            )
        }
        for ((artifact, file) in files) {
            when (artifact.format) {
                "BIN" -> out.add(
                    ExportItem(
                        label = "Application (.bin)",
                        detail = if (boot != null || part != null) "App only. Flash at 0x10000" else "Raw firmware image",
                        fileName = "$safe.bin",
                        producer = { file.readBytes() },
                    )
                )
                "BOOTLOADER" -> out.add(
                    ExportItem("Bootloader (.bin)", "Flash at 0x${bootloaderOffset(mcu).toString(16)}", "$safe.bootloader.bin") { file.readBytes() }
                )
                "PARTITIONS" -> out.add(
                    ExportItem("Partition table (.bin)", "Flash at 0x8000", "$safe.partitions.bin") { file.readBytes() }
                )
                "ELF" -> out.add(ExportItem("ELF (.elf)", "For debugging / size analysis", "$safe.elf") { file.readBytes() })
                "IHEX" -> out.add(ExportItem("Intel HEX (.hex)", "For avrdude / programmers", "$safe.hex") { file.readBytes() })
                "UF2" -> out.add(ExportItem("UF2 (.uf2)", "Copy to the board's USB drive", "$safe.uf2") { file.readBytes() })
                else -> out.add(ExportItem(artifact.fileName, artifact.summary, "$safe.${file.extension.ifBlank { "bin" }}") { file.readBytes() })
            }
        }
        return out
    }

    private fun bootloaderOffset(mcu: String): Int = when (mcu) {
        "esp32", "esp32s2" -> 0x1000
        "esp32p4" -> 0x2000
        else -> 0x0
    }

    /** Same layout esptool's merge_bin produces: every image at its flash address, gaps filled with 0xFF, starting at 0x0. */
    private fun buildMerged(mcu: String, app: File, boot: File?, part: File?): ByteArray {
        val images = mutableListOf<Pair<Int, ByteArray>>()
        var appOffset = 0x10000
        var otaOffset = 0xE000
        boot?.let { images.add(bootloaderOffset(mcu) to it.readBytes()) }
        if (part != null) {
            val bytes = part.readBytes()
            images.add(0x8000 to bytes)
            val table = EspImageValidator.parsePartitionTable(bytes)
            if (table.error == null) {
                val apps = table.entries.filter { it.type == 0 }
                val first = apps.filter { it.subtype == 0x00 }.minByOrNull { it.offset }
                    ?: apps.filter { it.subtype == 0x10 }.minByOrNull { it.offset }
                    ?: apps.minByOrNull { it.offset }
                first?.let { appOffset = it.offset.toInt() }
                table.entries.firstOrNull { it.type == 1 && it.subtype == 0x00 }?.let { otaOffset = it.offset.toInt() }
            }
        }
        File(app.parentFile, "boot_app0.bin").takeIf { it.isFile && it.length() > 0 }?.let { images.add(otaOffset to it.readBytes()) }
        images.add(appOffset to app.readBytes())
        val end = images.maxOf { it.first + it.second.size }
        val merged = ByteArray(end)
        java.util.Arrays.fill(merged, 0xFF.toByte())
        for ((offset, data) in images) System.arraycopy(data, 0, merged, offset, data.size)
        return merged
    }
}
