package com.caving.app.library

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DocTypeTest {
    private lateinit var dir: File
    private lateinit var repo: LibraryRepository

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("lib").toFile()
        repo = LibraryRepository(dir)
        File(dir, "Ease Gill").mkdirs()
        File(dir, "Ease Gill/Sheet 1.pdf").writeText("x")
        File(dir, "Other").mkdirs()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun typeOf(rel: String) = runBlocking { repo.entryFor(rel)?.docType }

    @Test
    fun markShowsInListAndFileIsHidden() = runBlocking {
        repo.setDocType("Ease Gill/Sheet 1.pdf", DocType.SURVEY)
        val list = repo.list("Ease Gill")
        assertEquals(listOf("Sheet 1.pdf"), list.map { it.name })
        assertEquals(DocType.SURVEY, list.single().docType)
        assertEquals("survey\tSheet 1.pdf\n", File(dir, "Ease Gill/.doctypes").readText())
    }

    @Test
    fun renameKeepsMark() = runBlocking {
        repo.setDocType("Ease Gill/Sheet 1.pdf", DocType.TOPO)
        val renamed = repo.rename("Ease Gill/Sheet 1.pdf", "Top Sink")
        assertEquals("Ease Gill/Top Sink.pdf", renamed)
        assertEquals(DocType.TOPO, typeOf(renamed))
    }

    @Test
    fun moveCarriesMark() = runBlocking {
        repo.setDocType("Ease Gill/Sheet 1.pdf", DocType.ROUTE)
        val moved = repo.move("Ease Gill/Sheet 1.pdf", "Other")
        assertEquals(DocType.ROUTE, typeOf(moved))
        assertFalse(File(dir, "Ease Gill/.doctypes").exists())
    }

    @Test
    fun movedFolderKeepsMarks() = runBlocking {
        repo.setDocType("Ease Gill/Sheet 1.pdf", DocType.SURVEY)
        val moved = repo.move("Ease Gill", "Other")
        assertEquals(DocType.SURVEY, typeOf("$moved/Sheet 1.pdf"))
    }

    @Test
    fun clearAndDeleteRemoveMark() = runBlocking {
        repo.setDocType("Ease Gill/Sheet 1.pdf", DocType.SURVEY)
        repo.setDocType("Ease Gill/Sheet 1.pdf", null)
        assertNull(typeOf("Ease Gill/Sheet 1.pdf"))
        repo.setDocType("Ease Gill/Sheet 1.pdf", DocType.SURVEY)
        repo.delete("Ease Gill/Sheet 1.pdf")
        File(dir, "Ease Gill/Sheet 1.pdf").writeText("new file, same name")
        assertNull(typeOf("Ease Gill/Sheet 1.pdf"))
    }
}
