package com.example.ardroid.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.example.ardroid.core.model.BoardSpec
import com.example.ardroid.core.model.BuildArtifact
import com.example.ardroid.uploader.FirmwareExporter
import java.io.File

/**
 * A folder the user picks once (visible in the Files app, USB, cloud drives ...), like ArduinoDroid's folder:
 *
 *   ARDROID/Sketches/<project>/...     copy of each sketch
 *   ARDROID/Binaries/<project>/...     .bin / .hex / .uf2 / .elf / merged image of every successful build
 *   ARDROID/Libraries/<library>/...    installed libraries (on demand)
 *   ARDROID/Precompiled/               put ready-made binaries here, then use "Upload precompiled file"
 */
class OutputFolder(private val context: Context) {
    private val prefs = context.getSharedPreferences("ardroid_output_folder", Context.MODE_PRIVATE)
    private val resolver get() = context.contentResolver

    /** The chosen folder, or null if none is chosen or Android no longer grants us access to it. */
    val treeUri: Uri? get() {
        val saved = prefs.getString("tree", null)?.let { Uri.parse(it) } ?: return null
        return saved.takeIf { uri ->
            resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }
        }
    }

    fun isSet(): Boolean = treeUri != null

    /** Short label for the UI, e.g. "Documents/Arduino". */
    fun label(): String? = treeUri?.let { Uri.decode(DocumentsContract.getTreeDocumentId(it)).substringAfter(':').ifBlank { "Internal storage" } }

    fun setTree(uri: Uri?) {
        treeUri?.let { old -> runCatching { resolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
        if (uri == null) {
            prefs.edit().remove("tree").apply()
            return
        }
        runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        prefs.edit().putString("tree", uri.toString()).apply()
        // Create the standard layout right away so the user sees it.
        runCatching {
            val base = baseDir() ?: return@runCatching
            listOf("Sketches", "Libraries", "Binaries", "Precompiled").forEach { ensureDir(base, it) }
        }
    }

    // ---------------------------------------------------------------------------------- saving

    /** Copies the sketch folder to Sketches/<project>/. Returns number of files written. */
    fun saveSketch(projectName: String, projectRoot: File): Int {
        val base = baseDir() ?: return 0
        val dir = ensureDir(ensureDir(base, "Sketches") ?: return 0, safe(projectName)) ?: return 0
        var n = 0
        projectRoot.walkTopDown()
            .onEnter { it.name != ".git" && it.name != "builds" }
            .filter { it.isFile && !it.name.startsWith(".") }
            .forEach { f ->
                val rel = f.relativeTo(projectRoot).path.split('/')
                var parent: Uri = dir
                for (seg in rel.dropLast(1)) parent = ensureDir(parent, seg) ?: return@forEach
                if (writeFile(parent, rel.last(), f.readBytes())) n++
            }
        return n
    }

    /** Writes every exportable binary of a build to Binaries/<project>/. Returns the file names written. */
    fun saveBinaries(board: BoardSpec?, projectName: String, artifacts: List<BuildArtifact>): List<String> {
        val base = baseDir() ?: return emptyList()
        val dir = ensureDir(ensureDir(base, "Binaries") ?: return emptyList(), safe(projectName)) ?: return emptyList()
        val written = mutableListOf<String>()
        for (item in FirmwareExporter.items(board, projectName, artifacts)) {
            val ok = runCatching { writeFile(dir, item.fileName, item.producer()) }.getOrDefault(false)
            if (ok) written.add(item.fileName)
        }
        return written
    }

    /** Copies every installed library into Libraries/. Returns number of libraries copied. */
    fun saveLibraries(librariesDir: File, onProgress: (String) -> Unit = {}): Int {
        val base = baseDir() ?: return 0
        val root = ensureDir(base, "Libraries") ?: return 0
        var count = 0
        librariesDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { lib ->
            onProgress(lib.name)
            val libDir = ensureDir(root, lib.name) ?: return@forEach
            lib.walkTopDown().onEnter { it.name != ".git" && it.name != "examples" }.filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(lib).path.split('/')
                var parent: Uri = libDir
                for (seg in rel.dropLast(1)) parent = ensureDir(parent, seg) ?: return@forEach
                writeFile(parent, rel.last(), f.readBytes())
            }
            count++
        }
        return count
    }

    // ---------------------------------------------------------------------------------- reading

    data class Entry(val name: String, val uri: Uri, val isDirectory: Boolean)

    /** Folders and files the user put in ARDROID/Libraries/. */
    fun listLibraries(): List<Entry> {
        val base = baseDir() ?: error("Output folder is not accessible; choose it again")
        val root = ensureDir(base, "Libraries") ?: error("Cannot open ARDROID/Libraries")
        return list(root).sortedBy { it.name.lowercase() }
    }

    fun open(entry: Entry): java.io.InputStream = resolver.openInputStream(entry.uri) ?: error("Cannot read ${entry.name}")

    fun copyDirectory(entry: Entry, dest: File) {
        check(dest.isDirectory || dest.mkdirs()) { "Cannot create ${dest.name}" }
        for (child in list(entry.uri)) {
            val target = File(dest, child.name)
            if (child.isDirectory) {
                if (child.name != ".git") copyDirectory(child, target)
            } else {
                open(child).use { input -> target.outputStream().use { input.copyTo(it) } }
            }
        }
    }

    private fun list(parent: Uri): List<Entry> {
        val tree = treeUri ?: return emptyList()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val out = mutableListOf<Entry>()
        resolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            ),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (name == "." || name == ".." || '/' in name) continue
                out.add(
                    Entry(
                        name,
                        DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)),
                        c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR,
                    ),
                )
            }
        }
        return out
    }

    // ---------------------------------------------------------------------------------- SAF helpers

    private fun safe(name: String) = name.replace(Regex("[^A-Za-z0-9_.-]"), "_").ifBlank { "Sketch" }

    private fun baseDir(): Uri? {
        val tree = treeUri ?: return null
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return ensureDir(root, "ARDROID")
    }

    private fun child(parent: Uri, name: String): Uri? {
        val tree = treeUri ?: return null
        val parentId = DocumentsContract.getDocumentId(parent)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        resolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == name) return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
            }
        }
        return null
    }

    private fun ensureDir(parent: Uri, name: String): Uri? =
        child(parent, name) ?: runCatching {
            DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
        }.getOrNull()

    private fun writeFile(parent: Uri, name: String, bytes: ByteArray): Boolean = runCatching {
        child(parent, name)?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
        val doc = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name) ?: return false
        resolver.openOutputStream(doc, "wt")?.use { it.write(bytes) } ?: return false
        true
    }.getOrDefault(false)
}
