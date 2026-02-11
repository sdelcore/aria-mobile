package com.aria.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

// Terminal dark color scheme - always dark for terminal aesthetic
private val TerminalColorScheme = darkColorScheme(
    // Primary colors
    primary = TerminalAccent,
    onPrimary = TerminalTextPrimary,
    primaryContainer = TerminalBgTertiary,
    onPrimaryContainer = TerminalTextPrimary,

    // Secondary colors
    secondary = TerminalTextSecondary,
    onSecondary = TerminalBgPrimary,
    secondaryContainer = TerminalBgSecondary,
    onSecondaryContainer = TerminalTextSecondary,

    // Tertiary colors
    tertiary = TerminalInfo,
    onTertiary = TerminalBgPrimary,
    tertiaryContainer = TerminalBgTertiary,
    onTertiaryContainer = TerminalTextPrimary,

    // Background colors
    background = TerminalBgPrimary,
    onBackground = TerminalTextPrimary,

    // Surface colors
    surface = TerminalBgSecondary,
    onSurface = TerminalTextPrimary,
    surfaceVariant = TerminalBgTertiary,
    onSurfaceVariant = TerminalTextSecondary,

    // Error colors
    error = TerminalError,
    onError = TerminalTextPrimary,
    errorContainer = Color(0xFF3D2929),
    onErrorContainer = TerminalError,

    // Outline colors
    outline = TerminalBorder,
    outlineVariant = TerminalBorderFocus,

    // Inverse colors
    inverseSurface = TerminalTextPrimary,
    inverseOnSurface = TerminalBgPrimary,
    inversePrimary = TerminalAccentMuted
)

// Minimal rounded corners for terminal aesthetic
val TerminalShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(8.dp)
)

@Composable
fun AriaTheme(
    darkTheme: Boolean = true,  // Always dark for terminal aesthetic
    dynamicColor: Boolean = false,  // Disable dynamic colors
    content: @Composable () -> Unit
) {
    val colorScheme = TerminalColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = colorScheme.background.toArgb()
            window.navigationBarColor = colorScheme.background.toArgb()
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = TerminalShapes,
        content = content
    )
}
