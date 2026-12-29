package com.elderly.assistant.core.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Elder-friendly visual design tokens (spec §3.2.1):
 * - Body / subtitle >= 20sp
 * - Function button main title >= 26sp
 * - Page top title >= 30sp
 * - No useful text < 16sp
 * - Min touch target >= 64dp
 * - Spacing >= 12dp
 * - Default click debounce = 600ms
 * - High contrast (>= 7:1), alert red #D32F2F, guide orange/yellow #FF6D00 / #FFD600
 */
object ElderColors {
    val Background = Color(0xFFFAF9F6)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceVariant = Color(0xFFF1F3F5)
    val TextPrimary = Color(0xFF111111)
    val TextSecondary = Color(0xFF333333)
    val Border = Color(0xFFBDBDBD)

    val Primary = Color(0xFF1565C0)
    val OnPrimary = Color(0xFFFFFFFF)
    val PrimaryContainer = Color(0xFFE3F2FD)
    val OnPrimaryContainer = Color(0xFF0D47A1)

    val SafeGreen = Color(0xFF2E7D32)
    val SafeGreenContainer = Color(0xFFE8F5E9)
    val OnSafeGreen = Color(0xFFFFFFFF)

    val AlertRed = Color(0xFFD32F2F)
    val AlertRedContainer = Color(0xFFFFEBEE)
    val OnAlertRed = Color(0xFFFFFFFF)

    val GuideOrange = Color(0xFFFF6D00)
    val GuideYellow = Color(0xFFFFD600)
    val GuideContainer = Color(0xFFFFF3E0)
}

object ElderDimens {
    val MinTouchTarget = 64.dp
    val MinButtonSpacing = 12.dp
    val StandardSpacing = 16.dp
    val LargeSpacing = 24.dp
    val ScreenPadding = 20.dp
    val CardCornerRadius = 18.dp
    val AlertBorderWidth = 4.dp
    const val DEBOUNCE_MILLIS = 600L
}

val ElderTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 36.sp,
        lineHeight = 44.sp,
        fontWeight = FontWeight.Bold,
        color = ElderColors.TextPrimary,
    ),
    headlineLarge = TextStyle(
        fontSize = 32.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold,
        color = ElderColors.TextPrimary,
    ),
    headlineMedium = TextStyle(
        fontSize = 30.sp,
        lineHeight = 38.sp,
        fontWeight = FontWeight.Bold,
        color = ElderColors.TextPrimary,
    ),
    titleLarge = TextStyle(
        fontSize = 28.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold,
        color = ElderColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontSize = 26.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.SemiBold,
        color = ElderColors.TextPrimary,
    ),
    labelLarge = TextStyle(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold,
    ),
    bodyLarge = TextStyle(
        fontSize = 22.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Normal,
        color = ElderColors.TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontSize = 20.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Normal,
        color = ElderColors.TextSecondary,
    ),
    bodySmall = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
        color = ElderColors.TextSecondary,
    ),
    labelMedium = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
    ),
)

private val ElderLightColorScheme = lightColorScheme(
    primary = ElderColors.Primary,
    onPrimary = ElderColors.OnPrimary,
    primaryContainer = ElderColors.PrimaryContainer,
    onPrimaryContainer = ElderColors.OnPrimaryContainer,
    secondary = ElderColors.SafeGreen,
    onSecondary = ElderColors.OnSafeGreen,
    secondaryContainer = ElderColors.SafeGreenContainer,
    tertiary = ElderColors.GuideOrange,
    tertiaryContainer = ElderColors.GuideContainer,
    error = ElderColors.AlertRed,
    onError = ElderColors.OnAlertRed,
    errorContainer = ElderColors.AlertRedContainer,
    background = ElderColors.Background,
    onBackground = ElderColors.TextPrimary,
    surface = ElderColors.Surface,
    onSurface = ElderColors.TextPrimary,
    surfaceVariant = ElderColors.SurfaceVariant,
    onSurfaceVariant = ElderColors.TextSecondary,
    outline = ElderColors.Border,
)

@Composable
fun ElderTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ElderLightColorScheme,
        typography = ElderTypography,
        content = content,
    )
}
