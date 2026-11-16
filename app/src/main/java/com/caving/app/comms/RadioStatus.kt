package com.caving.app.comms

import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

data class RadioState(
    val airplane: Boolean,
    /** null when the service state can't be read (READ_PHONE_STATE missing, or no telephony). */
    val inService: Boolean?,
    val bars: Int,
) {
    /** When signal can't be detected, sending is still attempted rather than blocked forever. */
    val canSend: Boolean get() = !airplane && inService != false
}

/**
 * Observes aeroplane mode and cellular service. Everything here is listener based and only
 * active while a flow is being collected, so nothing runs when no screen needs it.
 */
class RadioStatus(private val context: Context) {

    fun isAirplaneOn(): Boolean =
        Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0

    fun airplaneMode(): Flow<Boolean> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(isAirplaneOn())
            }
        }
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON), false, observer
        )
        trySend(isAirplaneOn())
        awaitClose { context.contentResolver.unregisterContentObserver(observer) }
    }.distinctUntilChanged()

    private fun service(): Flow<Pair<Boolean?, Int>> = callbackFlow {
        val tm = context.getSystemService(TelephonyManager::class.java)
        var inService: Boolean? = null
        var bars = 0
        fun emit() = trySend(inService to bars)

        if (tm == null) {
            emit()
            awaitClose { }
            return@callbackFlow
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val cb = object : TelephonyCallback(),
                TelephonyCallback.ServiceStateListener,
                TelephonyCallback.SignalStrengthsListener {
                override fun onServiceStateChanged(state: ServiceState) {
                    inService = state.state == ServiceState.STATE_IN_SERVICE
                    emit()
                }

                override fun onSignalStrengthsChanged(strength: SignalStrength) {
                    bars = strength.level
                    // Wait for the first service state, so "unknown" is never reported by mistake.
                    if (inService != null) emit()
                }
            }
            try {
                tm.registerTelephonyCallback(context.mainExecutor, cb)
            } catch (e: SecurityException) {
                emit()
                awaitClose { }
                return@callbackFlow
            }
            // No placeholder emit: registering delivers the current state straight away, and
            // null would mean "unknown, try anyway".
            awaitClose { tm.unregisterTelephonyCallback(cb) }
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onServiceStateChanged(state: ServiceState) {
                    inService = state.state == ServiceState.STATE_IN_SERVICE
                    emit()
                }

                @Deprecated("Deprecated in Java")
                override fun onSignalStrengthsChanged(strength: SignalStrength) {
                    bars = strength.level
                    // Wait for the first service state, so "unknown" is never reported by mistake.
                    if (inService != null) emit()
                }
            }
            @Suppress("DEPRECATION")
            try {
                tm.listen(listener, PhoneStateListener.LISTEN_SERVICE_STATE or PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
            } catch (e: SecurityException) {
                emit()
                awaitClose { }
                return@callbackFlow
            }
            @Suppress("DEPRECATION")
            awaitClose { tm.listen(listener, PhoneStateListener.LISTEN_NONE) }
        }
    }.flowOn(Dispatchers.Main)

    fun state(): Flow<RadioState> =
        combine(airplaneMode(), service()) { airplane, (svc, bars) ->
            RadioState(airplane, if (airplane) false else svc, if (airplane) 0 else bars)
        }.distinctUntilChanged()
}
