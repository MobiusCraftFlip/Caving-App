package com.caving.app.sync

import android.content.Context
import android.os.Build
import com.caving.app.library.LibraryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Syncing the library with the shared cloud library, only when asked ("Sync now"): never in
 * the background, and not from cave mode. The settings are in private storage (`files/cloud.json`),
 * typed in here or sent from the desktop manager over USB. The manager can't write to private
 * storage, so it leaves them in the app's shared folder ([MANAGER_FILE], beside the library), and
 * [config] moves them into private storage and deletes that copy the next time it's called.
 */
class CloudSync(context: Context, private val library: LibraryRepository, private val scope: CoroutineScope) {
    private val configFile = File(context.filesDir, "cloud.json")
    private val fromManager = context.getExternalFilesDir(null)?.let { File(it, MANAGER_FILE) }
    private val engine = SyncEngine(
        root = library.root,
        stateFile = File(context.filesDir, "sync-state.tsv"),
        baseDir = File(context.filesDir, "sync-base"),
        deviceName = Build.MODEL ?: "phone",
    )
    private val lock = Any()

    data class Status(
        val running: Boolean = false,
        val progress: String = "",
        /** The last sync's summary or error, and whether it was an error. */
        val message: String? = null,
        val failed: Boolean = false,
        /** Bumped when a sync finishes, so screens can show [message] once. */
        val finished: Int = 0,
        val lastSync: Long = 0,
    )

    private val _status = MutableStateFlow(Status(lastSync = runCatching { engine.lastSync(config().identity) }.getOrDefault(0)))
    val status: StateFlow<Status> = _status

    fun config(): CloudConfig {
        importFromManager()
        return CloudConfig.load(configFile)
    }

    /** Takes settings sent by the manager into private storage, so the secret key doesn't stay in shared storage. */
    private fun importFromManager() {
        val file = fromManager?.takeIf { it.isFile } ?: return
        val cfg = CloudConfig.load(file)
        if (cfg != CloudConfig()) CloudConfig.save(configFile, cfg)
        file.delete()
    }

    fun saveConfig(cfg: CloudConfig) {
        CloudConfig.save(configFile, cfg)
        _status.value = _status.value.copy(lastSync = runCatching { engine.lastSync(cfg.identity) }.getOrDefault(0))
    }

    /** Checks the settings: lists the cloud library. Returns how many files it has. */
    suspend fun test(cfg: CloudConfig): Int = withContext(Dispatchers.IO) {
        S3Client(cfg).listAll(cfg.keyPrefix).count { !it.key.endsWith("/") }
    }

    /** Forgets what was synced: the next sync keeps everything on both sides (nothing is deleted). */
    fun startAfresh() = synchronized(lock) {
        engine.reset()
        _status.value = _status.value.copy(lastSync = 0)
    }

    fun syncNow() {
        if (_status.value.running) return
        val cfg = config()
        if (!cfg.isComplete) {
            finish("Set up the cloud library first (Cloud sync settings)", failed = true)
            return
        }
        _status.value = _status.value.copy(running = true, progress = "Connecting…")
        scope.launch(Dispatchers.IO) {
            val result = runCatching {
                synchronized(lock) {
                    engine.sync(S3Remote(S3Client(cfg), cfg.keyPrefix), cfg.identity) { p ->
                        _status.value = _status.value.copy(progress = p)
                    }
                }
            }
            result.onSuccess { r ->
                if (r.changedHere) library.notifyChanged()
                finish(r.summary(), failed = r.failed.isNotEmpty())
            }.onFailure { e ->
                library.notifyChanged()
                finish("Sync failed: ${e.message ?: e.javaClass.simpleName}", failed = true)
            }
        }
    }

    private fun finish(message: String, failed: Boolean) {
        val s = _status.value
        _status.value = s.copy(
            running = false,
            progress = "",
            message = message,
            failed = failed,
            finished = s.finished + 1,
            lastSync = runCatching { engine.lastSync(config().identity) }.getOrDefault(s.lastSync),
        )
    }

    companion object {
        /** Settings sent by the desktop manager, in the app's shared folder (`Android/data/<package>/files`). */
        const val MANAGER_FILE = "cloud.json"
    }
}
