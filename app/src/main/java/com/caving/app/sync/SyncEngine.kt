package com.caving.app.sync

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A file in the cloud: its ETag (its version) and size. */
data class RemoteFile(val etag: String, val size: Long)

/** The library in the cloud, by library path ('/'-separated, relative to the library root). */
interface Remote {
    /** Files by path, and the folders kept as folder markers (empty folders, usually). */
    fun list(): Pair<Map<String, RemoteFile>, Set<String>>
    fun download(rel: String, dest: File)
    /** Returns the new ETag. */
    fun upload(rel: String, src: File): String
    fun delete(rel: String)
    fun makeFolder(rel: String)
    fun deleteFolder(rel: String)
}

/** [Remote] on an S3 bucket: each file is the key `prefix + path`; a folder marker is `prefix + path + "/"`. */
class S3Remote(private val s3: S3Client, private val prefix: String) : Remote {
    override fun list(): Pair<Map<String, RemoteFile>, Set<String>> {
        val files = LinkedHashMap<String, RemoteFile>()
        val dirs = HashSet<String>()
        for (o in s3.listAll(prefix)) {
            val rel = o.key.removePrefix(prefix)
            if (rel.isEmpty() || !SyncEngine.isSynced(rel.trimEnd('/'), rel.endsWith("/"))) continue
            if (rel.endsWith("/")) dirs += rel.trimEnd('/') else files[rel] = RemoteFile(o.etag, o.size)
        }
        return files to dirs
    }

    override fun download(rel: String, dest: File) = s3.download(prefix + rel, dest)
    override fun upload(rel: String, src: File): String = s3.upload(prefix + rel, src)
    override fun delete(rel: String) = s3.delete(prefix + rel)
    override fun makeFolder(rel: String) {
        s3.putBytes("$prefix$rel/", ByteArray(0))
    }
    override fun deleteFolder(rel: String) = s3.delete("$prefix$rel/")
}

data class SyncResult(
    val downloaded: Int = 0,
    val uploaded: Int = 0,
    val deletedHere: Int = 0,
    val deletedThere: Int = 0,
    /** Files changed in both places: the phone's version was kept as a copy with this name. */
    val conflicts: List<String> = emptyList(),
    /** `.doctypes` files changed in both places and combined. */
    val merged: Int = 0,
    /** Files that couldn't be synced, with why; they're tried again next time. */
    val failed: List<String> = emptyList(),
) {
    val changedHere: Boolean get() = downloaded > 0 || deletedHere > 0 || conflicts.isNotEmpty() || merged > 0

    fun summary(): String {
        val parts = buildList {
            if (downloaded > 0) add("$downloaded downloaded")
            if (uploaded > 0) add("$uploaded uploaded")
            if (deletedHere > 0) add("$deletedHere removed here")
            if (deletedThere > 0) add("$deletedThere removed from the cloud")
            if (merged > 0) add("$merged document type list(s) combined")
        }
        val head = if (parts.isEmpty()) "Up to date" else "Synced: " + parts.joinToString(", ")
        val tail = buildString {
            if (conflicts.isNotEmpty()) append(". ${conflicts.size} changed in both places; this phone's version kept as a copy")
            if (failed.isNotEmpty()) append(". ${failed.size} couldn't be synced: ${failed.first()}")
        }
        return head + tail
    }
}

/**
 * Two-way sync of the library folder [root] with a [Remote]. It compares three things for every
 * file: the phone's copy, the cloud's, and how both were when they last matched (the "base",
 * kept in [stateFile]). Whichever side changed since then wins; a file changed on both sides
 * keeps the cloud's version under its name and this phone's as a "(conflict …)" copy, except
 * `.doctypes` files, whose lines are combined. Deleting on one side deletes on the other, unless
 * the other side changed the file meanwhile.
 *
 * Synced: every file in the library except hidden ones (temporary files), but including the
 * `.doctypes` files, and folders. Bases for `.doctypes` are kept in [baseDir] for merging.
 */
class SyncEngine(
    private val root: File,
    private val stateFile: File,
    private val baseDir: File,
    /** Names this phone in conflict copies. */
    private val deviceName: String,
) {
    data class Base(val etag: String, val size: Long, val modified: Long)

    class State(val identity: String, val files: MutableMap<String, Base>, val dirs: MutableSet<String>, val lastSync: Long)

    fun lastSync(identity: String): Long = loadState(identity).lastSync

    fun sync(remote: Remote, identity: String, progress: (String) -> Unit = {}): SyncResult {
        val state = loadState(identity)
        progress("Listing the cloud library…")
        val (remoteFiles, markers) = remote.list()
        val local = scanLocal()
        val localDirs = scanLocalDirs()

        // A library that's suddenly empty in the cloud is far more likely a wrong setting or a
        // mishap than a wish to delete everything on this phone.
        if (remoteFiles.isEmpty() && markers.isEmpty() && state.files.isNotEmpty() && local.isNotEmpty()) {
            throw IOException(
                "The cloud library is empty, so nothing was changed. If it really should be empty, " +
                    "use \"Start afresh\" in the sync settings."
            )
        }

        var downloaded = 0
        var uploaded = 0
        var deletedHere = 0
        var deletedThere = 0
        var merged = 0
        val conflicts = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val newFiles = HashMap<String, Base>()
        val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())

        fun record(rel: String, etag: String) {
            val f = file(rel)
            newFiles[rel] = Base(etag, f.length(), f.lastModified())
            if (isTypesFile(rel)) saveBase(rel, f)
        }

        fun download(rel: String) {
            val dest = file(rel)
            dest.parentFile?.mkdirs()
            progress("Downloading $rel")
            remote.download(rel, dest)
            downloaded++
        }

        fun upload(rel: String): String {
            progress("Uploading $rel")
            uploaded++
            return remote.upload(rel, file(rel))
        }

        val paths = (remoteFiles.keys + local.keys + state.files.keys).toSortedSet()
        for (rel in paths) {
            val l = local[rel]
            val r = remoteFiles[rel]
            val b = state.files[rel]
            try {
                val localChanged = l != null && (b == null || l.size != b.size || l.modified != b.modified)
                val remoteChanged = r != null && (b == null || r.etag != b.etag)
                when {
                    l == null && r == null -> {}
                    l != null && r != null -> when {
                        !localChanged && !remoteChanged -> newFiles[rel] = b!!
                        localChanged && !remoteChanged -> record(rel, upload(rel))
                        !localChanged -> {
                            download(rel)
                            record(rel, r.etag)
                        }
                        // Changed in both places.
                        sameContent(file(rel), r) -> record(rel, r.etag)
                        isTypesFile(rel) -> {
                            mergeTypes(rel, remote)
                            record(rel, upload(rel))
                            merged++
                        }
                        else -> {
                            val copy = conflictName(rel, stamp)
                            if (!file(rel).renameTo(file(copy))) throw IOException("Couldn't keep this phone's copy of $rel")
                            download(rel)
                            record(rel, r.etag)
                            record(copy, upload(copy))
                            conflicts += copy
                        }
                    }
                    // Only here: new here, or deleted in the cloud. Changed here since? Then it stays (and goes back up).
                    l != null -> if (localChanged) {
                        record(rel, upload(rel))
                    } else {
                        file(rel).delete()
                        deletedHere++
                        if (isTypesFile(rel)) baseFile(rel).delete()
                    }
                    // Only in the cloud: new there, or deleted here. Changed there since? Then it comes back.
                    else -> if (remoteChanged) {
                        download(rel)
                        record(rel, r!!.etag)
                    } else {
                        progress("Removing $rel from the cloud")
                        remote.delete(rel)
                        deletedThere++
                        if (isTypesFile(rel)) baseFile(rel).delete()
                    }
                }
            } catch (e: IOException) {
                failed += "$rel: ${e.message}"
                // Keep the old base so it's tried again next time.
                state.files[rel]?.let { newFiles[rel] = it }
            }
        }

        // Folders, after the files: a folder's contents decide whether it can go. Deepest first.
        val newDirs = HashSet<String>()
        val holding = newFiles.keys.flatMap { parents(it) }.toSet()
        val dirPaths = (localDirs + markers + holding + state.dirs)
            .toSortedSet(compareByDescending<String> { it.count { c -> c == '/' } }.thenBy { it })
        for (d in dirPaths) {
            val here = file(d).isDirectory
            val there = d in markers || d in holding
            val before = d in state.dirs
            try {
                when {
                    here && there -> newDirs += d
                    // Removed in the cloud: remove it here too, unless something here is still in it.
                    here && before -> {
                        val left = file(d).listFiles().orEmpty().filter { !it.name.startsWith(".") || it.name == TYPES }
                        if (left.isEmpty()) {
                            file(d).deleteRecursively()
                            deletedHere++
                        } else {
                            remote.makeFolder(d)
                            newDirs += d
                        }
                    }
                    here -> {
                        remote.makeFolder(d)
                        newDirs += d
                    }
                    // Removed here: remove it from the cloud too, unless something there is still in it.
                    there && before -> if (d !in holding) {
                        remote.deleteFolder(d)
                        deletedThere++
                    } else {
                        file(d).mkdirs()
                        newDirs += d
                    }
                    there -> {
                        file(d).mkdirs()
                        newDirs += d
                    }
                }
            } catch (e: IOException) {
                failed += "$d: ${e.message}"
                if (before) newDirs += d
            }
        }

        saveState(State(identity, newFiles, newDirs, System.currentTimeMillis()))
        return SyncResult(downloaded, uploaded, deletedHere, deletedThere, conflicts, merged, failed)
    }

    /** Forgets what was synced, so the next sync treats both sides as new (nothing gets deleted). */
    fun reset() {
        stateFile.delete()
        baseDir.deleteRecursively()
    }

    // ---------- Local files ----------

    private data class Local(val size: Long, val modified: Long)

    private fun file(rel: String): File {
        require(isSafePath(rel)) { "Bad path $rel" }
        return File(root, rel)
    }

    private fun scanLocal(): Map<String, Local> {
        val out = HashMap<String, Local>()
        root.walkTopDown()
            .onEnter { it == root || !it.name.startsWith(".") }
            .filter { it.isFile && (!it.name.startsWith(".") || it.name == TYPES) }
            .forEach { out[it.relativeTo(root).invariantSeparatorsPath] = Local(it.length(), it.lastModified()) }
        return out
    }

    private fun scanLocalDirs(): Set<String> =
        root.walkTopDown()
            .onEnter { it == root || !it.name.startsWith(".") }
            .filter { it.isDirectory && it != root }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .toSet()

    /**
     * True if [f] has the same content as the cloud file [r]. S3 gives a plain upload's ETag as the
     * MD5 of its content, so MD5 is the only algorithm that can be compared with it. It's not used
     * for security: a wrong match only means a file isn't copied again.
     */
    private fun sameContent(f: File, r: RemoteFile): Boolean {
        if (f.length() != r.size || !Regex("[0-9a-fA-F]{32}").matches(r.etag)) return false
        val md = MessageDigest.getInstance("MD5") // matches S3's ETag; not used for security
        f.inputStream().use { inp ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = inp.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return S3Client.hex(md.digest()).equals(r.etag, ignoreCase = true)
    }

    /** "Caves/ExamplePot.jpg" → "Caves/ExamplePot (conflict Pixel 7 2026-11-23).jpg", unused. */
    private fun conflictName(rel: String, stamp: String): String {
        val dir = rel.substringBeforeLast('/', "")
        val name = rel.substringAfterLast('/')
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val device = deviceName.replace(Regex("[/\\\\:*?\"<>|]"), "").trim().ifEmpty { "phone" }
        var n = 1
        while (true) {
            val tag = if (n == 1) "conflict $device $stamp" else "conflict $device $stamp $n"
            val candidate = name.substring(0, dot) + " ($tag)" + name.substring(dot)
            val path = if (dir.isEmpty()) candidate else "$dir/$candidate"
            if (!file(path).exists()) return path
            n++
        }
    }

    // ---------- .doctypes ----------

    private fun isTypesFile(rel: String) = rel.substringAfterLast('/') == TYPES

    private fun baseFile(rel: String) = File(baseDir, rel)

    private fun saveBase(rel: String, f: File) {
        val b = baseFile(rel)
        b.parentFile?.mkdirs()
        f.copyTo(b, overwrite = true)
    }

    /** Combines this phone's changes to a `.doctypes` file with the cloud's (written here). */
    private fun mergeTypes(rel: String, remote: Remote) {
        val theirsFile = File(file(rel).parentFile, ".$TYPES.remote.part")
        try {
            remote.download(rel, theirsFile)
            val base = parseTypes(baseFile(rel).takeIf { it.isFile }?.readText().orEmpty())
            val mine = parseTypes(file(rel).readText())
            val result = mergeTypeMaps(base, mine, parseTypes(theirsFile.readText()))
            file(rel).writeText(result.entries.sortedBy { it.key }.joinToString("") { "${it.value}\t${it.key}\n" })
        } finally {
            theirsFile.delete()
        }
    }

    // ---------- State ----------

    private fun loadState(identity: String): State {
        val empty = State(identity, HashMap(), HashSet(), 0)
        if (!stateFile.isFile) return empty
        val lines = runCatching { stateFile.readLines() }.getOrNull() ?: return empty
        if (lines.isEmpty() || lines[0] != "caving-sync 1\t$identity") return empty
        val files = HashMap<String, Base>()
        val dirs = HashSet<String>()
        var last = 0L
        for (l in lines.drop(1)) {
            val p = l.split('\t')
            when (p[0]) {
                "T" -> last = p.getOrNull(1)?.toLongOrNull() ?: 0
                "F" -> if (p.size == 5) files[p[1]] = Base(p[2], p[3].toLongOrNull() ?: -1, p[4].toLongOrNull() ?: -1)
                "D" -> if (p.size == 2) dirs += p[1]
            }
        }
        return State(identity, files, dirs, last)
    }

    private fun saveState(s: State) {
        val text = buildString {
            append("caving-sync 1\t${s.identity}\n")
            append("T\t${s.lastSync}\n")
            for ((k, b) in s.files.toSortedMap()) append("F\t$k\t${b.etag}\t${b.size}\t${b.modified}\n")
            for (d in s.dirs.sorted()) append("D\t$d\n")
        }
        val tmp = File(stateFile.parentFile, ".${stateFile.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(stateFile)) {
            stateFile.writeText(text)
            tmp.delete()
        }
    }

    companion object {
        const val TYPES = ".doctypes"

        /** A path that stays inside the library: no empty, "." or ".." parts, no backslashes or tabs. */
        fun isSafePath(rel: String): Boolean =
            rel.isNotEmpty() && !rel.contains('\\') && !rel.contains('\t') && !rel.contains('\n') &&
                rel.split('/').all { it.isNotEmpty() && it != "." && it != ".." }

        /** Whether a path takes part in syncing: safe, and not hidden (except `.doctypes` files). */
        fun isSynced(rel: String, folder: Boolean): Boolean {
            if (!isSafePath(rel)) return false
            val parts = rel.split('/')
            val name = parts.last()
            return parts.dropLast(1).none { it.startsWith(".") } && (!name.startsWith(".") || (!folder && name == TYPES))
        }

        fun parents(rel: String): List<String> {
            val out = mutableListOf<String>()
            var p = rel.substringBeforeLast('/', "")
            while (p.isNotEmpty()) {
                out += p
                p = p.substringBeforeLast('/', "")
            }
            return out
        }

        /** name → type from a `.doctypes` file. */
        fun parseTypes(text: String): Map<String, String> =
            text.lines().mapNotNull { l ->
                val tab = l.indexOf('\t')
                if (tab <= 0 || tab == l.length - 1) null else l.substring(tab + 1) to l.substring(0, tab)
            }.toMap()

        /** Three-way merge: the cloud's list, with each change this phone made since [base] applied on top. */
        fun mergeTypeMaps(base: Map<String, String>, mine: Map<String, String>, theirs: Map<String, String>): Map<String, String> {
            val out = theirs.toMutableMap()
            for (name in base.keys + mine.keys) {
                val b = base[name]
                val m = mine[name]
                if (m == b) continue
                if (m == null) out.remove(name) else out[name] = m
            }
            return out
        }
    }
}
