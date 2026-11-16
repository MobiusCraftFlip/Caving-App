package com.caving.app.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import androidx.compose.foundation.Canvas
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

/** The same colour inversion as InvertFilter, for drawing on the platform canvas. */
private val INVERT = ColorMatrixColorFilter(
    floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    )
)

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
    invert: Boolean,
    resetKey: Any?,
    initial: ZoomPosition? = null,
    onZoomChanged: (ZoomPosition) -> Unit = {},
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
        paint.colorFilter = if (invert) INVERT else null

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
