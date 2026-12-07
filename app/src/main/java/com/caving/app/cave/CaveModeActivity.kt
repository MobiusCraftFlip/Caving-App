package com.caving.app.cave

import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.lifecycleScope
import com.caving.app.MainActivity
import com.caving.app.comms.SmsQueueProcessor
import com.caving.app.container
import com.caving.app.ui.theme.CaveTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.math.hypot

/**
 * Cave mode. Shown over the lock screen, so pressing power brings you straight back here
 * without unlocking, while the rest of the phone stays locked. No services, no wake locks:
 * the screen times out normally and nothing runs while it is off.
 */
class CaveModeActivity : ComponentActivity() {

    // ---- Idle screen-off ----
    // A show-when-locked app gets the full system screen timeout, while the lock screen turns
    // off after ~10 s. With the device-admin permission, cave mode turns the screen off itself:
    //  - woken and never touched:           after ScreenOff.WAKE_SECONDS
    //  - after the last touch:              after idleSeconds (the checklist setting)
    //  - touched, but nothing happening:    ScreenOff.AIMLESS_SECONDS after the last real activity
    //    (scroll, pan, zoom, navigation or typing), so taps in a pocket can't keep it on.
    private val handler = Handler(Looper.getMainLooper())
    private val screenOffTask = Runnable { ScreenOff.now(this) }
    private var idleSeconds = 60
    private var screenOffAllowed = false
    /** Between onResume and onPause. (The lifecycle only reports RESUMED after onResume returns,
     * too late for the scheduling done in onResume.) */
    private var resumed = false
    private var wokeAt = 0L
    private var lastTouch = 0L
    private var lastActivity = 0L
    private var touchedSinceWake = false
    /** Touched since the last real activity: those touches haven't done anything (yet). */
    private var aimlessTouch = false
    private var downX = 0f
    private var downY = 0f
    private var gestureCounted = false
    private val moveSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop * 2f }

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
            CompositionLocalProvider(LocalUserActivity provides ::userActivity) {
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
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // Resumed = the screen was just woken (or we came back from another screen).
        screenOffAllowed = ScreenOff.isAllowed(this)
        val now = SystemClock.elapsedRealtime()
        wokeAt = now
        lastActivity = now
        touchedSinceWake = false
        aimlessTouch = false
        scheduleScreenOff()
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(screenOffTask)
        super.onPause()
    }

    /** Called for every touch-down (and key press) anywhere in the activity's window. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        lastTouch = SystemClock.elapsedRealtime()
        touchedSinceWake = true
        aimlessTouch = true
        scheduleScreenOff()
    }

    /** Spots real gestures app-wide: a finger moving (scroll, pan) or a second finger (pinch). */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                gestureCounted = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> countGesture()
            MotionEvent.ACTION_MOVE ->
                if (!gestureCounted && hypot(ev.x - downX, ev.y - downY) > moveSlop) countGesture()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun countGesture() {
        gestureCounted = true
        userActivity()
    }

    /** Real use: a gesture here, or navigation and typing reported by the UI. */
    private fun userActivity() {
        val now = SystemClock.elapsedRealtime()
        lastActivity = now
        lastTouch = now
        touchedSinceWake = true
        aimlessTouch = false
        scheduleScreenOff()
    }

    private fun scheduleScreenOff() {
        handler.removeCallbacks(screenOffTask)
        if (!screenOffAllowed || idleSeconds <= 0 || !resumed) return
        var deadline = if (touchedSinceWake) lastTouch + idleSeconds * 1000L
        else wokeAt + minOf(ScreenOff.WAKE_SECONDS, idleSeconds) * 1000L
        if (aimlessTouch) deadline = minOf(deadline, lastActivity + ScreenOff.AIMLESS_SECONDS * 1000L)
        handler.postDelayed(screenOffTask, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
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
