package com.example.ardroid.ch32v

import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream

/** A child process started with the WCH-LinkE USB descriptor inherited (see spawn_fd.cpp). */
class SpawnedProcess internal constructor(
    val pid: Int,
    private val outPfd: ParcelFileDescriptor,
    private val inPfd: ParcelFileDescriptor,
) {
    val output: InputStream = FileInputStream(outPfd.fileDescriptor)
    private val input = FileOutputStream(inPfd.fileDescriptor)

    /** Keeps stdin open and empty; programs that read the keyboard (minichlink -T) then wait instead of quitting. */
    fun writeInput(text: String) { runCatching { input.write(text.toByteArray()); input.flush() } }

    fun waitFor(): Int = FdSpawn.nativeWait(pid)
    fun kill() = FdSpawn.nativeKill(pid, 15)
    fun killHard() = FdSpawn.nativeKill(pid, 9)
    fun close() { runCatching { outPfd.close() }; runCatching { inPfd.close() } }
}

object FdSpawn {
    init { System.loadLibrary("ardroid_native") }

    @JvmStatic internal external fun nativeSpawn(exe: String, args: Array<String>, env: Array<String>, usbFd: Int, workDir: String): IntArray
    @JvmStatic internal external fun nativeWait(pid: Int): Int
    @JvmStatic internal external fun nativeKill(pid: Int, sig: Int)

    fun spawn(exe: File, args: List<String>, env: Map<String, String>, usbFd: Int, workDir: File): Result<SpawnedProcess> {
        val r = nativeSpawn(exe.absolutePath, args.toTypedArray(), env.map { "${it.key}=${it.value}" }.toTypedArray(), usbFd, workDir.absolutePath)
        if (r.size < 3) return Result.failure(IllegalStateException("Could not start ${exe.name} (error ${-r[0]})"))
        return Result.success(SpawnedProcess(r[0], ParcelFileDescriptor.adoptFd(r[1]), ParcelFileDescriptor.adoptFd(r[2])))
    }
}
