package com.caving.app.ui.common

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.caving.app.library.DocType
import com.caving.app.library.FileKind
import kotlinx.coroutines.delay

/**
 * Pinch to zoom, drag to pan, double tap to toggle zoom. [resetKey] resets the transform
 * (e.g. on page change). [onSettled] fires once panning and zooming stop, so callers can
 * render the visible area at higher resolution.
 */
@Composable
fun ZoomableBox(
    modifier: Modifier = Modifier,
    resetKey: Any? = null,
    maxScale: Float = 8f,
    onSettled: (scale: Float, offset: Offset) -> Unit = { _, _ -> },
    /** Transform to start with (e.g. restoring where the user was zoomed to). */
    initialScale: Float = 1f,
    initialOffset: Offset = Offset.Zero,
    /**
     * Drawn over the content without being scaled (e.g. markers that keep their size), given the
     * current transform: a content point p shows at centre + (p - centre) * scale + offset.
     */
    overlay: @Composable BoxScope.(scale: Float, offset: Offset) -> Unit = { _, _ -> },
    /** A single tap (after the double-tap wait), with the current transform; null for none. */
    onTap: ((at: Offset, scale: Float, offset: Offset) -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    var scale by remember(resetKey) { mutableFloatStateOf(initialScale) }
    var offset by remember(resetKey) { mutableStateOf(initialOffset) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    fun clamp(o: Offset, s: Float): Offset {
        val maxX = size.width * (s - 1f) / 2f
        val maxY = size.height * (s - 1f) / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    val settled by rememberUpdatedState(onSettled)
    val tapped by rememberUpdatedState(onTap)
    LaunchedEffect(scale, offset) {
        delay(250)
        settled(scale, offset)
    }

    Box(
        modifier
            .clipToBounds()
            .onSizeChanged { size = it }
            .pointerInput(resetKey) {
                detectTapGestures(onTap = { at -> tapped?.invoke(at, scale, offset) }, onDoubleTap = { tap ->
                    if (scale > 1.05f) {
                        scale = 1f
                        offset = Offset.Zero
                    } else {
                        val target = 3f.coerceAtMost(maxScale)
                        val c = tap - Offset(size.width / 2f, size.height / 2f)
                        offset = clamp(c - c * target, target)
                        scale = target
                    }
                })
            }
            .pointerInput(resetKey) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val newScale = (scale * zoom).coerceIn(1f, maxScale)
                    val c = centroid - Offset(size.width / 2f, size.height / 2f)
                    val newOffset = c - (c - offset) * (newScale / scale) + pan
                    scale = newScale
                    offset = clamp(newOffset, newScale)
                }
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            contentAlignment = Alignment.Center,
            content = content,
        )
        overlay(scale, offset)
    }
}

/** Increments every time the screen resumes; use as a key to re-check permissions/settings. */
@Composable
fun rememberResumeCount(): Int {
    val owner = LocalLifecycleOwner.current
    var count by remember { mutableIntStateOf(0) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) count++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return count
}

fun Context.hasPermission(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

/** File-type badge; a marked document shows its type's icon instead of the extension. */
@Composable
fun KindBadge(kind: FileKind, docType: DocType? = null) {
    if (docType != null) {
        val color = DocIcons.colorOf(docType)
        Box(
            Modifier
                .size(width = 44.dp, height = 28.dp)
                .background(color.copy(alpha = 0.18f), RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(DocIcons.of(docType), docType.label, tint = color, modifier = Modifier.size(22.dp))
        }
        return
    }
    val (label, color) = when (kind) {
        FileKind.FOLDER -> "DIR" to Color(0xFF8D6E63)
        FileKind.PDF -> "PDF" to Color(0xFFE57373)
        FileKind.IMAGE -> "IMG" to Color(0xFF64B5F6)
        FileKind.MARKDOWN -> "MD" to Color(0xFF81C784)
        FileKind.TEXT -> "TXT" to Color(0xFFAED581)
        FileKind.VIDEO -> "VID" to Color(0xFFBA68C8)
        FileKind.OTHER -> "?" to Color(0xFF757575)
    }
    Box(
        Modifier
            .size(width = 44.dp, height = 28.dp)
            .background(color.copy(alpha = 0.18f), RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun CenteredMessage(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
