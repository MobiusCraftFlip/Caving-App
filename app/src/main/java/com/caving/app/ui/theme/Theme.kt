package com.caving.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Pure black everywhere: black pixels are switched off on OLED screens. */
private val CaveColors = darkColorScheme(
    primary = Color(0xFFFFB74D),
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF3D2A00),
    onPrimaryContainer = Color(0xFFFFDDB0),
    secondary = Color(0xFF90A4AE),
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFF1E2A30),
    onSecondaryContainer = Color(0xFFCFD8DC),
    background = Color.Black,
    onBackground = Color(0xFFE0E0E0),
    surface = Color.Black,
    onSurface = Color(0xFFE0E0E0),
    surfaceVariant = Color(0xFF1A1A1A),
    onSurfaceVariant = Color(0xFFBDBDBD),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF080808),
    surfaceContainer = Color(0xFF0E0E0E),
    surfaceContainerHigh = Color(0xFF161616),
    surfaceContainerHighest = Color(0xFF1E1E1E),
    outline = Color(0xFF555555),
    outlineVariant = Color(0xFF2A2A2A),
    error = Color(0xFFEF5350),
    onError = Color.Black,
    errorContainer = Color(0xFF3B0D0C),
    onErrorContainer = Color(0xFFFFB4AB),
)

@Composable
fun CaveTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = CaveColors, content = content)
}
