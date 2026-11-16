package com.caving.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore by preferencesDataStore(name = "caving")

data class CaveState(val active: Boolean, val rootRel: String, val startedAt: Long)

/**
 * Where a document was zoomed to: [scale] relative to fit-to-screen, and the point at the centre
 * of the screen as a fraction of the page or image (so it survives rotating the phone).
 */
data class SavedZoom(val page: Int, val scale: Float, val centreX: Float, val centreY: Float)

data class TripRecord(val rootRel: String, val startedAt: Long, val endedAt: Long)

enum class SmsStatus { QUEUED, SENDING, SENT, DELIVERED, FAILED }

data class QueuedSms(
    val id: Long,
    val number: String,
    val body: String,
    /** Contact name for display, if the number came from the address book. */
    val name: String = "",
    val status: SmsStatus,
    val attempts: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
)

class Prefs(private val context: Context) {

    private object K {
        val CAVE_ACTIVE = booleanPreferencesKey("cave_active")
        val CAVE_ROOT = stringPreferencesKey("cave_root")
        val CAVE_STARTED = longPreferencesKey("cave_started")
        val LAST_ROOT = stringPreferencesKey("last_trip_root")
        val LAST_START = longPreferencesKey("last_trip_start")
        val LAST_END = longPreferencesKey("last_trip_end")
        val SMS_QUEUE = stringPreferencesKey("sms_queue")
        val FAVOURITES = stringSetPreferencesKey("favourites")
        val SCREEN_OFF = intPreferencesKey("cave_screen_off_seconds")
        fun page(path: String) = intPreferencesKey("page:$path")
        fun zoom(path: String) = stringPreferencesKey("zoom:$path")
    }

    private val ds get() = context.dataStore

    // ---- Cave mode ----

    val caveState: Flow<CaveState> = ds.data.map {
        CaveState(it[K.CAVE_ACTIVE] ?: false, it[K.CAVE_ROOT] ?: "", it[K.CAVE_STARTED] ?: 0L)
    }

    suspend fun startCave(rootRel: String) {
        ds.edit {
            it[K.CAVE_ACTIVE] = true
            it[K.CAVE_ROOT] = rootRel
            it[K.CAVE_STARTED] = System.currentTimeMillis()
        }
    }

    suspend fun endCave() {
        ds.edit {
            it[K.LAST_ROOT] = it[K.CAVE_ROOT] ?: ""
            it[K.LAST_START] = it[K.CAVE_STARTED] ?: 0L
            it[K.LAST_END] = System.currentTimeMillis()
            it[K.CAVE_ACTIVE] = false
        }
    }

    val lastTrip: Flow<TripRecord?> = ds.data.map {
        val start = it[K.LAST_START] ?: return@map null
        TripRecord(it[K.LAST_ROOT] ?: "", start, it[K.LAST_END] ?: start)
    }

    /** Cave mode turns the screen off after this many seconds without a touch; 0 = never. */
    val caveScreenOffSeconds: Flow<Int> = ds.data.map { it[K.SCREEN_OFF] ?: 60 }

    suspend fun setCaveScreenOffSeconds(v: Int) {
        ds.edit { it[K.SCREEN_OFF] = v }
    }

    // ---- Favourites (library-relative paths, shown at the top in cave mode) ----

    val favourites: Flow<Set<String>> = ds.data.map { it[K.FAVOURITES] ?: emptySet() }

    suspend fun toggleFavourite(rel: String) {
        ds.edit {
            val cur = it[K.FAVOURITES] ?: emptySet()
            it[K.FAVOURITES] = if (rel in cur) cur - rel else cur + rel
        }
    }

    /**
     * Keeps favourites pointing at the right place after a file or folder is renamed or moved
     * from [from] to [to] (everything inside a moved folder follows it). [to] null means deleted.
     */
    suspend fun pathChanged(from: String, to: String?) {
        ds.edit {
            val cur = it[K.FAVOURITES] ?: return@edit
            it[K.FAVOURITES] = cur.mapNotNull { p -> remapPath(p, from, to) }.toSet()
        }
    }

    // ---- Viewer position ----

    suspend fun pageFor(path: String): Int = ds.data.first()[K.page(path)] ?: 0

    suspend fun setPage(path: String, page: Int) {
        ds.edit { it[K.page(path)] = page }
    }

    suspend fun zoomFor(path: String): SavedZoom? = ds.data.first()[K.zoom(path)]?.let { s ->
        runCatching {
            val p = s.split('|')
            SavedZoom(p[0].toInt(), p[1].toFloat(), p[2].toFloat(), p[3].toFloat())
        }.getOrNull()
    }

    suspend fun setZoom(path: String, z: SavedZoom) {
        ds.edit { it[K.zoom(path)] = "${z.page}|${z.scale}|${z.centreX}|${z.centreY}" }
    }

    // ---- SMS queue ----

    val smsQueue: Flow<List<QueuedSms>> = ds.data.map { decodeQueue(it[K.SMS_QUEUE]) }

    suspend fun enqueueSms(number: String, body: String, name: String = "") {
        editQueue { q ->
            // Ids must be unique: they key the queue and the sent/delivered reports.
            val id = maxOf(System.currentTimeMillis(), (q.maxOfOrNull { it.id } ?: 0L) + 1)
            q + QueuedSms(id = id, number = number, body = body, name = name, status = SmsStatus.QUEUED)
        }
    }

    suspend fun updateSms(id: Long, transform: (QueuedSms) -> QueuedSms) {
        editQueue { q -> q.map { if (it.id == id) transform(it) else it } }
    }

    suspend fun removeSms(id: Long) {
        editQueue { q -> q.filterNot { it.id == id } }
    }

    suspend fun clearFinishedSms() {
        editQueue { q -> q.filterNot { it.status == SmsStatus.SENT || it.status == SmsStatus.DELIVERED } }
    }

    /**
     * Atomically marks messages that should be sent now as SENDING and returns them, so the
     * same message can never be picked up twice.
     */
    suspend fun claimForSending(includeFailed: Boolean, maxAttempts: Int): List<QueuedSms> {
        var claimed = emptyList<QueuedSms>()
        editQueue { q ->
            val out = q.map {
                val take = it.status == SmsStatus.QUEUED ||
                    (includeFailed && it.status == SmsStatus.FAILED && it.attempts < maxAttempts)
                if (take) it.copy(status = SmsStatus.SENDING, attempts = it.attempts + 1) else it
            }
            claimed = out.filterIndexed { i, m -> m.status == SmsStatus.SENDING && q[i].status != SmsStatus.SENDING }
            out
        }
        return claimed
    }

    private suspend fun editQueue(transform: (List<QueuedSms>) -> List<QueuedSms>) {
        ds.edit { p -> p[K.SMS_QUEUE] = encodeQueue(transform(decodeQueue(p[K.SMS_QUEUE]))) }
    }

    companion object {
        private fun encodeQueue(list: List<QueuedSms>) = JSONArray().apply {
            list.forEach {
                put(
                    JSONObject()
                        .put("id", it.id).put("number", it.number).put("body", it.body).put("name", it.name)
                        .put("status", it.status.name).put("attempts", it.attempts).put("createdAt", it.createdAt)
                )
            }
        }.toString()

        /** [path] after [from] became [to] (null = deleted). Unrelated paths are unchanged. */
        fun remapPath(path: String, from: String, to: String?): String? = when {
            path == from -> to
            path.startsWith("$from/") -> to?.let { it + path.substring(from.length) }
            else -> path
        }

        // A corrupt value must never crash cave mode, so it reads as an empty queue.
        private fun decodeQueue(s: String?): List<QueuedSms> =
            runCatching { decodeQueueOrThrow(s) }.getOrDefault(emptyList())

        private fun decodeQueueOrThrow(s: String?): List<QueuedSms> {
            if (s.isNullOrEmpty()) return emptyList()
            val a = JSONArray(s)
            return List(a.length()) {
                val o = a.getJSONObject(it)
                QueuedSms(
                    id = o.getLong("id"),
                    number = o.getString("number"),
                    body = o.getString("body"),
                    name = o.optString("name", ""),
                    status = runCatching { SmsStatus.valueOf(o.getString("status")) }.getOrDefault(SmsStatus.FAILED),
                    attempts = o.optInt("attempts", 0),
                    createdAt = o.optLong("createdAt", 0L),
                )
            }
        }
    }
}
