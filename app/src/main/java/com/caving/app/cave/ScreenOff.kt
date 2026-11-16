package com.caving.app.cave

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Report real use (navigating, typing) from the UI so cave mode doesn't turn the screen off.
 * Scrolling, panning and zooming are detected automatically. Does nothing outside cave mode.
 */
val LocalUserActivity = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * Device admin used for one thing only: turning the screen off ("force-lock") when cave mode
 * has been left untouched. Android otherwise keeps a show-when-locked app on screen for the full
 * system timeout, while the normal lock screen turns off after about 10 seconds.
 */
class ScreenOffAdmin : DeviceAdminReceiver()

object ScreenOff {
    /** Woken but never touched (e.g. in a pocket): turn off as quickly as the lock screen would. */
    const val WAKE_SECONDS = 15

    /** Touched but nothing actually happening (taps in a pocket): off this long after the last real use. */
    const val AIMLESS_SECONDS = 60

    /** Choices offered on the checklist; 0 = never. */
    val CHOICES = listOf(0, 30, 60, 120)

    private fun component(context: Context) = ComponentName(context, ScreenOffAdmin::class.java)

    private fun dpm(context: Context) = context.getSystemService(DevicePolicyManager::class.java)

    fun isAllowed(context: Context): Boolean = dpm(context)?.isAdminActive(component(context)) == true

    /** Opens the system screen that asks the user to allow it. */
    fun requestIntent(context: Context): Intent =
        Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component(context))
            .putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Lets cave mode turn the screen off when it isn't being used, to save battery. " +
                    "This is the only thing it is used for.",
            )

    /** Turns the screen off (and locks, which cave mode shows over anyway). */
    fun now(context: Context): Boolean =
        runCatching { dpm(context)?.lockNow(); true }.getOrDefault(false)
}
