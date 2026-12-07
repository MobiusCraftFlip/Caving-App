package com.caving.app

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.caving.app.cave.CaveNotification
import com.caving.app.cave.ScreenOff
import com.caving.app.cave.ScreenOffAdmin
import com.caving.app.data.SmsStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cave mode on a real (emulated) device, driven with UI Automator because it spans the lock
 * screen, the notification shade and the PIN prompt: showing over a PIN-locked lock screen,
 * getting back in from the notification, exiting only after unlocking, the screen turning
 * itself off, and an SMS queued in aeroplane mode sending when the signal comes back.
 *
 * Sets a PIN, the device admin and aeroplane mode on the device, and always undoes them.
 * Emulator only, like the other instrumented tests.
 */
@RunWith(AndroidJUnit4::class)
class CaveModeTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(inst)
    private val app = Fixtures.app
    private val prefs get() = Fixtures.container.prefs
    private val keyguard = app.getSystemService(KeyguardManager::class.java)
    private val power = app.getSystemService(PowerManager::class.java)
    private var screenTimeout = ""

    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).bufferedReader().use { it.readText() }

    private fun find(text: String, timeout: Long = TIMEOUT): UiObject2 =
        device.wait(Until.findObject(By.text(text)), timeout) ?: throw AssertionError("\"$text\" not on screen (${capture()})")

    /**
     * Saves a screenshot and the UI hierarchy to /data/local/tmp/caving-test-screens on the device
     * (copied there, because Gradle uninstalls the app, and its folder, after the tests).
     */
    private fun capture(): String {
        val dir = java.io.File(app.getExternalFilesDir(null), "test-screens").apply { mkdirs() }
        val name = "${javaClass.simpleName}-${SystemClock.elapsedRealtime()}"
        runCatching { device.takeScreenshot(java.io.File(dir, "$name.png")) }
        runCatching { device.dumpWindowHierarchy(java.io.File(dir, "$name.xml")) }
        shell("mkdir -p $SCREENS")
        shell("cp ${dir.path}/$name.png ${dir.path}/$name.xml $SCREENS/")
        return "saved $SCREENS/$name.png and .xml"
    }

    /** The text field labelled [label] (the label is a child of the editable field). */
    private fun field(label: String): UiObject2 =
        device.wait(Until.findObject(By.clazz("android.widget.EditText").hasDescendant(By.text(label))), TIMEOUT)
            ?: throw AssertionError("no field \"$label\" (${capture()})")

    private fun shows(text: String, timeout: Long = TIMEOUT) = device.wait(Until.hasObject(By.text(text)), timeout) == true

    /**
     * The lowest y a tap can safely use. With gesture navigation (Android 15's emulator) the
     * bottom of the screen belongs to system gestures, and a tap there never reaches the app.
     */
    private val safeBottom get() = device.displayHeight - (64 * app.resources.displayMetrics.density).toInt()

    /** Taps [obj] in its part above the gesture area (its middle, if that's clear of it). */
    private fun tap(obj: UiObject2) {
        val b = obj.visibleBounds
        val y = b.centerY().coerceAtMost(safeBottom).coerceIn(b.top + 2, maxOf(b.top + 2, b.bottom - 2))
        device.click(b.centerX(), y)
    }

    /** Runs [block] again (up to 3 times) if the screen changed under an element it was using. */
    private fun <T> retryStale(block: () -> T): T {
        repeat(2) {
            try {
                return block()
            } catch (_: androidx.test.uiautomator.StaleObjectException) {
                device.waitForIdle()
            }
        }
        return block()
    }

    /** Taps [text], finding it again if the screen changed between finding and tapping it. */
    private fun click(text: String) {
        for (attempt in 1..3) {
            try {
                tap(find(text))
                device.waitForIdle()
                return
            } catch (e: androidx.test.uiautomator.StaleObjectException) {
                if (attempt == 3) throw e
            }
        }
    }

    @Before
    fun setUp() {
        Fixtures.seedExamplePot()
        runBlocking {
            prefs.endCave()
            prefs.setCaveScreenOffSeconds(60)
            for (m in prefs.smsQueue.first()) prefs.removeSms(m.id)
        }
        val perms = listOf(Manifest.permission.SEND_SMS, Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE) +
            if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        for (p in perms) shell("pm grant ${app.packageName} $p")
        // Long enough that only cave mode can turn the screen off during a test.
        screenTimeout = shell("settings get system screen_off_timeout").trim()
        shell("settings put system screen_off_timeout 600000")
        wakeAndUnlock()
    }

    @After
    fun tearDown() {
        runBlocking { prefs.endCave() }
        CaveNotification.cancel(app)
        shell("locksettings clear --old $PIN")
        // Only the app can remove its own device admin (and Gradle can't uninstall it while active).
        val dpm = app.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(app, ScreenOffAdmin::class.java)
        if (dpm.isAdminActive(admin)) dpm.removeActiveAdmin(admin)
        shell("cmd connectivity airplane-mode disable")
        if (screenTimeout.toIntOrNull() != null) shell("settings put system screen_off_timeout $screenTimeout")
        wakeAndUnlock()
        inst.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            listOf(Stage.RESUMED, Stage.PAUSED, Stage.STOPPED, Stage.CREATED, Stage.STARTED)
                .flatMap { monitor.getActivitiesInStage(it) }
                .forEach(Activity::finish)
        }
    }

    private fun wakeAndUnlock() {
        device.wakeUp()
        shell("wm dismiss-keyguard")
        device.waitForIdle()
    }

    /** Taps [text] until [expected] appears, for taps the system may swallow during a transition. */
    private fun clickUntilShown(text: String, expected: String) {
        repeat(3) {
            click(text)
            if (shows(expected, 5_000)) return
        }
        find(expected) // fails with a screenshot
    }

    /** Closes the on-screen keyboard if it's showing (it covers the bottom of the screen). */
    private fun hideKeyboard() {
        if (shell("dumpsys input_method").contains("mInputShown=true")) {
            device.pressBack()
            device.waitForIdle()
        }
    }

    /** Scrolls up until [text] is on screen and clear of the gesture area at the bottom. */
    private fun scrollTo(text: String) {
        repeat(8) {
            val clear = retryStale { device.findObject(By.text(text))?.let { it.visibleBounds.bottom < safeBottom } == true }
            if (clear) return
            // Slowly, so the list doesn't fling: a tap on a list that's still moving only stops it.
            device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 4, 100)
            device.waitForIdle()
            SystemClock.sleep(500)
        }
    }

    /** From the library, through the checklist, as a person would. */
    private fun enterCaveMode() {
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        click("Caves")
        click("Example Pot")
        click("Enter cave mode here")
        find("Before you go underground")
        scrollTo("Start cave mode") // at the bottom of the checklist
        click("Start cave mode")
        if (!shows("Trip folder")) throw AssertionError("cave mode didn't open (${capture()})")
        assertTrue(runBlocking { prefs.caveState.first().active })
    }

    private fun lockAndWake() {
        device.sleep()
        SystemClock.sleep(1_500)
        device.wakeUp()
        device.waitForIdle()
    }

    @Test
    fun showsOverTheLockScreenAndExitNeedsTheUnlock() {
        enterCaveMode()
        shell("locksettings set-pin $PIN")

        lockAndWake()
        assertTrue("the phone is locked", keyguard.isKeyguardLocked)
        assertTrue("cave mode shows over the lock screen, without unlocking", shows("Trip folder"))

        // Home goes to the lock screen; the notification brings cave mode back, still without unlocking.
        device.pressHome()
        device.openNotification()
        click("Cave mode is on")
        assertTrue("back in from the notification", shows("Trip folder"))
        assertTrue("still locked", keyguard.isKeyguardLocked)

        // Exiting asks for the PIN. (Right after the notification shade closes, Android 15 can drop
        // the first tap, so tap again until the dialog shows.)
        clickUntilShown("Exit", "Exit cave mode?")
        // The dialog's Exit button is above the navigation bar's Exit.
        retryStale { tap(device.findObjects(By.text("Exit")).minByOrNull { it.visibleBounds.top }!!) }
        SystemClock.sleep(2_000)
        assertTrue("still in cave mode until the PIN is entered", runBlocking { prefs.caveState.first().active })
        shell("input text $PIN")
        shell("input keyevent KEYCODE_ENTER")
        assertTrue("the trip summary after unlocking", shows("Trip summary", 20_000))
        assertFalse(runBlocking { prefs.caveState.first().active })
        assertFalse(keyguard.isKeyguardLocked)
    }

    @Test
    fun screenTurnsOffWhenWokenAndLeftAlone() {
        shell("dpm set-active-admin ${app.packageName}/${ScreenOffAdmin::class.java.name}")
        assertTrue("screen auto-off is allowed", ScreenOff.isAllowed(app))
        enterCaveMode()

        lockAndWake()
        assertTrue(shows("Trip folder"))
        val woke = SystemClock.elapsedRealtime()
        val deadline = woke + (ScreenOff.WAKE_SECONDS + 15) * 1000L
        while (power.isInteractive && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(500)
        val after = (SystemClock.elapsedRealtime() - woke) / 1000.0
        assertFalse("the screen turned off by itself (after ${after}s)", power.isInteractive)
        assertTrue("not before the wake timeout (${after}s)", after >= ScreenOff.WAKE_SECONDS - 2)
    }

    @Test
    fun smsQueuedInAeroplaneModeSendsWhenTheSignalComesBack() {
        shell("cmd connectivity airplane-mode enable")
        enterCaveMode()
        click("Call/SMS")
        retryStale { field("Search contacts or type a number").text = "07700900123" }
        retryStale { field("Text message").text = "Out of the cave at 16:40" }
        hideKeyboard()
        scrollTo("Queue SMS (sends when signal found)")
        click("Queue SMS (sends when signal found)")
        fun status() = runBlocking { prefs.smsQueue.first() }.singleOrNull()?.status
        SystemClock.sleep(1_000)
        assertTrue("queued while there's no signal (${status()}; ${capture()})", status() == SmsStatus.QUEUED)

        shell("cmd connectivity airplane-mode disable")
        // SENDING means the app has handed the message to Android once the signal came back, which
        // is what this tests; SENT and DELIVERED depend on the emulator's simulated radio replying.
        val handedOver = listOf(SmsStatus.SENDING, SmsStatus.SENT, SmsStatus.DELIVERED)
        val deadline = SystemClock.elapsedRealtime() + 120_000
        while (status() !in handedOver && status() != SmsStatus.FAILED && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(1_000)
        assertTrue("sent once the signal came back (${status()}; ${capture()})", status() in handedOver)
    }

    private companion object {
        const val PIN = "1234"
        const val SCREENS = "/data/local/tmp/caving-test-screens"
        const val TIMEOUT = 15_000L
    }
}
