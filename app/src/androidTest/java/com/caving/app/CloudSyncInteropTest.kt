package com.caving.app

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.caving.app.library.DocType
import com.caving.app.library.Route
import com.caving.app.library.RoutePoint
import com.caving.app.sync.CloudSync
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The app's half of the end-to-end cloud test, run by the manager's
 * `emulator_cloud_sync_end_to_end` (management_app/src/emulator_tests.rs), which fills an S3
 * bucket, sends its settings to the phone, runs [syncsTheManagersLibrary] then
 * [syncsTheAppsChanges], and checks the bucket afterwards. Syncs go through the library's sync
 * button, as a person would.
 *
 * Skipped unless the instrumentation argument `cloudsync` is `1`.
 */
@RunWith(AndroidJUnit4::class)
class CloudSyncInteropTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val repo get() = Fixtures.repo
    private val cloud get() = Fixtures.container.cloud

    @Before
    fun start() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("cloudsync") == "1")
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun stop() {
        if (::scenario.isInitialized) scenario.close()
    }

    /** Taps the sync button and waits for the sync to finish; fails with its message if it failed. */
    private fun syncThroughTheUi() {
        val before = cloud.status.value.finished
        compose.waitForDescription("Sync with the cloud library")
        compose.onNodeWithContentDescription("Sync with the cloud library").performClick()
        compose.waitUntil(120_000) { cloud.status.value.finished > before && !cloud.status.value.running }
        val s = cloud.status.value
        assertFalse("sync failed: ${s.message}", s.failed)
    }

    @Test
    fun syncsTheManagersLibrary() = runBlocking {
        Fixtures.clearLibrary()
        syncThroughTheUi()

        // The app takes the settings the manager sent as soon as it starts (here, when the test
        // process started): they're in private storage now, and the copy beside the library is gone.
        val sent = File(Fixtures.app.getExternalFilesDir(null), CloudSync.MANAGER_FILE)
        assertFalse("the settings sent by the manager were moved into private storage", sent.exists())
        assertTrue(cloud.config().prefix.startsWith("caving-e2e-"))
        val cave = repo.list("Example Pot")
        assertEquals(DocType.SURVEY, cave.single { it.name == "survey.png" }.docType)
        assertTrue(repo.exists("Example Pot/Old notes.md"))
        val layers = repo.surveyLayers("Example Pot/survey.png")
        assertEquals("Example Pot/Topos/Entrance Pitch.pdf", layers.topos.single().rel)
        assertEquals("To the sump", layers.routes.single().name)
        assertEquals(DocType.TOPO, repo.list("Example Pot/Topos").single { it.name == "Entrance Pitch.pdf" }.docType)
    }

    @Test
    fun syncsTheAppsChanges() = runBlocking {
        repo.writeText("Example Pot/Trip.md", NOTE)
        repo.setDocType("Example Pot/Route guide.pdf", DocType.ROUTE)
        repo.delete("Example Pot/Old notes.md")
        val layers = repo.surveyLayers("Example Pot/survey.png")
        val drawn = Route("Drawn on phone", "#43a047", listOf(RoutePoint(0.2, 0.8), RoutePoint(0.6, 0.3)), null)
        assertTrue(repo.saveRoutes("Example Pot/survey.png", layers.routes + drawn))

        syncThroughTheUi()
    }

    companion object {
        /** Must match `NOTE` in emulator_tests.rs. */
        const val NOTE = ManagerInteropTest.NOTE
    }
}
