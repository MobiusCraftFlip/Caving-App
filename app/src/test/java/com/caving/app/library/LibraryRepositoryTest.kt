package com.caving.app.library

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class LibraryRepositoryTest {
    private lateinit var dir: File
    private lateinit var repo: LibraryRepository

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("lib").toFile()
        repo = LibraryRepository(dir)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun createAndListFoldersFirst() = runBlocking {
        repo.importStream("", "b.pdf", "x".byteInputStream())
        repo.createFolder("", "Yorkshire")
        repo.importStream("", "a.md", "x".byteInputStream())
        val names = repo.list("").map { it.name }
        assertEquals(listOf("Yorkshire", "a.md", "b.pdf"), names)
        assertEquals(FileKind.FOLDER, repo.list("").first().kind)
    }

    @Test
    fun nestedPathsAndUniqueNames() = runBlocking {
        val cave = repo.createFolder(repo.createFolder("", "Yorkshire"), "Ireby Fell")
        assertEquals("Yorkshire/Ireby Fell", cave)
        val a = repo.importStream(cave, "survey.pdf", "1".byteInputStream())
        val b = repo.importStream(cave, "survey.pdf", "2".byteInputStream())
        assertEquals("Yorkshire/Ireby Fell/survey.pdf", a)
        assertEquals("Yorkshire/Ireby Fell/survey (1).pdf", b)
        assertEquals(2, repo.countFiles("Yorkshire"))
    }

    @Test
    fun renameKeepsExtension() = runBlocking {
        val f = repo.importStream("", "topo.png", "x".byteInputStream())
        assertEquals("rigging.png", repo.rename(f, "rigging"))
    }

    @Test
    fun moveIntoFolderAndRejectMoveIntoSelf() = runBlocking {
        val a = repo.createFolder("", "A")
        val b = repo.createFolder(a, "B")
        val f = repo.importStream("", "desc.txt", "x".byteInputStream())
        assertEquals("A/B/desc.txt", repo.move(f, b))
        try {
            repo.move(a, b)
            throw AssertionError("expected failure")
        } catch (e: IOException) {
            // expected
        }
    }

    @Test
    fun deleteRemovesRecursively() = runBlocking {
        val a = repo.createFolder("", "A")
        repo.importStream(a, "x.pdf", "x".byteInputStream())
        repo.delete(a)
        assertFalse(repo.exists(a))
    }

    @Test(expected = IOException::class)
    fun pathTraversalRejected() {
        repo.resolve("../outside")
    }

    @Test
    fun notesAreCreatedAndSaved() = runBlocking {
        val n = repo.newNote("", now = 0L)
        assertTrue(n.endsWith(".md"))
        repo.writeText(n, "hello")
        assertEquals("hello", repo.readText(n))
        val v = repo.version.value
        repo.writeText(n, "again")
        assertTrue(repo.version.value > v)
    }

    @Test
    fun oneTripNotePerTrip() = runBlocking {
        val a = repo.tripNote("", tripStartedAt = 1_000_000L)
        repo.writeText(a, "kept")
        val b = repo.tripNote("", tripStartedAt = 1_000_000L)
        assertEquals(a, b)
        assertEquals("kept", repo.readText(b))
        val other = repo.tripNote("", tripStartedAt = 1_000_000L + 3_600_000L)
        assertTrue(other != a)
    }

    @Test
    fun sanitizeStripsIllegalCharacters() {
        assertEquals("a_b_c", LibraryRepository.sanitize("a/b:c"))
        assertEquals("untitled", LibraryRepository.sanitize("..."))
    }

    @Test
    fun fileKinds() {
        assertEquals(FileKind.PDF, FileKind.ofName("X.PDF"))
        assertEquals(FileKind.IMAGE, FileKind.ofName("scan.jpeg"))
        assertEquals(FileKind.MARKDOWN, FileKind.ofName("route.md"))
        assertFalse(FileKind.isImportable("archive.zip"))
    }
}
