package com.caving.app.library

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FileKind {
    FOLDER, PDF, IMAGE, MARKDOWN, TEXT, VIDEO, OTHER;

    val viewable: Boolean get() = this == PDF || this == IMAGE || this == MARKDOWN || this == TEXT

    companion object {
        fun of(file: File): FileKind = if (file.isDirectory) FOLDER else ofName(file.name)

        fun ofName(name: String): FileKind = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "pdf" -> PDF
            "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif" -> IMAGE
            "md", "markdown" -> MARKDOWN
            "txt", "text" -> TEXT
            "mp4", "3gp", "mkv", "webm", "mov" -> VIDEO
            else -> OTHER
        }

        /** Types worth importing into the library. */
        fun isImportable(name: String): Boolean = ofName(name) != OTHER
    }
}

/** What a document is for. Shown as an icon in place of the file-type badge. */
enum class DocType(val key: String, val label: String) {
    SURVEY("survey", "Survey"),
    ROUTE("route", "Route description"),
    TOPO("topo", "Rigging topo");

    companion object {
        fun of(key: String): DocType? = entries.firstOrNull { it.key == key }

        /** Only documents (PDFs and images) can be marked. */
        fun canMark(kind: FileKind) = kind == FileKind.PDF || kind == FileKind.IMAGE
    }
}

data class Entry(
    val name: String,
    val relPath: String,
    val kind: FileKind,
    val size: Long,
    val modified: Long,
    val docType: DocType? = null,
)

/**
 * The library is just a directory tree under [root]. Paths are passed around as
 * '/'-separated strings relative to [root]; "" is the root itself.
 */
class LibraryRepository(val root: File) {

    private val canonicalRoot: File

    private val _version = MutableStateFlow(0)

    /** Bumped on every mutation so UIs can re-list. */
    val version: StateFlow<Int> = _version

    init {
        root.mkdirs()
        canonicalRoot = root.canonicalFile
    }

    fun resolve(rel: String): File {
        val f = if (rel.isEmpty()) canonicalRoot else File(canonicalRoot, rel).canonicalFile
        if (f != canonicalRoot && !f.path.startsWith(canonicalRoot.path + File.separator)) {
            throw IOException("Path escapes library: $rel")
        }
        return f
    }

    fun relOf(file: File): String {
        val c = file.canonicalFile
        if (c == canonicalRoot) return ""
        return c.path.removePrefix(canonicalRoot.path + File.separator).replace(File.separatorChar, '/')
    }

    fun parentOf(rel: String): String = rel.substringBeforeLast('/', "")

    fun nameOf(rel: String): String = rel.substringAfterLast('/')

    fun exists(rel: String): Boolean = runCatching { resolve(rel).exists() }.getOrDefault(false)

    private fun changed() {
        _version.value++
    }

    suspend fun list(rel: String): List<Entry> = withContext(Dispatchers.IO) {
        val dir = resolve(rel)
        val types = readTypes(dir)
        (dir.listFiles() ?: emptyArray())
            .filter { !it.name.startsWith(".") }
            .map { it.toEntry(types[it.name]) }
            .sortedWith(compareBy<Entry>({ it.kind != FileKind.FOLDER }, { it.name.lowercase(Locale.ROOT) }))
    }

    /** Looks up a single file or folder; null if it no longer exists. */
    suspend fun entryFor(rel: String): Entry? = withContext(Dispatchers.IO) {
        runCatching { resolve(rel) }.getOrNull()?.takeIf { it.exists() }?.let { f ->
            f.toEntry(if (f.isFile) f.parentFile?.let { readTypes(it)[f.name] } else null)
        }
    }

    suspend fun listFolders(rel: String): List<Entry> = list(rel).filter { it.kind == FileKind.FOLDER }

    suspend fun createFolder(parentRel: String, name: String): String = withContext(Dispatchers.IO) {
        val dir = uniqueChild(resolve(parentRel), sanitize(name))
        if (!dir.mkdirs()) throw IOException("Could not create folder")
        changed()
        relOf(dir)
    }

    /** Creates (or reuses) a sub-folder with exactly this name. */
    suspend fun ensureFolder(parentRel: String, name: String): String = withContext(Dispatchers.IO) {
        val dir = File(resolve(parentRel), sanitize(name))
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Could not create folder")
        changed()
        relOf(dir)
    }

    suspend fun rename(rel: String, newName: String): String = withContext(Dispatchers.IO) {
        require(rel.isNotEmpty()) { "Cannot rename library root" }
        val src = resolve(rel)
        var clean = sanitize(newName)
        // Keep the extension if the user dropped it.
        if (src.isFile && !clean.contains('.') && src.extension.isNotEmpty()) clean += ".${src.extension}"
        if (clean == src.name) return@withContext rel
        val dest = uniqueChild(src.parentFile!!, clean)
        val wasFile = src.isFile
        if (!src.renameTo(dest)) throw IOException("Rename failed")
        if (wasFile) updateTypes(dest.parentFile!!) { m -> m[src.name]?.let { m - src.name + (dest.name to it) } ?: m }
        changed()
        relOf(dest)
    }

    suspend fun move(rel: String, destFolderRel: String): String = withContext(Dispatchers.IO) {
        require(rel.isNotEmpty()) { "Cannot move library root" }
        val src = resolve(rel)
        val destDir = resolve(destFolderRel)
        if (!destDir.isDirectory) throw IOException("Destination is not a folder")
        if (destDir == src || destDir.path.startsWith(src.path + File.separator)) {
            throw IOException("Cannot move a folder into itself")
        }
        if (src.parentFile == destDir) return@withContext rel
        val dest = uniqueChild(destDir, src.name)
        val type = if (src.isFile) readTypes(src.parentFile!!)[src.name] else null
        if (!src.renameTo(dest)) throw IOException("Move failed")
        if (type != null) {
            updateTypes(src.parentFile!!) { it - src.name }
            updateTypes(destDir) { it + (dest.name to type) }
        }
        changed()
        relOf(dest)
    }

    suspend fun delete(rel: String) {
        withContext(Dispatchers.IO) {
            require(rel.isNotEmpty()) { "Cannot delete library root" }
            val f = resolve(rel)
            val wasFile = f.isFile
            if (!f.deleteRecursively()) throw IOException("Delete failed")
            if (wasFile) updateTypes(f.parentFile!!) { it - f.name }
            changed()
        }
    }

    suspend fun newNote(parentRel: String, now: Long = System.currentTimeMillis()): String =
        withContext(Dispatchers.IO) {
            val stamp = SimpleDateFormat("yyyy-MM-dd HHmm", Locale.UK).format(Date(now))
            val f = uniqueChild(resolve(parentRel), "Note $stamp.md")
            val header = SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.UK).format(Date(now))
            f.writeText("# Note, $header\n\n")
            changed()
            relOf(f)
        }

    /**
     * The single note file for a cave trip, identified by when the trip started. Created on
     * first use; every later call returns the same file.
     */
    suspend fun tripNote(parentRel: String, tripStartedAt: Long): String = withContext(Dispatchers.IO) {
        val day = SimpleDateFormat("yyyy-MM-dd HHmm", Locale.UK).format(Date(tripStartedAt))
        val f = File(resolve(parentRel), "Trip notes $day.md")
        if (!f.exists()) {
            val header = SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.UK).format(Date(tripStartedAt))
            f.writeText("# Trip notes, $header\n\n")
            changed()
        }
        relOf(f)
    }

    /** Marks a PDF or image as a survey, route description or rigging topo (null clears it). */
    suspend fun setDocType(rel: String, type: DocType?) {
        withContext(Dispatchers.IO) {
            val f = resolve(rel)
            if (!f.isFile) throw IOException("Only files can be marked")
            updateTypes(f.parentFile!!) { if (type == null) it - f.name else it + (f.name to type) }
            changed()
        }
    }

    // Document types live in a hidden ".doctypes" file in each folder, one "type<TAB>name" line
    // per marked file. Per folder so moving or renaming a folder keeps its marks, and plain text
    // so the desktop manager can read and write it too.
    private val typesLock = Any()

    private fun readTypes(dir: File): Map<String, DocType> {
        val f = File(dir, TYPES_FILE)
        if (!f.isFile) return emptyMap()
        return runCatching {
            f.readLines().mapNotNull { line ->
                val tab = line.indexOf('\t')
                if (tab <= 0) null else DocType.of(line.substring(0, tab))?.let { line.substring(tab + 1) to it }
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun updateTypes(dir: File, transform: (Map<String, DocType>) -> Map<String, DocType>): Unit = synchronized(typesLock) {
        val before = readTypes(dir)
        val after = transform(before)
        if (after == before) return
        val f = File(dir, TYPES_FILE)
        if (after.isEmpty()) {
            f.delete()
            return
        }
        val text = after.entries.sortedBy { it.key }.joinToString("") { "${it.value.key}\t${it.key}\n" }
        val tmp = File.createTempFile(".doctypes.", ".tmp", dir)
        tmp.writeText(text)
        if (!tmp.renameTo(f)) {
            f.writeText(text)
            tmp.delete()
        }
    }

    suspend fun readText(rel: String): String = withContext(Dispatchers.IO) { resolve(rel).readText() }

    suspend fun writeText(rel: String, text: String) {
        withContext(Dispatchers.IO) {
            val f = resolve(rel)
            // Unique temp name: an autosave and a flush-on-close can overlap.
            val tmp = File.createTempFile(".${f.name}.", ".tmp", f.parentFile)
            tmp.writeText(text)
            if (!tmp.renameTo(f)) {
                f.writeText(text)
                tmp.delete()
            }
            changed()
        }
    }

    /** Copies [input] into folder [parentRel] as [name] (deduplicated). Returns the new rel path. */
    suspend fun importStream(parentRel: String, name: String, input: InputStream): String =
        withContext(Dispatchers.IO) {
            val dest = uniqueChild(resolve(parentRel), sanitize(name))
            val tmp = File(dest.parentFile, ".${dest.name}.part")
            try {
                input.use { inp -> tmp.outputStream().use { out -> inp.copyTo(out, 64 * 1024) } }
                if (!tmp.renameTo(dest)) throw IOException("Could not finalise ${dest.name}")
            } finally {
                tmp.delete()
            }
            changed()
            relOf(dest)
        }

    suspend fun countFiles(rel: String): Int = withContext(Dispatchers.IO) {
        resolve(rel).walkTopDown().count { it.isFile && !it.name.startsWith(".") }
    }

    suspend fun filesModifiedSince(rel: String, since: Long, kinds: Set<FileKind>): List<Entry> =
        withContext(Dispatchers.IO) {
            resolve(rel).walkTopDown()
                .filter { it.isFile && !it.name.startsWith(".") && it.lastModified() >= since }
                .map { it.toEntry() }
                .filter { it.kind in kinds }
                .sortedBy { it.modified }
                .toList()
        }

    private fun File.toEntry(docType: DocType? = null) = Entry(
        name = name,
        relPath = relOf(this),
        kind = FileKind.of(this),
        size = if (isFile) length() else 0L,
        modified = lastModified(),
        docType = docType,
    )

    companion object {
        const val TYPES_FILE = ".doctypes"
        private val ILLEGAL = Regex("[\\\\/:*?\"<>|\\x00-\\x1f]")

        fun sanitize(name: String): String {
            val s = name.replace(ILLEGAL, "_").trim().trim('.').take(120)
            return s.ifEmpty { "untitled" }
        }

        fun uniqueChild(dir: File, name: String): File {
            var f = File(dir, name)
            if (!f.exists()) return f
            val dot = name.lastIndexOf('.')
            val base = if (dot > 0) name.substring(0, dot) else name
            val ext = if (dot > 0) name.substring(dot) else ""
            var i = 1
            while (f.exists()) {
                f = File(dir, "$base ($i)$ext")
                i++
            }
            return f
        }
    }
}
