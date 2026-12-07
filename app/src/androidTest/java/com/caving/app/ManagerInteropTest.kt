package com.caving.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.caving.app.library.DocType
import com.caving.app.library.Route
import com.caving.app.library.RoutePoint
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The app's half of the manager ↔ app integration test. The manager's Rust test
 * (`management_app/src/emulator_tests.rs`) changes the library over adb, runs
 * [seesTheManagersChanges], runs [makesChangesForTheManager], then checks those changes over adb.
 *
 * Both are skipped unless the instrumentation argument `interop` is `1`, so a normal
 * `connectedDebugAndroidTest` run passes them by.
 */
@RunWith(AndroidJUnit4::class)
class ManagerInteropTest {
    private val repo get() = Fixtures.repo

    @Before
    fun onlyWhenRunByTheManagerTest() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("interop") == "1")
    }

    @Test
    fun seesTheManagersChanges() = runBlocking {
        // The manager uploaded "Example Pot", marked the survey and the topo, wrote the survey's
        // sidecar, moved the survey to "Moved" and renamed the Markdown file.
        val moved = repo.list("$BASE/Moved")
        assertEquals(DocType.SURVEY, moved.single { it.name == "survey.png" }.docType)

        val layers = repo.surveyLayers("$BASE/Moved/survey.png")
        assertEquals(null, layers.problem)
        val topo = layers.topos.single()
        assertEquals("Entrance Pitch", topo.mark.title)
        assertEquals("the topo path was rewritten for the new folder", "$BASE/Example Pot/Topos/Entrance Pitch.pdf", topo.rel)
        val route = layers.routes.single()
        assertEquals("To the sump", route.name)
        assertEquals("#1e88e5", route.colour)
        assertEquals(3, route.points.size)
        assertEquals(100.0, layers.scale!!.metres, 0.0)

        val topos = repo.list("$BASE/Example Pot/Topos")
        assertEquals(DocType.TOPO, topos.single { it.name == "Entrance Pitch.pdf" }.docType)
        assertTrue(repo.exists("$BASE/Example Pot/Route.md"))
        assertFalse(repo.exists("$BASE/Example Pot/Route description.md"))
        assertFalse(repo.exists("$BASE/Example Pot/survey.png"))
        assertEquals("# Example Pot\n", repo.readText("$BASE/Example Pot/Route.md"))
    }

    @Test
    fun makesChangesForTheManager() = runBlocking {
        val folder = repo.createFolder(BASE, "From app")
        repo.writeText("$folder/Trip note.md", NOTE)
        val layers = repo.surveyLayers("$BASE/Moved/survey.png")
        val drawn = Route("Drawn on phone", "#43a047", listOf(RoutePoint(0.2, 0.8), RoutePoint(0.6, 0.3)), null)
        assertTrue(repo.saveRoutes("$BASE/Moved/survey.png", layers.routes + drawn))
        repo.setDocType("$BASE/Example Pot/Topos/Entrance Pitch.pdf", DocType.ROUTE)
        repo.move("$BASE/Example Pot/Route.md", folder)
        Unit
    }

    companion object {
        /** Must match `BASE` and `NOTE` in emulator_tests.rs. */
        const val BASE = "__interop"
        const val NOTE = "# Trip\n\nWritten on the phone.\n"
    }
}
