package com.caving.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.caving.app.notes.NoteEditor
import com.caving.app.ui.theme.CaveTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The note editor on its own, saving to the real library. (Hosted directly rather than through
 * the app's navigation: closing the test activity after visiting the note screen trips a
 * Navigation lifecycle check under the test harness that real use doesn't.)
 */
@RunWith(AndroidJUnit4::class)
class NoteEditorTest {
    @get:Rule val compose = createComposeRule()
    private val repo = Fixtures.repo
    private lateinit var note: String

    @Before
    fun newNote() {
        Fixtures.clearLibrary()
        note = runBlocking { repo.newNote("") }
    }

    @After
    fun clean() = Fixtures.clearLibrary()

    private fun saved() = Fixtures.file(note).readText()

    @Test
    fun savesAutomaticallyWhileTyping() {
        compose.setContent { CaveTheme { NoteEditor(Fixtures.container, note, onBack = {}) } }
        compose.waitUntil(15_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("\nRope rub at the second rebelay.")
        compose.waitFor("the autosave") { saved().contains("Rope rub at the second rebelay.") }
    }

    @Test
    fun savesWhenLeftBeforeTheAutosave() {
        var open by mutableStateOf(true)
        compose.setContent { CaveTheme { if (open) NoteEditor(Fixtures.container, note, onBack = {}) } }
        compose.waitUntil(15_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }

        // Stop the clock so the autosave's delay can't run, type, then close the editor.
        compose.mainClock.autoAdvance = false
        compose.onNode(hasSetTextAction()).performTextInput("\nOut at 16:40.")
        compose.mainClock.advanceTimeByFrame()
        check(!saved().contains("Out at 16:40.")) { "saved before leaving: the test didn't beat the autosave" }
        open = false
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.autoAdvance = true

        compose.waitFor("the save on leaving") { saved().contains("Out at 16:40.") }
    }
}
