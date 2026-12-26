package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = SignalTealBright,
    onPrimary = Color(0xFF002A25),
    primaryContainer = Color(0xFF0B463F),
    onPrimaryContainer = Color(0xFFB4F5EC),
    secondary = RelayAmberBright,
    onSecondary = Color(0xFF331C00),
    secondaryContainer = Color(0xFF4F3106),
    onSecondaryContainer = Color(0xFFFFE5B4),
    tertiary = Color(0xFF7CB4E8),
    onTertiary = Color(0xFF0A2540),
    tertiaryContainer = Color(0xFF1D3B59),
    onTertiaryContainer = Color(0xFFD5E9FC),
    background = SurfaceCanvasDark,
    onBackground = InkPrimaryDark,
    surface = SurfaceCanvasDark,
    onSurface = InkPrimaryDark,
    surfaceVariant = SurfaceCardAltDark,
    onSurfaceVariant = InkSecondaryDark,
    surfaceContainerLowest = SurfaceCanvasDark,
    surfaceContainerLow = SurfaceCardDark,
    surfaceContainer = SurfaceCardAltDark,
    surfaceContainerHigh = SurfaceHighestDark,
    outline = HairlineDark,
    outlineVariant = Color(0xFF1D2B38),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = ErrorContainerDark,
    onErrorContainer = Color(0xFFFECACA)
)

private val LightColorScheme = lightColorScheme(
    primary = SignalTeal,
    onPrimary = Color.White,
    primaryContainer = SignalTealContainer,
    onPrimaryContainer = OnSignalTealContainer,
    secondary = RelayAmber,
    onSecondary = Color.White,
    secondaryContainer = RelayAmberContainer,
    onSecondaryContainer = OnRelayAmberContainer,
    tertiary = NavySlate,
    onTertiary = Color.White,
    tertiaryContainer = NavySlateContainer,
    onTertiaryContainer = OnNavySlateContainer,
    background = SurfaceCanvasLight,
    onBackground = InkPrimaryLight,
    surface = SurfaceCanvasLight,
    onSurface = InkPrimaryLight,
    surfaceVariant = SurfaceCardAltLight,
    onSurfaceVariant = InkSecondaryLight,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = SurfaceCardLight,
    surfaceContainer = SurfaceCardAltLight,
    surfaceContainerHigh = SurfaceHighestLight,
    outline = HairlineLight,
    outlineVariant = Color(0xFFDFE6ED),
    error = ErrorRed,
    onError = Color.White,
    errorContainer = ErrorContainerLight,
    onErrorContainer = Color(0xFF7F1D1D)
)

val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = AppShapes,
        content = content
    )
}
