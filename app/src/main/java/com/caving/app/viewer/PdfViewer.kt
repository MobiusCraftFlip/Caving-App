package com.caving.app.viewer

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.caving.app.ui.common.CenteredMessage
import java.io.Closeable
import java.io.File
import kotlin.math.sqrt

/** Thread-safe wrapper: PdfRenderer allows only one open page at a time. */
private class PdfDoc(file: File) : Closeable {
    private val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(pfd)
    private val lock = Any()
    private var closed = false

    val pageCount: Int get() = renderer.pageCount

    /** Renders [index] [targetWidth] pixels wide, capped at [maxPixels] in total. */
    fun render(index: Int, targetWidth: Int, maxPixels: Long = 16_000_000L): Bitmap? = synchronized(lock) {
        if (closed) return null
        val page = renderer.openPage(index)
        try {
            var w = targetWidth.coerceAtLeast(1)
            var h = (w.toLong() * page.height / page.width.coerceAtLeast(1)).toInt().coerceAtLeast(1)
            val px = w.toLong() * h
            if (px > maxPixels) {
                val f = sqrt(maxPixels.toDouble() / px)
                w = (w * f).toInt().coerceAtLeast(1)
                h = (h * f).toInt().coerceAtLeast(1)
            }
            // Keep within the GPU texture limit, or the bitmap won't draw at all.
            if (maxOf(w, h) > 4096) {
                val f = 4096.0 / maxOf(w, h)
                w = (w * f).toInt().coerceAtLeast(1)
                h = (h * f).toInt().coerceAtLeast(1)
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bmp
        } finally {
            page.close()
        }
    }

    private val sizes = arrayOfNulls<Pair<Int, Int>>(renderer.pageCount)

    /** Page size in PDF points. */
    fun pageSize(index: Int): Pair<Int, Int> = synchronized(lock) {
        sizes[index] ?: run {
            if (closed) return 0 to 0
            val page = renderer.openPage(index)
            try {
                (page.width to page.height).also { sizes[index] = it }
            } finally {
                page.close()
            }
        }
    }

    /** Renders region [r] (in points) of page [index] into a [w] x [h] bitmap. */
    fun renderRegion(index: Int, r: Rect, w: Int, h: Int): Bitmap? = synchronized(lock) {
        if (closed) return null
        val page = renderer.openPage(index)
        try {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.WHITE)
            val m = Matrix().apply {
                setTranslate(-r.left.toFloat(), -r.top.toFloat())
                postScale(w / r.width().toFloat(), h / r.height().toFloat())
            }
            page.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bmp
        } finally {
            page.close()
        }
    }

    override fun close() = synchronized(lock) {
        if (!closed) {
            closed = true
            renderer.close()
            pfd.close()
        }
    }
}

/** One PDF page as a [DetailSource]: vector content, so it is re-rendered sharp at any zoom. */
private class PdfPageSource(private val doc: PdfDoc, private val index: Int) : DetailSource {
    private val size = doc.pageSize(index)
    override val width = size.first
    override val height = size.second

    /** 8 screen pixels per point (about 580 dpi), enough for scanned sheets embedded in PDFs. */
    override val maxPxPerUnit = 8f

    override fun overview(w: Int, h: Int): Bitmap? = doc.render(index, w)

    override fun region(r: Rect, w: Int, h: Int): Bitmap? = doc.renderRegion(index, r, w, h)
}

@Composable
fun PdfViewer(
    file: File,
    initialPage: Int,
    onPageChanged: (Int) -> Unit,
    /** Zoom to restore, applied to [initialPage] only. */
    initialZoom: ZoomPosition? = null,
    onZoomChanged: (page: Int, ZoomPosition) -> Unit = { _, _ -> },
    /** What's drawn over page [page] (0 = first). */
    overlaysOn: (page: Int) -> Overlays = { Overlays() },
) {
    val doc = remember(file) { runCatching { PdfDoc(file) }.getOrNull() }
    if (doc == null) {
        CenteredMessage("Could not open this PDF.")
        return
    }
    DisposableEffect(doc) { onDispose { doc.close() } }

    val count = doc.pageCount
    val startPage = initialPage.coerceIn(0, (count - 1).coerceAtLeast(0))
    var page by rememberSaveable(file) { mutableIntStateOf(startPage) }
    LaunchedEffect(page) { onPageChanged(page) }
    val source = remember(doc, page) { runCatching { PdfPageSource(doc, page) }.getOrNull() }

    Box(Modifier.fillMaxSize()) {
        if (source == null) CenteredMessage("Could not render this page.")
        else DeepZoomViewer(
            source, resetKey = page,
            initial = if (page == startPage) initialZoom else null,
            onZoomChanged = { z -> onZoomChanged(page, z) },
            overlays = overlaysOn(page),
        )

        if (count > 1) {
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalIconButton(onClick = { if (page > 0) page-- }, enabled = page > 0) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous page")
                }
                Box(Modifier.padding(horizontal = 12.dp)) {
                    Text("${page + 1} / $count", style = MaterialTheme.typography.titleMedium)
                }
                FilledTonalIconButton(onClick = { if (page < count - 1) page++ }, enabled = page < count - 1) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next page")
                }
            }
        }
    }
}
