package com.example.ardroid.toolchain

import android.content.Context
import android.system.Os
import java.io.File
import java.util.zip.ZipInputStream

/** Xtensa compiler shipped in the APK: programs in nativeLibraryDir, data unpacked from assets. */
object BundledToolchain {
    fun root(context: Context) = File(context.filesDir, "xtensa-bundled")

    @Synchronized
    fun install(context: Context): File? {
        val assets = context.assets
        if (assets.list("")?.contains("xtensa-map.txt") != true) return null
        val nativeDir = context.applicationInfo.nativeLibraryDir
        if (!File(nativeDir, "libxt_cc1plus.so").exists()) return null
        val root = root(context)
        val marker = File(root, ".installed")
        // nativeLibraryDir changes on every app update, so links are rebuilt then.
        if (marker.exists() && marker.readText() == nativeDir) return root
        root.deleteRecursively()
        root.mkdirs()
        val base = root.canonicalPath + File.separator
        ZipInputStream(assets.open("xtensa-data.zip").buffered()).use { zip ->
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
        assets.open("xtensa-map.txt").bufferedReader().forEachLine { line ->
            val (path, lib) = line.split(" ")
            val link = File(root, path)
            link.parentFile?.mkdirs()
            Os.symlink("$nativeDir/$lib", link.absolutePath)
        }
        marker.writeText(nativeDir)
        return root
    }
}
