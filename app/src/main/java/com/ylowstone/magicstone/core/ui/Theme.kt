package com.ylowstone.magicstone.core.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object MagicColors {
    val AmoledBlack = Color(0xFF000000)
    val CardDark = Color(0xFF101013)
    val CardElevated = Color(0xFF18181D)
    val BorderSubtle = Color(0xFF27272E)
    val AmberAccent = Color(0xFFF59E0B)
    val AmberSoft = Color(0x33F59E0B)
    val EmeraldOk = Color(0xFF10B981)
    val EmeraldSoft = Color(0x2610B981)
    val DangerRed = Color(0xFFEF4444)
    val DangerSoft = Color(0x26EF4444)
    val SkyInfo = Color(0xFF38BDF8)
    val TextPrimary = Color(0xFFF4F4F5)
    val TextSecondary = Color(0xFF9CA3AF)
    val TextMuted = Color(0xFF6B7280)
}

private val MagicDarkScheme = darkColorScheme(
    primary = MagicColors.AmberAccent,
    onPrimary = Color(0xFF000000),
    secondary = MagicColors.EmeraldOk,
    onSecondary = Color(0xFF000000),
    tertiary = MagicColors.SkyInfo,
    background = MagicColors.AmoledBlack,
    onBackground = MagicColors.TextPrimary,
    surface = MagicColors.CardDark,
    onSurface = MagicColors.TextPrimary,
    surfaceVariant = MagicColors.CardElevated,
    onSurfaceVariant = MagicColors.TextSecondary,
    outline = MagicColors.BorderSubtle,
    error = MagicColors.DangerRed,
    onError = Color(0xFFFFFFFF)
)

@Composable
fun MagicstoneTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MagicDarkScheme,
        content = content
    )
}
