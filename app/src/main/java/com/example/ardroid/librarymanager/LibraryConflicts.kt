package com.example.ardroid.librarymanager

import java.io.File

/** Finds headers that more than one library provides, where the compiler has to pick one. */
object LibraryConflicts {
    private val headerExts = setOf("h", "hpp")

    /** Headers a sketch can include directly: the top level of src/ (1.5 layout) or of the library root. */
    fun publicHeaders(root: File): Set<String> {
        val src = File(root, "src").takeIf { it.isDirectory } ?: root
        return src.listFiles()?.filter { it.isFile && it.extension.lowercase() in headerExts }
            ?.map { it.name }?.toSet().orEmpty()
    }

    /** Library name -> names of the other libraries sharing at least one public header with it. */
    fun find(libraries: List<Pair<String, File>>): Map<String, List<String>> {
        val owners = linkedMapOf<String, MutableList<String>>()
        libraries.forEach { (name, root) -> publicHeaders(root).forEach { owners.getOrPut(it) { mutableListOf() }.add(name) } }
        val out = linkedMapOf<String, LinkedHashSet<String>>()
        owners.values.filter { it.size > 1 }.forEach { group ->
            group.forEach { a -> out.getOrPut(a) { linkedSetOf() }.addAll(group.filter { it != a }) }
        }
        return out.mapValues { it.value.toList() }
    }
}
