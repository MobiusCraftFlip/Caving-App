package com.caving.app.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import com.caving.app.library.DocType

/** Line icons for document types, drawn on a 24x24 grid and tinted by Icon(). */
object DocIcons {
    private fun icon(name: String, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = block,
            )
        }.build()

    /** A folded map. */
    val Survey: ImageVector by lazy {
        icon("Survey") {
            moveTo(3f, 6f); lineTo(9f, 4f); lineTo(15f, 6f); lineTo(21f, 4f)
            lineTo(21f, 18f); lineTo(15f, 20f); lineTo(9f, 18f); lineTo(3f, 20f); close()
            moveTo(9f, 4f); lineTo(9f, 18f)
            moveTo(15f, 6f); lineTo(15f, 20f)
        }
    }

    /** A signpost. */
    val Route: ImageVector by lazy {
        icon("Route") {
            moveTo(12f, 3f); lineTo(12f, 21f)
            moveTo(9f, 21f); lineTo(15f, 21f)
            moveTo(12f, 5f); lineTo(18f, 5f); lineTo(20.5f, 7f); lineTo(18f, 9f); lineTo(12f, 9f)
            moveTo(12f, 11f); lineTo(6f, 11f); lineTo(3.5f, 13f); lineTo(6f, 15f); lineTo(12f, 15f)
        }
    }

    /** A carabiner, with its gate open. */
    val Topo: ImageVector by lazy {
        icon("Topo") {
            moveTo(6f, 15f); lineTo(6f, 17f)
            arcTo(4f, 4f, 0f, false, false, 10f, 21f)
            lineTo(14f, 21f)
            arcTo(4f, 4f, 0f, false, false, 18f, 17f)
            lineTo(18f, 7f)
            arcTo(4f, 4f, 0f, false, false, 14f, 3f)
            lineTo(10f, 3f)
            arcTo(4f, 4f, 0f, false, false, 6f, 7f)
            lineTo(6f, 8f)
            moveTo(6f, 8f); lineTo(8.5f, 14.5f)
        }
    }

    fun of(type: DocType): ImageVector = when (type) {
        DocType.SURVEY -> Survey
        DocType.ROUTE -> Route
        DocType.TOPO -> Topo
    }

    fun colorOf(type: DocType): Color = when (type) {
        DocType.SURVEY -> Color(0xFF4FC3F7)
        DocType.ROUTE -> Color(0xFFAED581)
        DocType.TOPO -> Color(0xFFFF8A65)
    }
}
