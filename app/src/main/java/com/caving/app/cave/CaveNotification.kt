package com.caving.app.cave

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.caving.app.R
import com.caving.app.container
import com.caving.app.ui.common.hasPermission
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * A persistent notification while cave mode is active. Because CaveModeActivity is declared
 * showWhenLocked, tapping this on the lock screen opens it WITHOUT unlocking, so the app can
 * always be reopened even after pressing Home or swiping it away. A static notification costs
 * no battery; there is no service behind it.
 */
object CaveNotification {
    /**
     * Default importance, but with no sound or vibration. A low-importance ("silent") channel
     * would be quieter on paper, but stock Android hides silent notifications on the lock
     * screen by default, which is where this one is needed. Channels can't change importance
     * once created, so this replaces the old low-importance channel [OLD_CHANNEL].
     */
    private const val CHANNEL = "cave_mode_lock_screen"
    private const val OLD_CHANNEL = "cave_mode"
    private const val ID = 1

    fun show(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !context.hasPermission(Manifest.permission.POST_NOTIFICATIONS)
        ) return

        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.deleteNotificationChannel(OLD_CHANNEL)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Cave mode", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Reopen cave mode from the lock screen"
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
            )
        }

        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, CaveModeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Android 14+ lets users swipe away ongoing notifications; put it straight back.
        val deleted = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, CaveNotificationReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_cave)
            .setContentTitle("Cave mode is on")
            .setContentText("Tap to open. No unlock needed.")
            .setContentIntent(open)
            .setDeleteIntent(deleted)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(ID, n)
        } catch (_: SecurityException) {
        }
    }

    fun cancel(context: Context) {
        NotificationManagerCompat.from(context).cancel(ID)
    }
}

/** Re-posts the notification if it was dismissed while cave mode is still active. */
class CaveNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.container
        val pending = goAsync()
        c.appScope.launch {
            try {
                if (c.prefs.caveState.first().active) CaveNotification.show(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}
