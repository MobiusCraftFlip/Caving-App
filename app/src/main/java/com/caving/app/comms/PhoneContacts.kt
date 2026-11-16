package com.caving.app.comms

import android.Manifest
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import com.caving.app.ui.common.hasPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PhoneContact(val name: String, val number: String, val label: String)

/** Reads the phone's own address book (local, works offline and over the lock screen). */
class PhoneContacts(private val context: Context) {

    fun hasPermission(): Boolean = context.hasPermission(Manifest.permission.READ_CONTACTS)

    /** Matches names and numbers; with a blank query returns starred (favourite) contacts. */
    suspend fun search(query: String, limit: Int = 25): List<PhoneContact> = withContext(Dispatchers.IO) {
        if (!hasPermission()) return@withContext emptyList()
        val q = query.trim()
        val uri = if (q.isEmpty()) Phone.CONTENT_URI else Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(q))
        val selection = if (q.isEmpty()) "${Phone.STARRED} = 1" else null
        val projection = arrayOf(Phone.DISPLAY_NAME_PRIMARY, Phone.NUMBER, Phone.TYPE, Phone.LABEL)
        val out = LinkedHashMap<String, PhoneContact>()
        try {
            context.contentResolver.query(uri, projection, selection, null, "${Phone.DISPLAY_NAME_PRIMARY} COLLATE NOCASE ASC")
                ?.use { c ->
                    while (c.moveToNext() && out.size < limit) {
                        val name = c.getString(0) ?: continue
                        val number = c.getString(1) ?: continue
                        val label = Phone.getTypeLabel(context.resources, c.getInt(2), c.getString(3)).toString()
                        // The same number often appears several times (e.g. from multiple accounts).
                        val key = name + "|" + number.filter { it.isDigit() || it == '+' }
                        out.putIfAbsent(key, PhoneContact(name, number, label))
                    }
                }
        } catch (e: SecurityException) {
            // permission revoked
        }
        out.values.toList()
    }
}
