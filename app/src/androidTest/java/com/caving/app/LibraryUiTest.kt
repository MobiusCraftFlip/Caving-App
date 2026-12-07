package com.caving.app

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.caving.app.Fixtures.CAVE
import com.caving.app.Fixtures.SIDECAR
import com.caving.app.Fixtures.SURVEY
import com.caving.app.Fixtures.file
import com.caving.app.library.Sidecars
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The library and viewers, driven through the real UI on a device, checked on screen and on disk. */
@RunWith(AndroidJUnit4::class)
class LibraryUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun start() {
        Fixtures.seedExamplePot()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun stop() {
        scenario.close()
        Fixtures.clearLibrary()
    }

    private fun openCave() {
        compose.waitForText("Caves")
        compose.onNodeWithText("Caves").performClick()
        compose.waitForText("Example Pot")
        compose.onNodeWithText("Example Pot").performClick()
        compose.waitForText("Example Pot survey.png")
    }

    private fun longPress(name: String) {
        compose.onNodeWithText(name).performTouchInput { longClick() }
        compose.waitForIdle()
    }

    private fun types(folder: String) = file("$folder/.doctypes").takeIf { it.exists() }?.readText().orEmpty()

    @Test
    fun browsesFoldersAndShowsDocumentTypes() {
        openCave()
        compose.waitForText("Survey ·", substring = true)
        compose.onNodeWithText("Route description ·", substring = true).assertExists()
        compose.onNodeWithText("Topos").assertExists()
        compose.onNodeWithText("Route description.md").assertExists()
    }

    @Test
    fun createsAFolder() {
        openCave()
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.clickLabel("New folder")
        compose.onNode(hasSetTextAction()).performTextInput("Second trip")
        compose.clickLabel("Create")
        compose.waitForText("Second trip")
        assertTrue(file("$CAVE/Second trip").isDirectory)
    }

    @Test
    fun renameKeepsTheMarkAndTheSidecar() {
        openCave()
        longPress("Example Pot survey.png")
        compose.clickLabel("Rename")
        compose.onNode(hasSetTextAction()).performTextReplacement("Plan.png")
        compose.clickLabel("Rename")
        // The app renames the document, updates its mark, writes the sidecar under the new name
        // and deletes the old one last: wait for all of it.
        compose.waitFor("the rename to finish") {
            file("$CAVE/Plan.png").exists() && file("$CAVE/Plan.toml").exists() && !file(SIDECAR).exists() &&
                types(CAVE).contains("survey\tPlan.png")
        }

        assertFalse(file(SURVEY).exists())
        assertTrue(types(CAVE).contains("survey\tPlan.png"))
        assertFalse("the old sidecar is gone", file(SIDECAR).exists())
        val side = Sidecars.parse(file("$CAVE/Plan.toml").readText())!!
        assertEquals("Plan.png", side.document)
        assertEquals("Topos/Entrance Pitch.png", side.topos.single().file)
        compose.waitForText("Plan.png")
    }

    @Test
    fun marksADocument() {
        openCave()
        longPress("Route guide.pdf")
        compose.clickLabel("Mark as…")
        compose.clickLabel("Rigging topo")
        compose.waitFor("the mark to be saved") { types(CAVE).contains("topo\tRoute guide.pdf") }
        compose.waitForText("Rigging topo ·", substring = true)

        longPress("Route guide.pdf")
        compose.clickLabel("Mark as…")
        compose.clickLabel("Not marked")
        compose.waitFor("the mark to be removed") { !types(CAVE).contains("Route guide.pdf") }
    }

    @Test
    fun movesADocumentWithItsMarkAndSidecar() {
        file("$CAVE/Old").mkdirs()
        Fixtures.repo.notifyChanged()
        openCave()
        longPress("Example Pot survey.png")
        compose.clickLabel("Move")
        // The picker starts at the top of the library.
        val inDialog = hasAnyAncestor(isDialog())
        for ((folder, path) in listOf("Caves" to "/Caves", "Example Pot" to "/$CAVE", "Old" to "/$CAVE/Old")) {
            compose.waitUntil(15_000) { compose.onAllNodes(hasText(folder) and inDialog).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(folder) and inDialog).performClick()
            compose.waitForText(path)
        }
        compose.clickLabel("Move here")
        // The app moves the document and its mark, writes the sidecar in the new folder and
        // deletes the old one last: wait for all of it.
        compose.waitFor("the move to finish") {
            file("$CAVE/Old/Example Pot survey.png").exists() && file("$CAVE/Old/Example Pot survey.toml").exists() &&
                !file(SIDECAR).exists() && types("$CAVE/Old").contains("survey\tExample Pot survey.png")
        }

        assertFalse(file(SURVEY).exists())
        assertFalse("the old sidecar is gone", file(SIDECAR).exists())
        assertTrue(types("$CAVE/Old").contains("survey\tExample Pot survey.png"))
        assertFalse(types(CAVE).contains("Example Pot survey.png"))
        val side = Sidecars.parse(file("$CAVE/Old/Example Pot survey.toml").readText())!!
        assertEquals("the topo link still points at the same file", "../Topos/Entrance Pitch.png", side.topos.single().file)
    }

    @Test
    fun deletesADocumentAndItsSidecar() {
        openCave()
        longPress("Example Pot survey.png")
        compose.clickLabel("Delete")
        compose.waitForText("This cannot be undone.")
        compose.clickLabel("Delete")
        compose.waitFor("the survey, its sidecar and its mark to be deleted") {
            !file(SURVEY).exists() && !file(SIDECAR).exists() && !types(CAVE).contains("Example Pot survey.png")
        }
        assertFalse(file(SIDECAR).exists())
        assertFalse(types(CAVE).contains("Example Pot survey.png"))
    }

    @Test
    fun opensMarkdown() {
        openCave()
        compose.onNodeWithText("Route description.md").performClick()
        // The renderer can show the heading a moment before the paragraph under it.
        compose.waitForText("Entrance Pitch (P8)")
        compose.waitForText("Rig from the Y-hang.")
    }

    @Test
    fun surveyMarkerOpensTheRiggingTopo() {
        openCave()
        compose.onNodeWithText("Example Pot survey.png").performClick()
        compose.waitForDescription("Entrance Pitch")
        compose.onNodeWithContentDescription("Entrance Pitch").performClick()
        compose.waitForText("Entrance Pitch.png")
    }

    @Test
    fun opensAPdf() {
        openCave()
        compose.onNodeWithText("Route guide.pdf").performClick()
        compose.waitForText("Route guide.pdf")
        compose.onNodeWithContentDescription("Back").assertExists()
    }

    @Test
    fun caveChecklistShowsTheTripFolder() {
        openCave()
        compose.clickLabel("Enter cave mode here")
        compose.waitForText("Before you go underground")
        compose.onNodeWithText("Trip folder: Example Pot").assertExists()
    }
}
