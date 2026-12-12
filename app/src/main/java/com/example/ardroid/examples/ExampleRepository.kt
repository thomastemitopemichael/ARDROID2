package com.example.ardroid.examples

import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.PlatformFamily
import com.example.ardroid.storage.WorkspaceStorageManager
import java.io.File

/** One example sketch: either built into the app ([code]) or found on disk ([folder]). */
data class ExampleSketch(
    val group: String,
    val name: String,
    val code: String? = null,
    val folder: File? = null,
) {
    /** Main file text plus any sibling .h/.cpp/.c/.ino files that belong to the example. */
    fun files(): Map<String, String> {
        if (code != null) return mapOf("$name.ino" to code)
        val dir = folder ?: return emptyMap()
        val out = linkedMapOf<String, String>()
        val exts = setOf("ino", "pde", "h", "hpp", "cpp", "c", "S", "txt", "json")
        dir.walkTopDown().maxDepth(3).filter { it.isFile && it.extension in exts }.forEach { f ->
            runCatching { out[f.relativeTo(dir).path] = f.readText() }
        }
        // The main sketch keeps the project name; make sure there is exactly one .ino named like the example.
        return out
    }
}

data class ExampleGroup(val title: String, val items: List<ExampleSketch>)

/**
 * Examples for the active board, like ArduinoDroid's "Examples" menu: a built-in "Basics" set plus every
 * example that ships inside the installed board package and installed libraries.
 */
class ExampleRepository(private val storage: WorkspaceStorageManager) {

    fun groupsFor(board: BoardSpec?): List<ExampleGroup> {
        if (board?.family == PlatformFamily.STM8) {
            return BuiltInExamples.stm8().groupBy { it.group }.map { (name, list) -> ExampleGroup(name, list) }
        }
        if (board?.family == PlatformFamily.CH32V) {
            return BuiltInExamples.ch32v().groupBy { it.group }.map { (name, list) -> ExampleGroup(name, list) }
        }
        val groups = mutableListOf<ExampleGroup>()
        groups.add(ExampleGroup("01.Basics", BuiltInExamples.basics(board)))
        groups.add(ExampleGroup("02.Digital & Analog", BuiltInExamples.io(board)))
        groups.add(ExampleGroup("03.Communication", BuiltInExamples.communication(board)))
        if (board?.family == PlatformFamily.ESP32) {
            groups.add(ExampleGroup("ESP32 built-in", BuiltInExamples.esp32(board)))
        }
        if (board != null) {
            val pkgDir = File(storage.packagesDir, board.packageId.replace(":", "_"))
            groups.addAll(scanLibraries(pkgDir, "${board.packageId.substringAfter(':').uppercase()} core: ", maxDepth = 6))
        }
        groups.addAll(scanLibraries(storage.librariesDir, "Library: ", maxDepth = 3))
        return groups.filter { it.items.isNotEmpty() }
    }

    /** Finds `<lib>/examples/<Name>/<Name>.ino` and `<lib>/examples/<Name>.ino`. */
    private fun scanLibraries(root: File, prefix: String, maxDepth: Int): List<ExampleGroup> {
        if (!root.isDirectory) return emptyList()
        val byLib = linkedMapOf<String, MutableList<ExampleSketch>>()
        val exampleDirs = root.walkTopDown().maxDepth(maxDepth + 2)
            .onEnter { it.name != ".git" && it.name != "tools" && it.name != "cores" && it.name != "variants" }
            .filter { it.isDirectory && it.name.equals("examples", ignoreCase = true) }
            .toList()
        for (ex in exampleDirs) {
            val lib = ex.parentFile?.name ?: continue
            val kids = ex.listFiles()?.sortedBy { it.name.lowercase() }.orEmpty()
            for (k in kids) {
                if (k.isDirectory) {
                    val hasIno = k.listFiles()?.any { it.extension == "ino" || it.extension == "pde" } == true
                    if (hasIno) byLib.getOrPut(lib) { mutableListOf() }.add(ExampleSketch(prefix + lib, k.name, folder = k))
                    else {
                        // one more level: examples/<Category>/<Name>/<Name>.ino
                        k.listFiles()?.filter { sub -> sub.isDirectory && sub.listFiles()?.any { it.extension == "ino" } == true }
                            ?.sortedBy { it.name.lowercase() }
                            ?.forEach { sub -> byLib.getOrPut(lib) { mutableListOf() }.add(ExampleSketch(prefix + lib, "${k.name}_${sub.name}", folder = sub)) }
                    }
                }
            }
        }
        return byLib.entries.sortedBy { it.key.lowercase() }.map { ExampleGroup(prefix + it.key, it.value) }
    }
}
