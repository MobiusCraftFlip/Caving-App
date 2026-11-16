package com.caving.app.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.caving.app.ui.common.CenteredMessage
import com.caving.app.ui.common.ZoomableBox
import com.mikepenz.markdown.m3.Markdown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** A heading, for the Contents menu: [index] is its item in the document's list. */
data class TocEntry(val level: Int, val title: String, val index: Int)

/** A Markdown document split into blocks so long files scroll smoothly and headings can be jumped to. */
sealed interface MdBlock {
    data class Text(val markdown: String) : MdBlock
    data class Heading(val level: Int, val title: String, val markdown: String) : MdBlock
    data class Picture(val alt: String, val src: String) : MdBlock
}

private val HEADING = Regex("""^(#{1,6})\s+(.+?)\s*#*\s*$""")
private val PICTURE = Regex("""^\s*!\[([^\]]*)]\(([^)\s]+)(?:\s+"[^"]*")?\)\s*$""")

fun parseMarkdown(text: String): List<MdBlock> {
    val out = mutableListOf<MdBlock>()
    val para = StringBuilder()
    var inFence = false
    fun flush() {
        if (para.isNotBlank()) out += MdBlock.Text(para.toString().trimEnd())
        para.clear()
    }
    for (line in text.lineSequence()) {
        if (line.trimStart().startsWith("```")) inFence = !inFence
        if (!inFence) {
            val h = HEADING.matchEntire(line)
            val p = PICTURE.matchEntire(line)
            when {
                h != null -> {
                    flush()
                    val title = h.groupValues[2].replace(Regex("""[*_`\\]"""), "")
                    out += MdBlock.Heading(h.groupValues[1].length, title, line)
                    continue
                }
                p != null -> {
                    flush()
                    out += MdBlock.Picture(p.groupValues[1], p.groupValues[2])
                    continue
                }
                line.isBlank() -> {
                    // Each paragraph is its own list item, keeping composition cheap for big files.
                    flush()
                    continue
                }
            }
        }
        para.append(line).append('\n')
    }
    flush()
    return out
}

fun tableOfContents(blocks: List<MdBlock>): List<TocEntry> =
    blocks.mapIndexedNotNull { i, b -> (b as? MdBlock.Heading)?.let { TocEntry(it.level, it.title, i) } }

@Composable
fun MarkdownDoc(blocks: List<MdBlock>, baseDir: File?, textScale: Float, listState: LazyListState) {
    if (blocks.isEmpty()) {
        CenteredMessage("This file is empty.")
        return
    }
    var fullScreen by remember { mutableStateOf<MdBlock.Picture?>(null) }
    val base = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(base.density, base.fontScale * textScale)) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(blocks) { _, b ->
                when (b) {
                    // Drawn directly: the Markdown library's default heading sizes are poster-sized on a phone.
                    is MdBlock.Heading -> Text(
                        b.title,
                        Modifier.padding(top = if (b.level <= 2) 16.dp else 6.dp),
                        style = when (b.level) {
                            1 -> MaterialTheme.typography.headlineSmall
                            2 -> MaterialTheme.typography.titleLarge
                            else -> MaterialTheme.typography.titleMedium
                        },
                        color = if (b.level <= 2) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    is MdBlock.Text -> Markdown(content = b.markdown)
                    is MdBlock.Picture -> DocPicture(b, baseDir, onOpen = { fullScreen = b })
                }
            }
        }
    }
    fullScreen?.let { pic ->
        Dialog(onDismissRequest = { fullScreen = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                val bmp by producePicture(pic, baseDir, maxSide = 4096)
                bmp?.let {
                    ZoomableBox(Modifier.fillMaxSize(), resetKey = pic) {
                        Image(it.asImageBitmap(), pic.alt, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    }
                }
                Text(
                    "Pinch to zoom · Back to close",
                    Modifier.align(Alignment.BottomCenter).padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun DocPicture(pic: MdBlock.Picture, baseDir: File?, onOpen: () -> Unit) {
    val bmp by producePicture(pic, baseDir, maxSide = 1600)
    val b = bmp
    if (b == null) {
        Box(Modifier.fillMaxWidth().height(120.dp).background(MaterialTheme.colorScheme.surfaceContainer))
        return
    }
    Image(
        b.asImageBitmap(),
        pic.alt.ifEmpty { "Picture" },
        Modifier
            .fillMaxWidth()
            .aspectRatio(b.width / b.height.toFloat())
            .clickable(onClick = onOpen),
        contentScale = ContentScale.FillWidth,
    )
}

@Composable
private fun producePicture(pic: MdBlock.Picture, baseDir: File?, maxSide: Int) =
    produceState<Bitmap?>(null, pic, maxSide) {
        value = withContext(Dispatchers.IO) { runCatching { decodePicture(pic.src, baseDir, maxSide) }.getOrNull() }
    }

/** Decodes an embedded (data: URI) or relative-path picture, subsampled to at most [maxSide] px. */
private fun decodePicture(src: String, baseDir: File?, maxSide: Int): Bitmap? {
    val bytes: ByteArray = if (src.startsWith("data:")) {
        Base64.decode(src.substringAfter(','), Base64.DEFAULT)
    } else {
        val dir = baseDir ?: return null
        val f = File(dir, android.net.Uri.decode(src)).canonicalFile
        if (!f.path.startsWith(dir.canonicalPath)) return null // stay inside the document's folder
        f.readBytes()
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}
