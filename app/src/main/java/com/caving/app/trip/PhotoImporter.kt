package com.caving.app.trip

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.caving.app.library.LibraryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MediaItem(val uri: Uri, val name: String, val size: Long, val isVideo: Boolean)

/** Finds photos/videos taken during a trip (they were saved by the camera app) and copies them in. */
class PhotoImporter(private val context: Context, private val library: LibraryRepository) {

    suspend fun find(startMs: Long, endMs: Long): List<MediaItem> = withContext(Dispatchers.IO) {
        query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, startMs, endMs) +
            query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, startMs, endMs)
    }

    private fun query(collection: Uri, video: Boolean, startMs: Long, endMs: Long): List<MediaItem> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
        )
        // DATE_ADDED is in seconds and is always populated (DATE_TAKEN can be missing for video).
        val selection = "${MediaStore.MediaColumns.DATE_ADDED} >= ? AND ${MediaStore.MediaColumns.DATE_ADDED} <= ?"
        val args = arrayOf((startMs / 1000).toString(), (endMs / 1000 + 60).toString())
        val out = mutableListOf<MediaItem>()
        try {
            context.contentResolver.query(collection, projection, selection, args, "${MediaStore.MediaColumns.DATE_ADDED} ASC")
                ?.use { c ->
                    while (c.moveToNext()) {
                        out += MediaItem(
                            uri = ContentUris.withAppendedId(collection, c.getLong(0)),
                            name = c.getString(1) ?: "media",
                            size = c.getLong(2),
                            isVideo = video,
                        )
                    }
                }
        } catch (e: SecurityException) {
            // permission not granted; return what we have
        }
        return out
    }

    suspend fun copyInto(items: List<MediaItem>, tripRel: String, tripStart: Long, onProgress: (Int) -> Unit): Int =
        withContext(Dispatchers.IO) {
            val folder = "Photos " + SimpleDateFormat("yyyy-MM-dd", Locale.UK).format(Date(tripStart))
            val dest = library.ensureFolder(tripRel, folder)
            var done = 0
            for (item in items) {
                try {
                    val input = context.contentResolver.openInputStream(item.uri) ?: continue
                    library.importStream(dest, item.name, input)
                    done++
                    onProgress(done)
                } catch (e: Exception) {
                    // skip unreadable items
                }
            }
            done
        }
}
