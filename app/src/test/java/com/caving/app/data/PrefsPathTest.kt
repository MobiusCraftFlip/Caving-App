package com.caving.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrefsPathTest {
    @Test
    fun renamedFileFollows() {
        assertEquals("Ease Gill/new.pdf", Prefs.remapPath("Ease Gill/old.pdf", "Ease Gill/old.pdf", "Ease Gill/new.pdf"))
    }

    @Test
    fun filesInsideMovedFolderFollow() {
        assertEquals("Yorkshire/Ease Gill/a.pdf", Prefs.remapPath("Ease Gill/a.pdf", "Ease Gill", "Yorkshire/Ease Gill"))
    }

    @Test
    fun similarlyNamedSiblingUntouched() {
        assertEquals("Ease Gill 2/a.pdf", Prefs.remapPath("Ease Gill 2/a.pdf", "Ease Gill", "X"))
    }

    @Test
    fun deletedFolderDropsChildren() {
        assertNull(Prefs.remapPath("Ease Gill/a.pdf", "Ease Gill", null))
        assertEquals("Other/b.pdf", Prefs.remapPath("Other/b.pdf", "Ease Gill", null))
    }
}
