package com.colabpribadi.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ColabOrange = Color(0xFFFF9F1C)
val ColabYellow = Color(0xFFFFD166)
val ColabTeal = Color(0xFF72D6C9)
val ColabBg = Color(0xFF0F1115)
val ColabSurface = Color(0xFF161B23)
val ColabSurfaceVariant = Color(0xFF222A36)
val ColabText = Color(0xFFE8EBF0)
val ColabMuted = Color(0xFFAAB4C3)

private val AppDarkColorScheme = darkColorScheme(
    primary = ColabOrange,
    onPrimary = Color(0xFF2A1700),
    primaryContainer = Color(0xFF4A2D00),
    onPrimaryContainer = Color(0xFFFFDDB5),
    secondary = ColabTeal,
    onSecondary = Color(0xFF003731),
    secondaryContainer = Color(0xFF163C38),
    onSecondaryContainer = Color(0xFFB6F2EA),
    tertiary = ColabYellow,
    onTertiary = Color(0xFF2C2200),
    background = ColabBg,
    onBackground = ColabText,
    surface = ColabSurface,
    onSurface = ColabText,
    surfaceVariant = ColabSurfaceVariant,
    onSurfaceVariant = Color(0xFFC2CAD6),
    outline = Color(0xFF5A6576),
    outlineVariant = Color(0xFF343E4D),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF4D0000),
    errorContainer = Color(0xFF5A1B1B),
    onErrorContainer = Color(0xFFFFDAD6)
)

@Composable
fun ColabPribadiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AppDarkColorScheme,
        content = content
    )
}
