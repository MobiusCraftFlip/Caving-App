package com.caving.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LibraryLocationTest {
    private fun tempDir(): File = Files.createTempDirectory("libloc").toFile()

    @Test
    fun movesAnOldLibraryIncludingHiddenFiles() {
        val base = tempDir()
        try {
            val old = File(base, "private/library")
            File(old, "Caves/Example Pot").mkdirs()
            File(old, "Caves/Example Pot/survey.png").writeText("png")
            File(old, "Caves/Example Pot/.doctypes").writeText("survey\tsurvey.png\n")
            val new = File(base, "external/library").apply { mkdirs() } // created empty by LibraryRepository

            assertTrue(LibraryLocation.moveIfNeeded(old, new))
            assertFalse(old.exists())
            assertEquals("png", File(new, "Caves/Example Pot/survey.png").readText())
            assertEquals("survey\tsurvey.png\n", File(new, "Caves/Example Pot/.doctypes").readText())
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun leavesThingsAloneWhenThereIsNothingToMoveOrTheNewLibraryIsInUse() {
        val base = tempDir()
        try {
            val old = File(base, "private/library")
            val new = File(base, "external/library")
            assertFalse("no old library", LibraryLocation.moveIfNeeded(old, new))

            File(old, "a.md").apply { parentFile!!.mkdirs() }.writeText("old")
            File(new, "b.md").apply { parentFile!!.mkdirs() }.writeText("new")
            assertFalse("new library already has files", LibraryLocation.moveIfNeeded(old, new))
            assertTrue(File(old, "a.md").exists())
            assertFalse(File(new, "a.md").exists())
        } finally {
            base.deleteRecursively()
        }
    }
}
