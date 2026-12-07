package com.caving.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.caving.app.library.LibraryRepository
import java.io.File

/**
 * Test data for the instrumented tests, made on the device so the repository needs no binary
 * fixtures. Everything is fictional ("Example Pot"). These tests clear the app's library: run
 * them on an emulator, never on a phone with a real library (see tools/integration-tests.sh).
 */
object Fixtures {
    val app: CavingApp get() = ApplicationProvider.getApplicationContext()
    val container: AppContainer get() = app.container
    val repo: LibraryRepository get() = container.library

    const val CAVE = "Caves/Example Pot"
    const val SURVEY = "$CAVE/Example Pot survey.png"
    const val SIDECAR = "$CAVE/Example Pot survey.toml"
    const val TOPO = "$CAVE/Topos/Entrance Pitch.png"
    const val ROUTE_MD = "$CAVE/Route description.md"
    const val ROUTE_PDF = "$CAVE/Route guide.pdf"

    fun file(rel: String): File = File(repo.root, rel)

    fun clearLibrary() {
        repo.root.listFiles()?.forEach { it.deleteRecursively() }
        repo.notifyChanged()
    }

    /** A cave folder with a marked survey, its sidecar (a topo marker and a route), a topo, a PDF and a Markdown file. */
    fun seedExamplePot() {
        clearLibrary()
        writePng(file(SURVEY), 1600, 1000)
        writePng(file(TOPO), 600, 900)
        writePdf(file(ROUTE_PDF), pages = 2)
        file(ROUTE_MD).writeText(
            "# Example Pot\n\nA fictional cave.\n\n## Entrance Pitch (P8)\n\nRig from the Y-hang.\n\n## Streamway\n\nEasy going to the sump.\n"
        )
        file("$CAVE/.doctypes").writeText("survey\tExample Pot survey.png\nroute\tRoute guide.pdf\n")
        file("$CAVE/Topos/.doctypes").writeText("topo\tEntrance Pitch.png\n")
        file(SIDECAR).writeText(
            """
            document = "Example Pot survey.png"

            [[topo]]
            file = "Topos/Entrance Pitch.png"
            label = "Entrance Pitch"
            x = 0.5
            y = 0.5

            [[route]]
            name = "To the sump"
            colour = "#1e88e5"
            points = [[0.1, 0.1], [0.5, 0.5], [0.9, 0.3]]
            """.trimIndent() + "\n"
        )
        repo.notifyChanged()
    }

    fun writePng(file: File, w: Int, h: Int) {
        file.parentFile?.mkdirs()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(251, 248, 240))
        val ink = Paint().apply { color = Color.BLACK; strokeWidth = w / 60f }
        c.drawLine(w * 0.1f, h * 0.1f, w * 0.9f, h * 0.9f, ink)
        c.drawLine(w * 0.1f, h * 0.9f, w * 0.9f, h * 0.1f, ink)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    fun writePdf(file: File, pages: Int) {
        file.parentFile?.mkdirs()
        val doc = PdfDocument()
        val text = Paint().apply { textSize = 32f }
        repeat(pages) { i ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, i + 1).create())
            page.canvas.drawText("Example Pot route guide, page ${i + 1}", 60f, 100f, text)
            doc.finishPage(page)
        }
        file.outputStream().use { doc.writeTo(it) }
        doc.close()
    }
}

private const val TIMEOUT = 15_000L

fun ComposeTestRule.waitForText(text: String, substring: Boolean = false) =
    waitUntil(TIMEOUT) { onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }

fun ComposeTestRule.waitForDescription(description: String) =
    waitUntil(TIMEOUT) { onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }

fun ComposeTestRule.waitFor(what: String, condition: () -> Boolean) {
    try {
        waitUntil(TIMEOUT, condition)
    } catch (e: Throwable) {
        throw AssertionError("Timed out waiting for $what", e)
    }
}

/** Clicks the clickable node showing [label] (a button or menu item, not a dialog title with the same text). */
fun ComposeTestRule.clickLabel(label: String) {
    waitUntil(TIMEOUT) { onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
    onAllNodes(hasText(label) and hasClickAction())[0].performClick()
    waitForIdle()
}
