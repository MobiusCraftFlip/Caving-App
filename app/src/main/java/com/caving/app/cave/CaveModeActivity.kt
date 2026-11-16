package com.caving.app.cave

import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.caving.app.MainActivity
import com.caving.app.comms.SmsQueueProcessor
import com.caving.app.container
import com.caving.app.ui.theme.CaveTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Cave mode. Shown over the lock screen, so pressing power brings you straight back here
 * without unlocking, while the rest of the phone stays locked. No services, no wake locks:
 * the screen times out normally and nothing runs while it is off.
 */
class CaveModeActivity : ComponentActivity() {

    // ---- Idle screen-off ----
    // A show-when-locked app gets the full system screen timeout, while the lock screen turns
    // off after ~10 s. With the device-admin permission, cave mode turns the screen off itself.
    private val handler = Handler(Looper.getMainLooper())
    private val screenOffTask = Runnable { idleTimeout() }
    private var idleSeconds = 60
    private var screenOffAllowed = false
    private var touchedSinceWake = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)

        val c = container
        val state = runBlocking { c.prefs.caveState.first() }
        if (!state.active) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        enableEdgeToEdge(SystemBarStyle.dark(Color.BLACK), SystemBarStyle.dark(Color.BLACK))

        // Lets the user get back in from the lock screen if they leave the app.
        CaveNotification.show(applicationContext)

        lifecycleScope.launch {
            c.prefs.caveScreenOffSeconds.collect {
                idleSeconds = it
                scheduleScreenOff()
            }
        }

        // Sends queued SMS as soon as there is signal; idle (no listeners) when the queue is empty.
        lifecycleScope.launch { SmsQueueProcessor(c.prefs, c.radio, c.sms).run() }

        val rootRel = if (c.library.exists(state.rootRel)) state.rootRel else ""
        setContent {
            CaveTheme {
                CaveNav(
                    container = c,
                    rootRel = rootRel,
                    tripStartedAt = state.startedAt,
                    onExit = ::requestExit,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Resumed = the screen was just woken (or we came back from another screen).
        screenOffAllowed = ScreenOff.isAllowed(this)
        touchedSinceWake = false
        scheduleScreenOff()
    }

    override fun onPause() {
        handler.removeCallbacks(screenOffTask)
        super.onPause()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        touchedSinceWake = true
        scheduleScreenOff()
    }

    private fun scheduleScreenOff() {
        handler.removeCallbacks(screenOffTask)
        if (!screenOffAllowed || idleSeconds <= 0 || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val seconds = if (touchedSinceWake) idleSeconds else minOf(ScreenOff.WAKE_SECONDS, idleSeconds)
        handler.postDelayed(screenOffTask, seconds * 1000L)
    }

    private fun idleTimeout() {
        // Typing on the keyboard goes to the keyboard's window, not ours, so it never counts as
        // a touch here. Don't switch off mid-note; check again later.
        val typing = ViewCompat.getRootWindowInsets(window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (typing) {
            handler.postDelayed(screenOffTask, idleSeconds * 1000L)
            return
        }
        ScreenOff.now(this)
    }

    /** Leaving cave mode requires unlocking, so a found or borrowed phone stays protected. */
    private fun requestExit() {
        val km = getSystemService(KeyguardManager::class.java)
        if (km != null && km.isKeyguardLocked) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = exitCaveMode()
            })
        } else {
            exitCaveMode()
        }
    }

    private fun exitCaveMode() {
        val c = container
        lifecycleScope.launch {
            c.prefs.endCave()
            CaveNotification.cancel(applicationContext)
            startActivity(
                Intent(this@CaveModeActivity, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_SHOW_SUMMARY, true)
            )
            finish()
        }
    }
}
