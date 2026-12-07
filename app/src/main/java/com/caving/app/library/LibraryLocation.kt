package com.caving.app.library

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Where the library lives: the app's own folder in shared storage,
 * `Android/data/com.caving.app/files/library`. Android gives the app this folder without any
 * permission, other apps can't read it (Android 11+), and it's still reachable from a computer:
 * `adb shell` and `adb push`/`pull` work with a release build, and most phones show it over USB
 * file transfer (MTP). It's deleted when the app is uninstalled, as private storage is.
 *
 * Older versions kept the library in private storage (`files/library`), which only a debug build
 * could reach over adb (`run-as`). [libraryDir] moves such a library across the first time.
 */
object LibraryLocation {
    private const val TAG = "LibraryLocation"

    fun libraryDir(context: Context): File =
        choose(File(context.filesDir, "library"), context.getExternalFilesDir(null)?.let { File(it, "library") })

    /**
     * The shared folder [external] if the app can write to it, else [private]. [external] is null
     * when shared storage isn't available. It can also be unwritable: if something other than the
     * app (e.g. `adb shell mkdir`) created `Android/data/com.caving.app` before the app first ran,
     * Android doesn't give the folder to the app. Falling back keeps the app working instead of
     * crashing on every start; clearing the app's storage fixes the folder.
     */
    fun choose(private: File, external: File?): File {
        if (external == null || !writable(external)) {
            if (external != null) Log.w(TAG, "Can't write to $external; keeping the library in private storage")
            return private
        }
        moveIfNeeded(private, external)
        return external
    }

    private fun writable(dir: File): Boolean = (dir.isDirectory || dir.mkdirs()) && dir.canWrite()

    /**
     * Moves the library from [from] to [to] if [to] holds nothing yet. The two are on different
     * filesystems, so it copies and then deletes; if the copy fails part way, [from] is kept and
     * the next start tries again.
     */
    fun moveIfNeeded(from: File, to: File): Boolean {
        if (!from.isDirectory || from.list().isNullOrEmpty()) return false
        if (to.isDirectory && !to.list().isNullOrEmpty()) return false
        return try {
            to.mkdirs()
            if (!from.copyRecursively(to, overwrite = true)) error("copy stopped")
            from.deleteRecursively()
            true
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't move the library to $to", e)
            to.deleteRecursively()
            false
        }
    }
}
