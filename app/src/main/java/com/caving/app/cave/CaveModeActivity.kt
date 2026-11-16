package com.caving.app.cave

import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
