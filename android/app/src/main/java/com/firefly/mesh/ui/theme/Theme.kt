package com.firefly.mesh.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val FireflyAmber = Color(0xFFFFB300)
val FireflyAmberLight = Color(0xFFFFE082)
val FireflyAmberDark = Color(0xFFFF8F00)
val FireflyBackground = Color(0xFF0D1117)
val FireflySurface = Color(0xFF161B22)
val FireflySurfaceVariant = Color(0xFF21262D)
val FireflySurfaceContainerHigh = Color(0xFF282E36)
val FireflyBorder = Color(0xFF30363D)
val FireflyOnBackground = Color(0xFFF0F6FC)
val FireflyOnSurfaceVariant = Color(0xFF8B949E)
val FireflyVerifiedGreen = Color(0xFF3FB950)
val FireflyError = Color(0xFFF85149)

private val FireflyDarkColorScheme = darkColorScheme(
    primary = FireflyAmber,
    onPrimary = Color(0xFF1A1200),
    primaryContainer = Color(0xFF3B2A00),
    onPrimaryContainer = FireflyAmberLight,
    secondary = Color(0xFF79C0FF),
    onSecondary = Color(0xFF062038),
    secondaryContainer = Color(0xFF13314A),
    onSecondaryContainer = Color(0xFFC9E5FF),
    tertiary = FireflyVerifiedGreen,
    onTertiary = Color(0xFF04220B),
    tertiaryContainer = Color(0xFF12361B),
    onTertiaryContainer = Color(0xFFAFF5B4),
    background = FireflyBackground,
    onBackground = FireflyOnBackground,
    surface = FireflySurface,
    onSurface = FireflyOnBackground,
    surfaceVariant = FireflySurfaceVariant,
    onSurfaceVariant = FireflyOnSurfaceVariant,
    surfaceContainerLowest = Color(0xFF090D12),
    surfaceContainerLow = Color(0xFF12171E),
    surfaceContainer = FireflySurface,
    surfaceContainerHigh = FireflySurfaceContainerHigh,
    surfaceContainerHighest = Color(0xFF30363D),
    outline = FireflyBorder,
    outlineVariant = Color(0xFF262C34),
    error = FireflyError,
    onError = Color(0xFF2E0706),
    errorContainer = Color(0xFF4C1714),
    onErrorContainer = Color(0xFFFFD8D6)
)

private val FireflyTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun FireflyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = FireflyDarkColorScheme,
        typography = FireflyTypography,
        content = content
    )
}
