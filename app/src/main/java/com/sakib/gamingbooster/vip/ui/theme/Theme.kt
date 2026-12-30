package com.sakib.gamingbooster.vip.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Modern sleek dark palette: Obsidian + Electric Cyan + Neon Indigo
 * (distinct from the original orange GG theme).
 */
object AppColors {
    val Bg = Color(0xFF0D0F14)
    val Surface = Color(0xFF161A22)
    val Elevated = Color(0xFF1F2530)
    val Border = Color(0x28FFFFFF)
    val Cyan = Color(0xFF00E5FF)
    val CyanDark = Color(0xFF042228)
    val Indigo = Color(0xFF7C4DFF)
    val IndigoSoft = Color(0x337C4DFF)
    val Green = Color(0xFF00E676)
    val Amber = Color(0xFFFFB300)
    val Red = Color(0xFFFF5252)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
}

private val Scheme = darkColorScheme(
    primary = AppColors.Cyan,
    onPrimary = AppColors.CyanDark,
    secondary = AppColors.Indigo,
    onSecondary = Color.White,
    background = AppColors.Bg,
    onBackground = AppColors.TextPrimary,
    surface = AppColors.Surface,
    onSurface = AppColors.TextPrimary,
    surfaceVariant = AppColors.Elevated,
    onSurfaceVariant = AppColors.TextSecondary,
    error = AppColors.Red,
    outline = AppColors.Border
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AppColors.TextPrimary),
    titleLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = AppColors.TextPrimary),
    titleMedium = TextStyle(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = AppColors.TextPrimary),
    bodyMedium = TextStyle(fontSize = 13.sp, color = AppColors.TextSecondary),
    labelLarge = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = AppColors.TextSecondary)
)

@Composable
fun KeymapTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = AppTypography, content = content)
}
