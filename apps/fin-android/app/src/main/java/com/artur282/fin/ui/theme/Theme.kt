package com.artur282.fin.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

// Señal is flat: every corner is square, no shadows, 2 dp ink borders.
private val SenalShapes = Shapes(
    extraSmall = RoundedCornerShape(0.dp),
    small = RoundedCornerShape(0.dp),
    medium = RoundedCornerShape(0.dp),
    large = RoundedCornerShape(0.dp),
    extraLarge = RoundedCornerShape(0.dp),
)

private val SenalColorScheme = lightColorScheme(
    primary = Signal,
    onPrimary = Paper,
    primaryContainer = Signal,
    onPrimaryContainer = Paper,
    secondary = Ink,
    onSecondary = Paper,
    secondaryContainer = LightGray,
    onSecondaryContainer = Ink,
    tertiary = Positive,
    onTertiary = Paper,
    background = Paper,
    onBackground = Ink,
    surface = Paper,
    onSurface = Ink,
    surfaceVariant = LightGray,
    onSurfaceVariant = Muted,
    surfaceContainer = Paper,
    surfaceContainerHigh = Paper,
    surfaceContainerHighest = LightGray,
    inverseSurface = Ink,
    inverseOnSurface = Paper,
    error = SignalDark,
    onError = Paper,
    errorContainer = Paper,
    onErrorContainer = SignalDark,
    outline = Ink,
    outlineVariant = LightGray,
    scrim = Ink,
)

@Composable
fun FinTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SenalColorScheme,
        typography = SenalTypography,
        shapes = SenalShapes,
        content = content,
    )
}
