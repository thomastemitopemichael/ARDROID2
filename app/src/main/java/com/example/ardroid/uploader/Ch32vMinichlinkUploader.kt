package com.example.ardroid.uploader

import android.content.Context
import com.example.ardroid.ch32v.MinichlinkArgs
import com.example.ardroid.ch32v.MinichlinkRunner
import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.BuildArtifact
import com.example.ardroid.usb.UsbSerialManager
import java.io.File

/** Flashes a CH32V through a WCH-LinkE with the bundled minichlink (the .bin build output, then reboot). */
class Ch32vMinichlinkUploader(context: Context, usbManager: UsbSerialManager) {
    private val runner = MinichlinkRunner(context, usbManager)

    suspend fun upload(
        board: BoardSpec,
        artifact: BuildArtifact,
        allArtifacts: List<BuildArtifact>,
        deviceId: Int,
        emit: (String, Float?) -> Unit,
    ): UploadResult {
        val log = StringBuilder()
        fun say(line: String, pct: Float? = null) { log.appendLine(line); emit(line, pct) }

        val bin = (allArtifacts + artifact).firstOrNull { it.format == "BIN" || it.fileName.endsWith(".bin", true) }
            ?.let { File(it.absolutePath) }
            ?: File(artifact.absolutePath).let { f -> File(f.parentFile, f.nameWithoutExtension + ".bin") }
        if (!bin.exists() || bin.length() == 0L) {
            return UploadResult(false, "No .bin file for this build. Build the project again.", log.toString())
        }
        val flashLimit = board.flashKb * 1024L
        if (bin.length() > flashLimit) {
            return UploadResult(false, "Firmware is ${bin.length()} bytes but ${board.name} has only $flashLimit bytes of flash.", log.toString())
        }
        say("Flashing ${bin.name} (${bin.length()} bytes) with minichlink", 0.1f)
        val result = runner.run(deviceId, MinichlinkArgs.flash(bin.absolutePath)) { say(it) }
        return result.fold(
            onSuccess = { r ->
                if (r.ok) {
                    say("Done", 1.0f)
                    UploadResult(true, "Flashed ${bin.length()} bytes to ${board.name}", log.toString(), bin.length().toInt())
                } else {
                    UploadResult(false, "minichlink failed (exit ${r.exitCode}). Check the wiring: SWIO to the chip's SWIO pin, shared GND, and power.", log.toString())
                }
            },
            onFailure = { UploadResult(false, it.message ?: "Could not start minichlink", log.toString()) },
        )
    }
}
