package com.caving.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore by preferencesDataStore(name = "caving")

data class CaveState(val active: Boolean, val rootRel: String, val startedAt: Long)

data class TripRecord(val rootRel: String, val startedAt: Long, val endedAt: Long)

data class Contact(val name: String, val number: String)

enum class SmsStatus { QUEUED, SENDING, SENT, DELIVERED, FAILED }

data class QueuedSms(
    val id: Long,
    val number: String,
    val body: String,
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
        val BRIGHTNESS = floatPreferencesKey("cave_brightness")
        val INVERT = booleanPreferencesKey("invert_documents")
        val CONTACTS = stringPreferencesKey("contacts")
        val TEMPLATES = stringPreferencesKey("sms_templates")
        val SMS_QUEUE = stringPreferencesKey("sms_queue")
        fun page(path: String) = intPreferencesKey("page:$path")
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

    /** Screen brightness in cave mode, 0..1; negative means "use system brightness". */
    val brightness: Flow<Float> = ds.data.map { it[K.BRIGHTNESS] ?: 0.15f }

    suspend fun setBrightness(v: Float) {
        ds.edit { it[K.BRIGHTNESS] = v }
    }

    /** Show PDFs and images with inverted colours (white paper becomes black, saving OLED power). */
    val invertDocuments: Flow<Boolean> = ds.data.map { it[K.INVERT] ?: true }

    suspend fun setInvertDocuments(v: Boolean) {
        ds.edit { it[K.INVERT] = v }
    }

    // ---- Viewer position ----

    suspend fun pageFor(path: String): Int = ds.data.first()[K.page(path)] ?: 0

    suspend fun setPage(path: String, page: Int) {
        ds.edit { it[K.page(path)] = page }
    }

    // ---- Contacts & templates ----

    val contacts: Flow<List<Contact>> = ds.data.map { decodeContacts(it[K.CONTACTS]) }

    suspend fun setContacts(list: List<Contact>) {
        ds.edit { it[K.CONTACTS] = encodeContacts(list) }
    }

    val templates: Flow<List<String>> = ds.data.map { p ->
        p[K.TEMPLATES]?.let { s -> JSONArray(s).let { a -> List(a.length()) { a.getString(it) } } }
            ?: DEFAULT_TEMPLATES
    }

    suspend fun setTemplates(list: List<String>) {
        ds.edit { it[K.TEMPLATES] = JSONArray(list).toString() }
    }

    // ---- SMS queue ----

    val smsQueue: Flow<List<QueuedSms>> = ds.data.map { decodeQueue(it[K.SMS_QUEUE]) }

    suspend fun enqueueSms(number: String, body: String) {
        editQueue { it + QueuedSms(System.currentTimeMillis(), number, body, SmsStatus.QUEUED) }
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
        val DEFAULT_TEMPLATES = listOf(
            "Out of the cave safe, all OK.",
            "Running late but all OK. Will update when out.",
            "Need assistance. Call me back.",
        )

        private fun encodeContacts(list: List<Contact>) = JSONArray().apply {
            list.forEach { put(JSONObject().put("name", it.name).put("number", it.number)) }
        }.toString()

        private fun decodeContacts(s: String?): List<Contact> {
            if (s.isNullOrEmpty()) return emptyList()
            val a = JSONArray(s)
            return List(a.length()) { a.getJSONObject(it).let { o -> Contact(o.getString("name"), o.getString("number")) } }
        }

        private fun encodeQueue(list: List<QueuedSms>) = JSONArray().apply {
            list.forEach {
                put(
                    JSONObject()
                        .put("id", it.id).put("number", it.number).put("body", it.body)
                        .put("status", it.status.name).put("attempts", it.attempts).put("createdAt", it.createdAt)
                )
            }
        }.toString()

        private fun decodeQueue(s: String?): List<QueuedSms> {
            if (s.isNullOrEmpty()) return emptyList()
            val a = JSONArray(s)
            return List(a.length()) {
                val o = a.getJSONObject(it)
                QueuedSms(
                    id = o.getLong("id"),
                    number = o.getString("number"),
                    body = o.getString("body"),
                    status = runCatching { SmsStatus.valueOf(o.getString("status")) }.getOrDefault(SmsStatus.FAILED),
                    attempts = o.optInt("attempts", 0),
                    createdAt = o.optLong("createdAt", 0L),
                )
            }
        }
    }
}
