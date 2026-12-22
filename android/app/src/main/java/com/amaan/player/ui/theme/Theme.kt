package com.amaan.player.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Violet = Color(0xFF8B5CF6)
val VioletLight = Color(0xFFA78BFA)
val VioletDim = Color(0xFF6D4AE0)
val PinkAccent = Color(0xFFF472B6)
val CyanAccent = Color(0xFF22D3EE)

private val PlayerDarkColors = darkColorScheme(
    primary = Violet,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF3A2A6B),
    onPrimaryContainer = Color(0xFFEDE4FF),
    inversePrimary = Color(0xFF5B3FD0),
    secondary = VioletLight,
    onSecondary = Color(0xFF1B1035),
    secondaryContainer = Color(0xFF2C2350),
    onSecondaryContainer = Color(0xFFE6DCFF),
    tertiary = CyanAccent,
    onTertiary = Color(0xFF062A31),
    tertiaryContainer = Color(0xFF123A44),
    onTertiaryContainer = Color(0xFFCFF8FF),
    background = Color(0xFF0B0B10),
    onBackground = Color(0xFFECEBF4),
    surface = Color(0xFF101017),
    onSurface = Color(0xFFECEBF4),
    surfaceVariant = Color(0xFF1A1A24),
    onSurfaceVariant = Color(0xFFA8A5B8),
    surfaceTint = Violet,
    inverseSurface = Color(0xFFE9E7F1),
    inverseOnSurface = Color(0xFF1A1A22),
    error = Color(0xFFF87171),
    onError = Color(0xFF2A0B0B),
    errorContainer = Color(0xFF4A1D1D),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF3B3B4B),
    outlineVariant = Color(0xFF262633),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF262633),
    surfaceDim = Color(0xFF0B0B10),
    surfaceContainerLowest = Color(0xFF08080C),
    surfaceContainerLow = Color(0xFF12121A),
    surfaceContainer = Color(0xFF16161F),
    surfaceContainerHigh = Color(0xFF1C1C27),
    surfaceContainerHighest = Color(0xFF232330),
)

private val PlayerTypography = Typography(
    displaySmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 36.sp, lineHeight = 42.sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 34.sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 28.sp, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp),
)

private val PlayerShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun PlayerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PlayerDarkColors,
        typography = PlayerTypography,
        shapes = PlayerShapes,
        content = content,
    )
}
