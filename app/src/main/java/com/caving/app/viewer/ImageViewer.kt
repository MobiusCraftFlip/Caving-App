package com.caving.app.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.exifinterface.media.ExifInterface
import com.caving.app.ui.common.CenteredMessage
import com.caving.app.ui.common.InvertFilter
import com.caving.app.ui.common.ZoomableBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface Loaded {
    data object Loading : Loaded
    data object Failed : Loaded
    data class Ok(val bitmap: ImageBitmap) : Loaded
}

@Composable
fun ImageViewer(
    file: File,
    invert: Boolean,
    initialZoom: ZoomPosition? = null,
    onZoomChanged: (ZoomPosition) -> Unit = {},
) {
    // Deep zoom for anything the region decoder can read (JPEG, PNG, WebP, HEIF); other formats
    // use a single sampled bitmap.
    val region by produceState<Pair<ImageRegionSource?, Boolean>>(null to false, file) {
        value = withContext(Dispatchers.IO) {
            ImageRegionSource.open(file, exifRotation(file).toInt()) to true
        }
    }
    val (source, checked) = region
    DisposableEffect(source) { onDispose { source?.close() } }
    when {
        !checked -> Unit
        source != null -> DeepZoomViewer(source, invert, resetKey = file, initial = initialZoom, onZoomChanged = onZoomChanged)
        else -> SampledImageViewer(file, invert)
    }
}

@Composable
private fun SampledImageViewer(file: File, invert: Boolean) {
    val state by produceState<Loaded>(Loaded.Loading, file) {
        value = withContext(Dispatchers.IO) {
            decodeSampled(file)?.let { Loaded.Ok(it.asImageBitmap()) } ?: Loaded.Failed
        }
    }
    when (val s = state) {
        Loaded.Loading -> Unit
        Loaded.Failed -> CenteredMessage("Could not open this image.")
        is Loaded.Ok -> ZoomableBox(Modifier.fillMaxSize(), resetKey = file) {
            Image(
                bitmap = s.bitmap,
                contentDescription = file.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                colorFilter = if (invert) InvertFilter else null,
            )
        }
    }
}

/** Decodes at a reduced size so huge survey scans don't exhaust memory, honouring EXIF rotation. */
private fun decodeSampled(file: File, maxDim: Int = 4096, maxPixels: Long = 16_000_000L): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim ||
        (bounds.outWidth / sample).toLong() * (bounds.outHeight / sample) > maxPixels
    ) sample *= 2
    val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null

    val rotation = exifRotation(file)
    if (rotation == 0f) return bmp
    val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation) }, true)
    if (rotated != bmp) bmp.recycle()
    return rotated
}

private fun exifRotation(file: File): Float = runCatching {
    when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
}.getOrDefault(0f)
