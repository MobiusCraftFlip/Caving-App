package com.caving.app.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.caving.app.library.Route
import com.caving.app.library.RoutePoint
import com.caving.app.library.Scale
import java.util.Locale
import kotlin.math.hypot

/**
 * Distances on a survey. Points are fractions of the page, so they're turned into the page's
 * shape ([size]: its width and height in any units) before measuring; the scale says how many
 * metres one of those units is.
 */
object Distances {
    /** Metres per unit of [size] on [page] (null for an image), or null without a usable scale. */
    fun metresPerUnit(scale: Scale?, page: Int?, size: IntSize): Double? {
        if (scale == null || size.width <= 0 || size.height <= 0) return null
        if (page != null && (scale.page ?: 1) != page) return null
        val d = hypot((scale.x2 - scale.x1) * size.width, (scale.y2 - scale.y1) * size.height)
        return if (d > 0) scale.metres / d else null
    }

    fun length(points: List<RoutePoint>, size: IntSize, metresPerUnit: Double): Double =
        points.zipWithNext { a, b -> hypot((b.x - a.x) * size.width, (b.y - a.y) * size.height) }.sum() * metresPerUnit

    fun format(m: Double): String = when {
        m < 10 -> String.format(Locale.ROOT, "%.1f m", m)
        m < 1000 -> "${Math.round(m)} m"
        else -> String.format(Locale.ROOT, "%.2f km", m / 1000)
    }
}

val RulerIcon: ImageVector by lazy {
    ImageVector.Builder("Ruler", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
            moveTo(2f, 8f); lineTo(22f, 8f); lineTo(22f, 16f); lineTo(2f, 16f); close()
            moveTo(6f, 8f); lineTo(6f, 11f)
            moveTo(10f, 8f); lineTo(10f, 12.5f)
            moveTo(14f, 8f); lineTo(14f, 11f)
            moveTo(18f, 8f); lineTo(18f, 12.5f)
        }
    }.build()
}

/** The ruler and setting the scale: up to two points tapped on the document (fractions). */
class Measurer {
    var settingScale by mutableStateOf(false)
    var points by mutableStateOf<List<Offset>>(emptyList())
        private set
    var metresText by mutableStateOf("")

    fun tap(x: Float, y: Float) {
        points = if (points.size >= 2) listOf(Offset(x, y)) else points + Offset(x, y)
    }

    fun move(i: Int, x: Float, y: Float) {
        if (i in points.indices) points = points.toMutableList().also { it[i] = Offset(x, y) }
    }

    fun clear() {
        points = emptyList()
    }
}

private val ScaleGreen = Color(0xFF2E7D32)
private val RulerInk = Color(0xFF212121)

/** The measuring line, the saved scale (in green) and their labels, with handles on the points being placed. */
fun measureOverlays(
    m: Measurer,
    scale: Scale?,
    page: Int?,
    size: IntSize,
    onContentSize: (Int, Int) -> Unit,
    /** Drawn underneath, e.g. the routes. */
    under: List<RouteLine> = emptyList(),
): Overlays {
    val lines = under.toMutableList()
    val labels = mutableListOf<OverlayLabel>()
    val perUnit = Distances.metresPerUnit(scale, page, size)
    if (scale != null && (page == null || (scale.page ?: 1) == page)) {
        val a = Offset(scale.x1.toFloat(), scale.y1.toFloat())
        val b = Offset(scale.x2.toFloat(), scale.y2.toFloat())
        lines += RouteLine(listOf(a, b), ScaleGreen, selected = false, dashed = true)
        labels += OverlayLabel((a + b) / 2f, "Scale: ${Distances.format(scale.metres)}", ScaleGreen)
    }
    val colour = if (m.settingScale) ScaleGreen else RulerInk
    if (m.points.size == 2) {
        lines += RouteLine(m.points, colour, selected = true, dashed = true)
        val d = perUnit?.let { Distances.length(m.points.map { RoutePoint(it.x.toDouble(), it.y.toDouble()) }, size, it) }
        if (!m.settingScale && d != null) labels += OverlayLabel((m.points[0] + m.points[1]) / 2f, Distances.format(d), RulerInk)
    }
    return Overlays(
        lines = lines,
        labels = labels,
        handles = m.points,
        handleColour = colour,
        onHandleMoved = { i, x, y, _ -> m.move(i, x, y) },
        onTap = m::tap,
        onContentSize = onContentSize,
    )
}

/** The bar shown over the document while measuring. */
@Composable
fun MeasurePanel(
    m: Measurer,
    scale: Scale?,
    page: Int?,
    size: IntSize,
    routes: List<Route>,
    canSetScale: Boolean,
    onSaveScale: (Scale) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val perUnit = Distances.metresPerUnit(scale, page, size)
    Surface(modifier.fillMaxWidth(), tonalElevation = 3.dp, shadowElevation = 4.dp) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = !m.settingScale, onClick = { m.settingScale = false; m.clear() }, label = { Text("Ruler") })
                Spacer(Modifier.width(8.dp))
                FilterChip(
                    selected = m.settingScale,
                    enabled = canSetScale,
                    onClick = { m.settingScale = true; m.clear(); m.metresText = scale?.let { trimNumber(it.metres) } ?: "" },
                    label = { Text("Set scale") },
                )
                Spacer(Modifier.weight(1f))
                Button(onClick = onDone) { Text("Done") }
            }
            if (m.settingScale) {
                if (m.points.size < 2) {
                    Hint(if (m.points.isEmpty()) "Tap one end of the survey's scale bar (zoom in for accuracy)." else "Tap the other end of the scale bar.")
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val metres = m.metresText.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }
                        OutlinedTextField(
                            m.metresText, { m.metresText = it },
                            Modifier.weight(1f),
                            label = { Text("Length in metres") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        )
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            enabled = metres != null,
                            onClick = {
                                val (a, b) = m.points
                                onSaveScale(Scale(a.x.toDouble(), a.y.toDouble(), b.x.toDouble(), b.y.toDouble(), metres!!, page))
                                m.settingScale = false
                                m.clear()
                            },
                        ) { Text("Save scale") }
                    }
                    Hint("Drag the ends to adjust.")
                }
            } else {
                val d = if (m.points.size == 2 && perUnit != null) {
                    Distances.length(m.points.map { RoutePoint(it.x.toDouble(), it.y.toDouble()) }, size, perUnit)
                } else null
                Text(
                    when {
                        perUnit == null && scale != null && page != null -> "The scale was set on page ${scale.page ?: 1}, so distances on this page aren't known."
                        perUnit == null -> "Set the scale first, so distances can be worked out."
                        d != null -> "Distance: ${Distances.format(d)}"
                        m.points.isEmpty() -> "Tap where to measure from."
                        else -> "Tap where to measure to."
                    },
                    style = if (d != null) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                )
                if (perUnit != null) {
                    val lengths = routes.withIndex()
                        .filter { (_, r) -> page == null || (r.page ?: 1) == page }
                        .joinToString(" · ") { (i, r) -> "${routeTitle(routes, i)} ${Distances.format(Distances.length(r.points, size, perUnit))}" }
                    if (lengths.isNotEmpty()) Hint("Routes: $lengths")
                    if (d != null) Hint("Tap to measure again. Drag the ends to adjust.")
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun trimNumber(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else v.toString()
