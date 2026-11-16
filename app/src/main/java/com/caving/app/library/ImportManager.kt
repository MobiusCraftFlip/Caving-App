package com.caving.app.library

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ImportResult(val imported: Int, val skipped: List<String>, val failed: List<String>) {
    fun summary(): String = buildString {
        append("Imported $imported file")
        if (imported != 1) append('s')
        if (skipped.isNotEmpty()) append(", skipped ${skipped.size} unsupported")
        if (failed.isNotEmpty()) append(", ${failed.size} failed")
    }
}

/**
 * Imports through the Storage Access Framework. Google Drive appears as a provider in the
 * system picker when the Drive app is installed; reading the stream forces a full download,
 * so everything imported is guaranteed to be available offline. This app has no INTERNET
 * permission at all.
 */
class ImportManager(private val context: Context, private val library: LibraryRepository) {

    suspend fun importFiles(uris: List<Uri>, destRel: String): ImportResult = withContext(Dispatchers.IO) {
        var ok = 0
        val skipped = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (uri in uris) {
            val name = displayName(uri) ?: uri.lastPathSegment ?: "file"
            if (!FileKind.isImportable(name)) {
                skipped += name
                continue
            }
            try {
                val input = context.contentResolver.openInputStream(uri) ?: error("Cannot open")
                library.importStream(destRel, name, input)
                ok++
            } catch (e: Exception) {
                failed += name
            }
        }
        ImportResult(ok, skipped, failed)
    }

    suspend fun importTree(treeUri: Uri, destRel: String): ImportResult = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: return@withContext ImportResult(0, emptyList(), listOf("folder"))
        val skipped = mutableListOf<String>()
        val failed = mutableListOf<String>()
        var ok = 0

        suspend fun copyDir(dir: DocumentFile, rel: String) {
            for (child in dir.listFiles()) {
                val name = child.name ?: continue
                if (child.isDirectory) {
                    copyDir(child, library.ensureFolder(rel, name))
                } else if (!FileKind.isImportable(name)) {
                    skipped += name
                } else {
                    try {
                        val input = context.contentResolver.openInputStream(child.uri) ?: error("Cannot open")
                        library.importStream(rel, name, input)
                        ok++
                    } catch (e: Exception) {
                        failed += name
                    }
                }
            }
        }

        copyDir(root, library.createFolder(destRel, root.name ?: "Imported"))
        ImportResult(ok, skipped, failed)
    }

    private fun displayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
}
