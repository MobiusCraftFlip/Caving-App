package com.caving.app.library

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SidecarTest {
    @Test
    fun names() {
        assertEquals("ExamplePot.toml", Sidecars.nameFor("ExamplePot.jpg"))
        assertEquals("Ease Gill v2.1.toml", Sidecars.nameFor("Ease Gill v2.1.pdf"))
        assertEquals(".hidden.toml", Sidecars.nameFor(".hidden"))
    }

    @Test
    fun managerOutput() {
        // As written by the desktop manager, found text included.
        val text = """
            # Written by Caving Manager.
            # [[topo]]: rigging topos marked on this document.

            document = "ExamplePot.jpg"

            [[topo]]
            file = "Topos/Pitch 1.pdf"
            label = "Pitch 1"
            x = 0.41235
            y = 0.22101

            [[topo]]
            file = "../Shared/Traverse \"A\".png"
            x = 1
            y = 0.0
            page = 2

            [ocr]
            source = "tesseract 5.5.4"
            date = "2026-11-23"
            words = ""${'"'}
            1 0.41200 0.22050 0.03100 0.00420 Lancaster
            1 0.44500 0.22050 0.01900 0.00420 "Hole's" [x] = 3
            ""${'"'}
        """.trimIndent().replace("\n", "\r\n")
        val s = Sidecars.parse(text)!!
        assertEquals("ExamplePot.jpg", s.document)
        assertEquals(2, s.topos.size)
        assertEquals(TopoMark("Topos/Pitch 1.pdf", "Pitch 1", 0.41235, 0.22101, null), s.topos[0])
        assertEquals(TopoMark("../Shared/Traverse \"A\".png", "", 1.0, 0.0, 2), s.topos[1])
        assertEquals("Pitch 1", s.topos[0].title)
        assertEquals("Traverse \"A\"", s.topos[1].title)
    }

    @Test
    fun handWritten() {
        val s = Sidecars.parse(
            "survey = 'ExamplePot.jpg' # old name for document\n" +
                "[[topo]]\nfile = 'a.pdf'\nx = 0.5\ny = 0.5\ntags = [\"x\", 2, { a = 1 }]\n" +
                "[[topo]]\nfile = \"off.pdf\"\nx = 1.5\ny = 0.5\n" + // off the page: left out
                "[[topo]]\nx = 0.5\ny = 0.5\n", // no file: left out
        )!!
        assertEquals("ExamplePot.jpg", s.document)
        assertEquals(listOf("a.pdf"), s.topos.map { it.file })
        assertNull(Sidecars.parse("[[topo]]\nfile = \"a\"\nx = 0.5\ny = 0.5\n")) // no document
        assertNull(Sidecars.parse("document = \"x\nbroken = \n"))
        assertNull(Sidecars.parse("document = \"x\" junk\n"))
    }

    @Test
    fun paths() {
        assertEquals("Caves/ExamplePot/Topos/P1.pdf", Sidecars.resolve("Caves/ExamplePot", "./Topos//P1.pdf"))
        assertEquals("Caves/Shared/T.pdf", Sidecars.resolve("Caves/ExamplePot", "../Shared/T.pdf"))
        assertNull(Sidecars.resolve("Caves", "../../x.pdf"))
    }

    @Test
    fun links() = runBlocking {
        val dir = Files.createTempDirectory("lib").toFile()
        try {
            val repo = LibraryRepository(dir)
            File(dir, "ExamplePot/Topos").mkdirs()
            File(dir, "ExamplePot/ExamplePot.jpg").writeText("x")
            File(dir, "ExamplePot/Topos/P1.pdf").writeText("x")
            File(dir, "ExamplePot/ExamplePot.toml").writeText(
                "document = \"ExamplePot.jpg\"\n[[topo]]\nfile = \"Topos/P1.pdf\"\nx = 0.1\ny = 0.2\n" +
                    "[[topo]]\nfile = \"Topos/Gone.pdf\"\nx = 0.3\ny = 0.4\n",
            )
            val l = repo.topoLinks("ExamplePot/ExamplePot.jpg")
            assertEquals(listOf("ExamplePot/Topos/P1.pdf", null), l.map { it.rel })
            File(dir, "ExamplePot/ExamplePot.png").writeText("x") // same stem, but the sidecar names ExamplePot.jpg
            assertTrue(repo.topoLinks("ExamplePot/ExamplePot.png").isEmpty())
            assertTrue(repo.topoLinks("ExamplePot/Topos/P1.pdf").isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sidecarsFollowTheirDocument() = runBlocking {
        val dir = Files.createTempDirectory("lib").toFile()
        try {
            val repo = LibraryRepository(dir)
            File(dir, "ExamplePot/Topos").mkdirs()
            File(dir, "Old").mkdirs()
            File(dir, "ExamplePot/ExamplePot.jpg").writeText("x")
            File(dir, "ExamplePot/Topos/P1.pdf").writeText("x")
            val text = "document = \"ExamplePot.jpg\"\nextra = \"kept\"\n[[route]]\npoints = [[0.1, 0.2], [0.3, 0.4]]\n"
            File(dir, "ExamplePot/ExamplePot.toml").writeText(text)

            // Moving with nothing to change inside: the file goes as it is.
            assertEquals("ExamplePot/Topos/ExamplePot.jpg", repo.move("ExamplePot/ExamplePot.jpg", "ExamplePot/Topos"))
            assertEquals(text, File(dir, "ExamplePot/Topos/ExamplePot.toml").readText())
            assertFalse(File(dir, "ExamplePot/ExamplePot.toml").exists())
            repo.move("ExamplePot/Topos/ExamplePot.jpg", "ExamplePot")

            // With a topo marker: the link is rewritten to point at the same topo.
            File(dir, "ExamplePot/ExamplePot.toml").writeText("document = \"ExamplePot.jpg\"\n[[topo]]\nfile = \"Topos/P1.pdf\"\nx = 0.1\ny = 0.2\n")
            assertEquals("Old/ExamplePot.jpg", repo.move("ExamplePot/ExamplePot.jpg", "Old"))
            assertEquals(listOf("ExamplePot/Topos/P1.pdf"), repo.topoLinks("Old/ExamplePot.jpg").map { it.rel })
            assertEquals("../ExamplePot/Topos/P1.pdf", Sidecars.parse(File(dir, "Old/ExamplePot.toml").readText())!!.topos[0].file)

            // Renaming: the sidecar is renamed and names its document's new name.
            assertEquals("Old/Renamed.jpg", repo.rename("Old/ExamplePot.jpg", "Renamed.jpg"))
            assertFalse(File(dir, "Old/ExamplePot.toml").exists())
            assertEquals("Renamed.jpg", Sidecars.parse(File(dir, "Old/Renamed.toml").readText())!!.document)
            assertEquals(listOf("ExamplePot/Topos/P1.pdf"), repo.topoLinks("Old/Renamed.jpg").map { it.rel })

            // Something else's file with that name already there: nothing moves.
            File(dir, "ExamplePot/Renamed.toml").writeText("document = \"Renamed.pdf\"\n")
            assertThrows(java.io.IOException::class.java) { runBlocking { repo.move("Old/Renamed.jpg", "ExamplePot") } }
            assertTrue(File(dir, "Old/Renamed.jpg").exists() && File(dir, "Old/Renamed.toml").exists())

            // Deleting takes the sidecar too, but not one that belongs to another document.
            repo.delete("Old/Renamed.jpg")
            assertFalse(File(dir, "Old/Renamed.toml").exists())
            File(dir, "ExamplePot/Renamed.png").writeText("x")
            repo.delete("ExamplePot/Renamed.png")
            assertTrue(File(dir, "ExamplePot/Renamed.toml").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun relativePaths() {
        assertEquals("../ExamplePot/Topos/P1.pdf", Sidecars.relativeTo("Old", "ExamplePot/Topos/P1.pdf"))
        assertEquals("Topos/P1.pdf", Sidecars.relativeTo("ExamplePot", "ExamplePot/Topos/P1.pdf"))
        assertEquals("../../x.pdf", Sidecars.relativeTo("a/b", "x.pdf"))
        assertEquals("P1.pdf", Sidecars.relativeTo("", "P1.pdf"))
    }

    private val sample = Sidecar(
        document = "ExamplePot \"main\".jpg",
        topos = listOf(TopoMark("Topos/Pitch 1.pdf", "Pitch 1", 0.41235, 0.22101, null)),
        routes = listOf(
            Route("Through trip", "#e53935", listOf(RoutePoint(0.1, 0.2), RoutePoint(0.123456789, 1.0)), null),
            Route("", "", listOf(RoutePoint(0.0, 0.5), RoutePoint(0.5, 0.5), RoutePoint(0.75, 0.25)), 2),
        ),
        scale = Scale(0.8, 0.9, 0.95, 0.9, 100.0, null),
        ocr = Ocr("tesseract 5.5.4", "2026-11-23", "1 0.10000 0.20000 0.05000 0.01000 Lancaster\n1 0.2 0.2 0.03 0.01 say \"\"\"hi\\\n"),
    )

    @Test
    fun writesWhatItReads() {
        val text = Sidecars.write(sample)
        // Written as the manager would, so it can be checked with the manager's parser too
        // (management_app: CAVING_SIDECAR_TEST=<this file> cargo test app_written -- --ignored).
        File("build/sidecar-from-app.toml").writeText(text)
        val back = Sidecars.parse(text)!!
        assertEquals(sample.copy(routes = sample.routes.mapIndexed { i, r -> if (i == 0) r.copy(points = listOf(RoutePoint(0.1, 0.2), RoutePoint(0.12346, 1.0))) else r }), back)
        assertTrue(text, text.contains("points = [[0.1, 0.2], [0.12346, 1.0]]"))
    }

    @Test
    fun routes() {
        val s = Sidecars.parse(
            "document = \"x.png\"\n" +
                "[[route]]\nname = \"A\"\ncolour = \"#1e88e5\"\npoints = [[0, 0], [1, 0.5]]\n" +
                "[[route]]\npoints = [[0, 0]]\n" + // one point: left out
                "[[route]]\ncolour = \"red\"\npoints = [[0, 0], [0.5, 2]]\n" + // off the page: left out
                "[[route]]\ncolour = \"red\"\npoints = [\n  [0.1, 0.1], # a comment\n  [0.2, 0.2],\n]\n", // bad colour: default
        )!!
        assertEquals(listOf("A", ""), s.routes.map { it.name })
        assertEquals(listOf(RoutePoint(0.0, 0.0), RoutePoint(1.0, 0.5)), s.routes[0].points)
        assertEquals("", s.routes[1].colour)
    }

    @Test
    fun savingRoutes() = runBlocking {
        val dir = Files.createTempDirectory("lib").toFile()
        try {
            val repo = LibraryRepository(dir)
            File(dir, "ExamplePot").mkdirs()
            File(dir, "ExamplePot/ExamplePot.jpg").writeText("x")
            val side = File(dir, "ExamplePot/ExamplePot.toml")
            val route = Route("R", "#43a047", listOf(RoutePoint(0.1, 0.1), RoutePoint(0.2, 0.2)), null)

            // No sidecar yet: one is made. A route still being started (1 point) isn't saved.
            assertTrue(repo.saveRoutes("ExamplePot/ExamplePot.jpg", listOf(route, route.copy(points = route.points.take(1)))))
            assertEquals(listOf(route), Sidecars.parse(side.readText())!!.routes)
            assertFalse(repo.saveRoutes("ExamplePot/ExamplePot.jpg", listOf(route)))

            // The topos and found text already there are kept.
            side.writeText(Sidecars.write(sample.copy(document = "ExamplePot.jpg", routes = emptyList())))
            repo.saveRoutes("ExamplePot/ExamplePot.jpg", listOf(route))
            val kept = Sidecars.parse(side.readText())!!
            assertEquals(sample.topos, kept.topos)
            assertEquals(sample.ocr, kept.ocr)
            assertEquals(listOf(route), repo.surveyLayers("ExamplePot/ExamplePot.jpg").routes)

            // Nothing left: the file goes.
            side.writeText("document = \"ExamplePot.jpg\"\n")
            repo.saveRoutes("ExamplePot/ExamplePot.jpg", listOf(route))
            repo.saveRoutes("ExamplePot/ExamplePot.jpg", emptyList())
            assertFalse(side.exists())

            // Someone else's or unreadable: left alone.
            side.writeText("document = \"ExamplePot.png\"\n")
            assertTrue(runCatching { repo.saveRoutes("ExamplePot/ExamplePot.jpg", listOf(route)) }.isFailure)
            assertEquals("document = \"ExamplePot.png\"\n", side.readText())
            assertTrue(repo.surveyLayers("ExamplePot/ExamplePot.jpg").problem!!.contains("belongs to ExamplePot.png"))
            side.writeText("document = \"ExamplePot.jpg\nbroken")
            assertTrue(runCatching { repo.saveRoutes("ExamplePot/ExamplePot.jpg", listOf(route)) }.isFailure)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun managerRoutes() {
        // Exactly as Caving Manager writes it (found text as a ''' literal string).
        val text = "# Written by Caving Manager.\n\ndocument = \"ExamplePot.jpg\"\n\n[[topo]]\nfile = \"a.pdf\"\nx = 0.5\ny = 0.5\npage = 1\n\n" +
            "[[route]]\nname = \"A\"\ncolour = \"#e53935\"\npoints = [[0.1, 0.2], [0.5, 1.0], [0.33333, 0.0]]\n\n" +
            "[ocr]\nsource = \"t\"\ndate = \"d\"\nwords = '''\n1 0.1 0.1 0.1 0.1 \"x\\\n'''\n"
        val s = Sidecars.parse(text)!!
        assertEquals(listOf(Route("A", "#e53935", listOf(RoutePoint(0.1, 0.2), RoutePoint(0.5, 1.0), RoutePoint(0.33333, 0.0)), null)), s.routes)
        assertEquals("1 0.1 0.1 0.1 0.1 \"x\\\n", s.ocr!!.words)
        assertEquals(1, s.topos.size)
    }

    @Test
    fun scale() {
        val s = Sidecars.parse("document = \"x\"\n[scale]\nx1 = 0.1\ny1 = 0.5\nx2 = 0.3\ny2 = 0.5\nmetres = 50\npage = 2\n")!!
        assertEquals(Scale(0.1, 0.5, 0.3, 0.5, 50.0, 2), s.scale)
        assertNull(Sidecars.parse("document = \"x\"\n[scale]\nx1 = 0.1\ny1 = 0.5\nx2 = 0.1\ny2 = 0.5\nmetres = 50\n")!!.scale) // same point
        assertNull(Sidecars.parse("document = \"x\"\n[scale]\nx1 = 0.1\ny1 = 0.5\nx2 = 0.3\ny2 = 0.5\nmetres = 0\n")!!.scale)
        assertEquals(s, Sidecars.parse(Sidecars.write(s)))
    }

    @Test
    fun distances() {
        val size = androidx.compose.ui.unit.IntSize(2000, 1400)
        // 0.2 of 2000 px = 400 px is 100 m.
        val scale = Scale(0.05, 0.95, 0.25, 0.95, 100.0, null)
        val per = com.caving.app.viewer.Distances.metresPerUnit(scale, null, size)!!
        assertEquals(0.25, per, 1e-9)
        // (0.3, 0.6) to (0.7, 0.7): 800 x 140 px = 812.16 px = 203.04 m (the manager shows 203 m too).
        val d = com.caving.app.viewer.Distances.length(listOf(RoutePoint(0.3, 0.6), RoutePoint(0.7, 0.7)), size, per)
        assertEquals(203.04, d, 0.005)
        assertEquals("203 m", com.caving.app.viewer.Distances.format(d))
        assertEquals("4.5 m", com.caving.app.viewer.Distances.format(4.5))
        assertEquals("1.25 km", com.caving.app.viewer.Distances.format(1250.0))
        // A PDF's scale only counts on its own page.
        assertNull(com.caving.app.viewer.Distances.metresPerUnit(scale.copy(page = 1), 2, size))
        assertEquals(0.25, com.caving.app.viewer.Distances.metresPerUnit(scale.copy(page = null), 1, size)!!, 1e-9)
    }

    @Test
    fun savingScale() = runBlocking {
        val dir = Files.createTempDirectory("lib").toFile()
        try {
            val repo = LibraryRepository(dir)
            File(dir, "ExamplePot.jpg").writeText("x")
            val route = Route("R", "", listOf(RoutePoint(0.1, 0.1), RoutePoint(0.2, 0.2)), null)
            repo.saveRoutes("ExamplePot.jpg", listOf(route))
            val scale = Scale(0.1, 0.9, 0.3, 0.9, 50.0, null)
            assertTrue(repo.saveScale("ExamplePot.jpg", scale))
            val layers = repo.surveyLayers("ExamplePot.jpg")
            assertEquals(scale, layers.scale)
            assertEquals(listOf(route), layers.routes)
            repo.saveRoutes("ExamplePot.jpg", emptyList())
            assertEquals(scale, repo.surveyLayers("ExamplePot.jpg").scale) // saving routes keeps the scale
            repo.saveScale("ExamplePot.jpg", null)
            assertFalse(File(dir, "ExamplePot.toml").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
