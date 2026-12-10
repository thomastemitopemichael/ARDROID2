package com.example.ardroid.compiler

import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.BuildArtifact
import com.example.ardroid.core.model.BuildResult
import com.example.ardroid.storage.ProjectEntity
import com.example.ardroid.storage.WorkspaceStorageManager
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * Remembers successful builds. The key covers everything that changes the output: every file of the sketch
 * (including the saved board options), the board, custom flags, the toolchain folder and the installed
 * board packages / libraries. Same key -> the stored binaries are copied back and nothing is recompiled.
 */
class BuildCache(private val storage: WorkspaceStorageManager) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val root: File get() = File(storage.rootDir, "build_cache").apply { mkdirs() }

    class Hit(val result: BuildResult, val key: String)

    fun keyFor(project: ProjectEntity, board: BoardSpec, customToolchainDir: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        fun add(s: String) { md.update(s.toByteArray()); md.update(0) }
        add("schema-$SCHEMA")
        add(board.id); add(board.mcu); add(project.customBuildFlags); add(customToolchainDir)
        val projRoot = File(project.rootPath)
        projRoot.walkTopDown()
            .onEnter { it.name != ".git" && it.name != "builds" }
            .filter { it.isFile }
            .sortedBy { it.relativeTo(projRoot).path }
            .forEach { f ->
                add(f.relativeTo(projRoot).path)
                md.update(f.readBytes())
                md.update(0)
            }
        for (dir in listOf(storage.packagesDir, storage.librariesDir)) {
            dir.listFiles()?.sortedBy { it.name }?.forEach { d -> add("${d.name}:${d.lastModified()}:${d.listFiles()?.size ?: 0}") }
        }
        return md.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    /** Copies a cached build back into [buildOutDir] and returns its result, or null if there is none / it is incomplete. */
    fun restore(key: String, buildOutDir: File): Hit? {
        val dir = File(root, key)
        val meta = File(dir, "result.json")
        if (!meta.isFile) return null
        return runCatching {
            val stored = json.decodeFromString<BuildResult>(meta.readText())
            val files = File(dir, "files")
            buildOutDir.deleteRecursively()
            buildOutDir.mkdirs()
            val artifacts = stored.artifacts.map { a ->
                val rel = a.absolutePath // stored relative to the build dir
                val src = File(files, rel)
                if (!src.isFile) error("cache entry incomplete")
                val dest = File(buildOutDir, rel).also { it.parentFile?.mkdirs() }
                src.copyTo(dest, overwrite = true)
                a.copy(absolutePath = dest.absolutePath)
            }
            File(files, "boot_app0.bin").takeIf { it.isFile }?.let { src ->
                // The uploader looks for boot_app0.bin next to the application image.
                val appDir = artifacts.firstOrNull { it.format == "BIN" }?.let { File(it.absolutePath).parentFile } ?: buildOutDir
                src.copyTo(File(appDir, "boot_app0.bin"), overwrite = true)
            }
            dir.setLastModified(System.currentTimeMillis())
            Hit(stored.copy(artifacts = artifacts), key)
        }.onFailure { dir.deleteRecursively() }.getOrNull()
    }

    fun store(key: String, result: BuildResult, buildOutDir: File) {
        if (!result.success || result.artifacts.isEmpty()) return
        runCatching {
            val dir = File(root, key)
            dir.deleteRecursively()
            val files = File(dir, "files").apply { mkdirs() }
            val outBase = buildOutDir.absoluteFile
            val rel = result.artifacts.map { a ->
                val f = File(a.absolutePath)
                val r = runCatching { f.relativeTo(outBase).path }.getOrNull()?.takeIf { !it.startsWith("..") } ?: f.name
                f.copyTo(File(files, r).also { it.parentFile?.mkdirs() }, overwrite = true)
                a.copy(absolutePath = r)
            }
            result.artifacts.firstOrNull { it.format == "BIN" }?.let { File(File(it.absolutePath).parentFile, "boot_app0.bin") }
                ?.takeIf { it.isFile }?.copyTo(File(files, "boot_app0.bin"), overwrite = true)
            File(dir, "result.json").writeText(json.encodeToString(result.copy(artifacts = rel, preprocessedCppPath = null)))
            prune(keep = 6)
        }
    }

    fun clear(): Long {
        val size = storage.directorySize(root)
        root.deleteRecursively()
        root.mkdirs()
        return size
    }

    fun sizeBytes(): Long = storage.directorySize(root)

    private fun prune(keep: Int) {
        val entries = root.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.lastModified() }.orEmpty()
        entries.drop(keep).forEach { it.deleteRecursively() }
    }

    private companion object { const val SCHEMA = 1 }
}
