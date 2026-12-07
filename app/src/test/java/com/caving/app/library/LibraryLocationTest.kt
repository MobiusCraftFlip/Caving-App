package com.caving.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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

    @Test
    fun fallsBackToPrivateStorageWhenTheSharedFolderIsNotWritable() {
        val base = tempDir()
        try {
            val private = File(base, "private/library").apply { mkdirs() }
            File(private, "a.md").writeText("kept")
            val shared = File(base, "shared").apply { mkdirs() }
            val external = File(shared, "library")
            // Java can't make a folder read-only on Windows, and root can write anyway.
            assumeTrue("can't make a read-only folder here", shared.setWritable(false) && !shared.canWrite())

            assertEquals(private, LibraryLocation.choose(private, external))
            assertEquals("kept", File(private, "a.md").readText())
        } finally {
            File(base, "shared").setWritable(true)
            base.deleteRecursively()
        }
    }

    @Test
    fun usesPrivateStorageWhenThereIsNoSharedStorage() {
        val base = tempDir()
        try {
            val private = File(base, "private/library")
            assertEquals(private, LibraryLocation.choose(private, null))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun usesTheSharedFolderWhenWritable() {
        val base = tempDir()
        try {
            val private = File(base, "private/library")
            val external = File(base, "shared/library")
            assertEquals(external, LibraryLocation.choose(private, external))
            assertTrue(external.isDirectory)
        } finally {
            base.deleteRecursively()
        }
    }
}
