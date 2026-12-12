package com.example.ardroid.toolchain

import android.content.Context
import android.system.Os
import java.io.File
import java.util.zip.ZipInputStream

/** Xtensa and AVR compilers shipped in the APK: programs in nativeLibraryDir, data unpacked from assets. */
object BundledToolchain {
    fun root(context: Context) = File(context.filesDir, "xtensa-bundled")

    fun install(context: Context): File? = unpack(context, "xtensa", "libxt_cc1plus.so")

    fun installAvr(context: Context): File? = unpack(context, "avr", "libavr_cc1plus.so")

    /** RISC-V GCC (CH32V): bin/riscv32-unknown-elf-gcc and friends as libriscv_*.so, libgcc and ch32fun from riscv-data.zip. */
    fun installRiscv(context: Context): File? = unpack(context, "riscv", "libriscv_cc1.so")

    /** SDCC (STM8): bin/sdcc, sdcpp, sdasstm8, sdldstm8 as libsdcc_*.so, headers and libs from sdcc-data.zip. */
    fun installSdcc(context: Context): File? = unpack(context, "sdcc", "libsdcc_sdcc.so")

    @Synchronized
    private fun unpack(context: Context, name: String, probeLib: String): File? {
        val assets = context.assets
        if (assets.list("")?.contains("$name-map.txt") != true) return null
        val nativeDir = context.applicationInfo.nativeLibraryDir
        if (!File(nativeDir, probeLib).exists()) return null
        val root = File(context.filesDir, "$name-bundled")
        val marker = File(root, ".installed")
        // nativeLibraryDir changes on every app update, so links are rebuilt then.
        if (marker.exists() && marker.readText() == nativeDir) return root
        root.deleteRecursively()
        root.mkdirs()
        val base = root.canonicalPath + File.separator
        ZipInputStream(assets.open("$name-data.zip").buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(root, entry.name)
                require(out.canonicalPath.startsWith(base)) { "Bad zip entry" }
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                }
            }
        }
        assets.open("$name-map.txt").bufferedReader().forEachLine { line ->
            val (path, lib) = line.split(" ")
            val link = File(root, path)
            link.parentFile?.mkdirs()
            Os.symlink("$nativeDir/$lib", link.absolutePath)
        }
        marker.writeText(nativeDir)
        return root
    }
}
