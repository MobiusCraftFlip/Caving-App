package com.caving.app.comms

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.caving.app.container
import com.caving.app.data.Prefs
import com.caving.app.data.QueuedSms
import com.caving.app.data.SmsStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class SmsSender(private val context: Context) {

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    /** Hands the message to the radio. Results arrive at [SmsResultReceiver]. */
    fun send(msg: QueuedSms): Boolean {
        if (!hasPermission()) return false
        val sms: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        val parts = sms.divideMessage(msg.body)
        val sent = resultIntent(msg.id, SmsResultReceiver.ACTION_SENT, parts.size)
        val delivered = resultIntent(msg.id, SmsResultReceiver.ACTION_DELIVERED, parts.size)
        return try {
            sms.sendMultipartTextMessage(
                msg.number,
                null,
                parts,
                ArrayList(List(parts.size) { sent }),
                ArrayList(List(parts.size) { delivered }),
            )
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun resultIntent(id: Long, action: String, parts: Int): PendingIntent {
        val intent = Intent(context, SmsResultReceiver::class.java)
            .setAction(action)
            .putExtra(SmsResultReceiver.EXTRA_ID, id)
            .putExtra(SmsResultReceiver.EXTRA_PARTS, parts)
        val code = (id xor (id ushr 32)).toInt() * 2 + if (action == SmsResultReceiver.ACTION_SENT) 0 else 1
        return PendingIntent.getBroadcast(
            context, code, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun isEmergencyNumber(number: String): Boolean {
        val digits = number.filter { it.isDigit() || it == '+' }
        if (digits in FALLBACK_EMERGENCY) return true
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.getSystemService(TelephonyManager::class.java)?.isEmergencyNumber(digits) == true
            } else {
                @Suppress("DEPRECATION")
                PhoneNumberUtils.isEmergencyNumber(digits)
            }
        } catch (e: Exception) {
            false
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 3
        private val FALLBACK_EMERGENCY = setOf("999", "112", "911", "000", "110", "119", "118")
    }
}

/** Receives sent / delivered reports for SMS parts. Manifest registered so results survive the activity. */
class SmsResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, -1L)
        if (id < 0) return
        val ok = resultCode == Activity.RESULT_OK
        val pending = goAsync()
        val c = context.container
        c.appScope.launch {
            try {
                c.prefs.updateSms(id) { m ->
                    when (intent.action) {
                        ACTION_SENT -> when {
                            !ok -> m.copy(status = SmsStatus.FAILED)
                            // A late "sent" for one part must not downgrade a delivered/failed message.
                            m.status == SmsStatus.SENDING -> m.copy(status = SmsStatus.SENT)
                            else -> m
                        }
                        ACTION_DELIVERED -> if (ok && m.status != SmsStatus.FAILED) m.copy(status = SmsStatus.DELIVERED) else m
                        else -> m
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_SENT = "com.caving.app.SMS_SENT"
        const val ACTION_DELIVERED = "com.caving.app.SMS_DELIVERED"
        const val EXTRA_ID = "id"
        const val EXTRA_PARTS = "parts"
    }
}

/**
 * Sends queued messages as soon as there is signal. Radio listeners are only registered while
 * there is something waiting to send. Failed messages are retried when signal is regained.
 */
class SmsQueueProcessor(
    private val prefs: Prefs,
    private val radio: RadioStatus,
    private val sender: SmsSender,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun run() {
        val needsRadio = prefs.smsQueue.map { q ->
            q.any { it.status == SmsStatus.QUEUED || (it.status == SmsStatus.FAILED && it.attempts < SmsSender.MAX_ATTEMPTS) }
        }.distinctUntilChanged()

        val canSend = needsRadio.flatMapLatest { needed ->
            if (needed) radio.state().map { it.canSend }.distinctUntilChanged() else flowOf(false)
        }

        var hadSignal = false
        combine(canSend, prefs.smsQueue) { c, q -> c to q.count { it.status == SmsStatus.QUEUED } }
            .distinctUntilChanged()
            .collect { (ok, _) ->
                if (!ok) {
                    hadSignal = false
                    return@collect
                }
                val regained = !hadSignal
                hadSignal = true
                val batch = prefs.claimForSending(includeFailed = regained, maxAttempts = SmsSender.MAX_ATTEMPTS)
                for (msg in batch) {
                    if (!sender.send(msg)) prefs.updateSms(msg.id) { it.copy(status = SmsStatus.FAILED) }
                }
            }
    }
}
