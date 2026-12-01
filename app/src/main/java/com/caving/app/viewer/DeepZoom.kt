package com.caving.app.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.caving.app.library.DocType
import com.caving.app.ui.common.DocIcons
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.caving.app.ui.common.ZoomableBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Content that can be shown at any zoom: a cheap overview of the whole thing, plus sharp
 * renders of just the part on screen. Sizes are in "units": image pixels, or PDF points.
 */
interface DetailSource {
    val width: Int
    val height: Int

    /** How far zooming is allowed: screen pixels per unit at maximum zoom. */
    val maxPxPerUnit: Float

    /** The whole content, roughly [w] x [h] pixels. */
    fun overview(w: Int, h: Int): Bitmap?

    /** Region [r] (in units) rendered at roughly [w] x [h] pixels. */
    fun region(r: Rect, w: Int, h: Int): Bitmap?
}

/** Largest bitmap side drawn at once; bigger ones can exceed the GPU's texture limit. */
private const val MAX_SIDE = 4096
private const val MAX_DETAIL_PIXELS = 12_000_000f

/**
 * Large images decoded a piece at a time with [BitmapRegionDecoder], so a 340-megapixel survey
 * scan shows at full resolution when zoomed in while never being loaded whole. [rotation]
 * (0/90/180/270, from EXIF) is applied, so units are in display orientation.
 */
class ImageRegionSource private constructor(
    private val file: File,
    private val decoder: BitmapRegionDecoder,
    private val rotation: Int,
) : DetailSource, Closeable {
    private val lock = Any()
    private var closed = false
    private val rawW = decoder.width
    private val rawH = decoder.height
    private val sideways = rotation == 90 || rotation == 270

    override val width = if (sideways) rawH else rawW
    override val height = if (sideways) rawW else rawH

    /** Up to 3 screen pixels per image pixel, so the finest detail is easy to read. */
    override val maxPxPerUnit = 3f

    /** Power-of-two subsampling giving at least [w] x [h] (display orientation), within texture limits. */
    private fun sampleFor(rw: Int, rh: Int, w: Int, h: Int, maxPixels: Long): Int {
        val (tw, th) = if (sideways) h to w else w to h
        var sample = 1
        while (rw / (sample * 2) >= tw && rh / (sample * 2) >= th) sample *= 2
        while (rw / sample > MAX_SIDE || rh / sample > MAX_SIDE || (rw / sample).toLong() * (rh / sample) > maxPixels) sample *= 2
        return sample
    }

    override fun overview(w: Int, h: Int): Bitmap? {
        val sample = sampleFor(rawW, rawH, w, h, 16_000_000L)
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.let(::rotate)
    }

    override fun region(r: Rect, w: Int, h: Int): Bitmap? {
        // Display-orientation rect back to the stored (unrotated) image.
        val raw = when (rotation) {
            90 -> Rect(r.top, rawH - r.right, r.bottom, rawH - r.left)
            180 -> Rect(rawW - r.right, rawH - r.bottom, rawW - r.left, rawH - r.top)
            270 -> Rect(rawW - r.bottom, r.left, rawW - r.top, r.right)
            else -> Rect(r)
        }
        val sample = sampleFor(raw.width(), raw.height(), w, h, Long.MAX_VALUE)
        val bmp = synchronized(lock) {
            if (closed) return null
            runCatching { decoder.decodeRegion(raw, BitmapFactory.Options().apply { inSampleSize = sample }) }.getOrNull()
        } ?: return null
        return rotate(bmp)
    }

    private fun rotate(bmp: Bitmap): Bitmap {
        if (rotation == 0) return bmp
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
        if (out !== bmp) bmp.recycle()
        return out
    }

    override fun close() = synchronized(lock) {
        if (!closed) {
            closed = true
            decoder.recycle()
        }
    }

    companion object {
        /** Null for formats the region decoder can't read (e.g. GIF, BMP). */
        fun open(file: File, rotation: Int): ImageRegionSource? = runCatching {
            val d = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(file.path)
            } else {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(file.path, false)
            }
            ImageRegionSource(file, d!!, rotation)
        }.getOrNull()
    }
}

private class Detail(val bitmap: Bitmap, val rect: Rect) {
    val pxPerUnit get() = bitmap.width / rect.width().toFloat()
}

/**
 * Pinch-zoom viewer for a [DetailSource]. The overview is always drawn; once the view settles,
 * the visible area (plus a margin, so small pans stay sharp) is rendered at screen resolution
 * and drawn on top.
 */
/** A zoom position independent of screen size: scale over fit, and the centred point as fractions. */
data class ZoomPosition(val scale: Float, val centreX: Float, val centreY: Float)

@Composable
fun DeepZoomViewer(
    source: DetailSource,
    resetKey: Any?,
    initial: ZoomPosition? = null,
    onZoomChanged: (ZoomPosition) -> Unit = {},
    /** Drawn on top at a fixed size, wherever the content is zoomed to. */
    overlays: Overlays = Overlays(),
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val vw = constraints.maxWidth
        val vh = constraints.maxHeight
        if (vw <= 0 || vh <= 0 || source.width <= 0 || source.height <= 0) return@BoxWithConstraints

        // Layout at zoom 1: content fitted and centred.
        val fit = min(vw / source.width.toFloat(), vh / source.height.toFloat())
        val left = (vw - source.width * fit) / 2f
        val top = (vh - source.height * fit) / 2f
        val maxScale = max(4f, source.maxPxPerUnit / fit)

        val overview by produceState<Bitmap?>(null, source, vw, vh) {
            value = withContext(Dispatchers.IO) {
                source.overview(ceil(source.width * fit * 2).toInt(), ceil(source.height * fit * 2).toInt())
            }
        }
        // Saved centre point -> offset: the centred layer point is (view centre - offset / scale).
        val start = remember(source) {
            initial?.let { z ->
                val s = z.scale.coerceIn(1f, maxScale)
                val px = left + z.centreX * source.width * fit
                val py = top + z.centreY * source.height * fit
                s to Offset((vw / 2f - px) * s, (vh / 2f - py) * s)
            } ?: (1f to Offset.Zero)
        }
        var detail by remember(source) { mutableStateOf<Detail?>(null) }
        var view by remember(source) { mutableStateOf(start) }

        LaunchedEffect(source, view, overview, vw, vh) {
            val ov = overview ?: return@LaunchedEffect
            val (scale, offset) = view
            val pxPerUnit = fit * scale
            if (pxPerUnit <= ov.width / source.width.toFloat() * 1.15f) {
                detail = null // the overview is already sharp enough
                return@LaunchedEffect
            }
            // Screen corners mapped back to content units (the zoom is about the view centre).
            fun ux(sx: Float) = (vw / 2f + (sx - vw / 2f - offset.x) / scale - left) / fit
            fun uy(sy: Float) = (vh / 2f + (sy - vh / 2f - offset.y) / scale - top) / fit
            val l = ux(0f)
            val r = ux(vw.toFloat())
            val t = uy(0f)
            val b = uy(vh.toFloat())
            val visible = Rect(
                floor(l).toInt().coerceAtLeast(0), floor(t).toInt().coerceAtLeast(0),
                ceil(r).toInt().coerceAtMost(source.width), ceil(b).toInt().coerceAtMost(source.height),
            )
            if (visible.isEmpty) return@LaunchedEffect

            val current = detail
            if (current != null && current.rect.contains(visible) && current.pxPerUnit >= pxPerUnit * 0.9f) return@LaunchedEffect

            val padX = (r - l) * 0.25f
            val padY = (b - t) * 0.25f
            val rect = Rect(
                floor(l - padX).toInt().coerceAtLeast(0), floor(t - padY).toInt().coerceAtLeast(0),
                ceil(r + padX).toInt().coerceAtMost(source.width), ceil(b + padY).toInt().coerceAtMost(source.height),
            )
            var outW = rect.width() * pxPerUnit
            var outH = rect.height() * pxPerUnit
            val k = minOf(1f, MAX_SIDE / outW, MAX_SIDE / outH, sqrt(MAX_DETAIL_PIXELS / (outW * outH)))
            outW *= k
            outH *= k
            val bmp = withContext(Dispatchers.IO) {
                source.region(rect, outW.toInt().coerceAtLeast(1), outH.toInt().coerceAtLeast(1))
            } ?: return@LaunchedEffect
            detail = Detail(bmp, rect)
        }

        val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
        val reportSize by rememberUpdatedState(overlays.onContentSize)
        LaunchedEffect(source) { reportSize?.invoke(source.width, source.height) }

        ZoomableBox(
            Modifier.fillMaxSize(),
            resetKey = resetKey,
            maxScale = maxScale,
            initialScale = start.first,
            initialOffset = start.second,
            onSettled = { s, o ->
                view = s to o
                val cx = (vw / 2f - o.x / s - left) / (source.width * fit)
                val cy = (vh / 2f - o.y / s - top) / (source.height * fit)
                onZoomChanged(ZoomPosition(s, cx.coerceIn(0f, 1f), cy.coerceIn(0f, 1f)))
            },
            onTap = overlays.onTap?.let { tap ->
                { at, scale, offset ->
                    // Screen -> layer pixel -> content fraction (the inverse of toScreen below).
                    val px = vw / 2f + (at.x - vw / 2f - offset.x) / scale
                    val py = vh / 2f + (at.y - vh / 2f - offset.y) / scale
                    val x = (px - left) / (source.width * fit)
                    val y = (py - top) / (source.height * fit)
                    if (x in 0f..1f && y in 0f..1f) tap(x, y)
                }
            },
            overlay = { scale, offset ->
                // Content fraction -> layer pixel -> screen (zoomed about the view centre).
                val toScreen = { x: Float, y: Float ->
                    val px = left + x * source.width * fit
                    val py = top + y * source.height * fit
                    Offset(vw / 2f + (px - vw / 2f) * scale + offset.x, vh / 2f + (py - vh / 2f) * scale + offset.y)
                }
                val fromScreen = { at: Offset ->
                    val px = vw / 2f + (at.x - vw / 2f - offset.x) / scale
                    val py = vh / 2f + (at.y - vh / 2f - offset.y) / scale
                    Offset(((px - left) / (source.width * fit)).coerceIn(0f, 1f), ((py - top) / (source.height * fit)).coerceIn(0f, 1f))
                }
                if (overlays.lines.isNotEmpty()) RouteLines(overlays.lines, toScreen)
                if (overlays.markers.isNotEmpty()) MarkerLayer(overlays.markers, toScreen)
                if (overlays.labels.isNotEmpty()) LabelLayer(overlays.labels, toScreen)
                if (overlays.handles.isNotEmpty()) HandleLayer(overlays, toScreen, fromScreen)
            },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawIntoCanvas { c ->
                    val nc = c.nativeCanvas
                    overview?.let {
                        nc.drawBitmap(it, null, RectF(left, top, left + source.width * fit, top + source.height * fit), paint)
                    }
                    detail?.let { d ->
                        val dst = RectF(
                            left + d.rect.left * fit, top + d.rect.top * fit,
                            left + d.rect.right * fit, top + d.rect.bottom * fit,
                        )
                        nc.drawBitmap(d.bitmap, null, dst, paint)
                    }
                }
            }
        }
    }
}

/**
 * What's drawn over a document: [markers] (rigging topos), [lines] (routes), and while a route is
 * being edited, [handles] on its points that can be dragged ([onHandleMoved]: index, x, y, and
 * whether the drag has ended) and [onTap] for taps on the document. Positions are fractions.
 */
class Overlays(
    val markers: List<MapMarker> = emptyList(),
    val lines: List<RouteLine> = emptyList(),
    val handles: List<Offset> = emptyList(),
    val handleColour: Color = Color.White,
    val onHandleMoved: (index: Int, x: Float, y: Float, done: Boolean) -> Unit = { _, _, _, _ -> },
    val onTap: ((x: Float, y: Float) -> Unit)? = null,
    /** Text tags (e.g. distances), centred just above their points. */
    val labels: List<OverlayLabel> = emptyList(),
    /** Told the content's size (image pixels or PDF points), whose shape distances need. */
    val onContentSize: ((width: Int, height: Int) -> Unit)? = null,
)

/** A route's (or measurement's) line: [points] as fractions of the page. */
class RouteLine(val points: List<Offset>, val colour: Color, val selected: Boolean, val dashed: Boolean = false)

class OverlayLabel(val at: Offset, val text: String, val colour: Color)

/** Lines keep their width on screen; each has a pale edge so it shows on dark and light parts. */
@Composable
private fun RouteLines(lines: List<RouteLine>, toScreen: (Float, Float) -> Offset) {
    Canvas(Modifier.fillMaxSize()) {
        for (line in lines) {
            if (line.points.size < 2) continue
            val path = Path()
            line.points.forEachIndexed { k, p ->
                val at = toScreen(p.x, p.y)
                if (k == 0) path.moveTo(at.x, at.y) else path.lineTo(at.x, at.y)
            }
            val w = (if (line.dashed) 2.5.dp else if (line.selected) 5.dp else 3.5.dp).toPx()
            val dash = if (line.dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())) else null
            drawPath(path, Color.White.copy(alpha = 0.7f), style = Stroke(w + 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, line.colour, style = Stroke(w, cap = if (line.dashed) StrokeCap.Butt else StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dash))
        }
    }
}

/** Tags centred just above their points; they don't take taps. */
@Composable
private fun LabelLayer(labels: List<OverlayLabel>, toScreen: (Float, Float) -> Offset) {
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    Layout(
        content = {
            labels.forEach { l ->
                Text(
                    l.text,
                    Modifier
                        .background(l.colour, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, c ->
        val tags = measurables.map { it.measure(Constraints()) }
        layout(c.maxWidth, c.maxHeight) {
            tags.forEachIndexed { k, t ->
                val at = toScreen(labels[k].at.x, labels[k].at.y)
                t.place(at.x.roundToInt() - t.width / 2, at.y.roundToInt() - t.height - gap)
            }
        }
    }
}

/** Squares on the edited route's points (the start filled in); drag one to move the point. */
@Composable
private fun HandleLayer(o: Overlays, toScreen: (Float, Float) -> Offset, fromScreen: (Offset) -> Offset) {
    val moved by rememberUpdatedState(o.onHandleMoved)
    val toScreenNow by rememberUpdatedState(toScreen)
    val fromScreenNow by rememberUpdatedState(fromScreen)
    val handles by rememberUpdatedState(o.handles)
    Layout(
        content = {
            o.handles.forEachIndexed { i, _ ->
                Box(
                    Modifier
                        .size(44.dp)
                        .pointerInput(i) {
                            var at = Offset.Zero
                            detectDragGestures(
                                onDragStart = { handles.getOrNull(i)?.let { h -> at = toScreenNow(h.x, h.y) } },
                                onDrag = { change, drag ->
                                    change.consume()
                                    at += drag
                                    val f = fromScreenNow(at)
                                    moved(i, f.x, f.y, false)
                                },
                                onDragEnd = {
                                    val f = fromScreenNow(at)
                                    moved(i, f.x, f.y, true)
                                },
                                onDragCancel = {
                                    val f = fromScreenNow(at)
                                    moved(i, f.x, f.y, true)
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(16.dp)
                            .background(if (i == 0) o.handleColour else Color.White, RoundedCornerShape(3.dp))
                            .border(2.5.dp, if (i == 0) Color.White else o.handleColour, RoundedCornerShape(3.dp)),
                    )
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, c ->
        val boxes = measurables.map { it.measure(Constraints()) }
        layout(c.maxWidth, c.maxHeight) {
            boxes.forEachIndexed { k, b ->
                val h = o.handles[k]
                val at = toScreen(h.x, h.y)
                b.place(at.x.roundToInt() - b.width / 2, at.y.roundToInt() - b.height / 2)
            }
        }
    }
}

/** A labelled point on a document, e.g. a rigging topo marked on a survey. [x], [y] are fractions of the page. */
data class MapMarker(val x: Float, val y: Float, val label: String, val available: Boolean, val onClick: () -> Unit)

/** Places each marker centred on its point. */
@Composable
private fun MarkerLayer(markers: List<MapMarker>, toScreen: (Float, Float) -> Offset) {
    Layout(content = { markers.forEach { MarkerPin(it) } }, modifier = Modifier.fillMaxSize()) { measurables, c ->
        val pins = measurables.map { it.measure(Constraints()) }
        layout(c.maxWidth, c.maxHeight) {
            pins.forEachIndexed { k, pin ->
                val at = toScreen(markers[k].x, markers[k].y)
                pin.place(at.x.roundToInt() - pin.width / 2, at.y.roundToInt() - pin.height / 2)
            }
        }
    }
}

/** The rigging topo (crab) icon in a round badge; the tap area is bigger than the badge. */
@Composable
private fun MarkerPin(m: MapMarker) {
    val colour = if (m.available) DocIcons.colorOf(DocType.TOPO) else Color(0xFF616161)
    // Dark on the light orange, white on the grey of a missing topo: both easy to read.
    val ink = if (m.available) Color(0xFF1B1B1B) else Color.White
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClickLabel = "Open ${m.label}", onClick = m.onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(32.dp)
                .shadow(3.dp, CircleShape)
                .background(colour, CircleShape)
                .border(2.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(DocIcons.of(DocType.TOPO), m.label, Modifier.size(20.dp), tint = ink)
        }
    }
}
