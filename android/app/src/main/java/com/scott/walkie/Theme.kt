package com.scott.walkie

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val WalkieBg = Color(0xFF0B0D0C)
val WalkieSurface = Color(0xFF141816)
val WalkieSurfaceHigh = Color(0xFF1C231F)
val WalkieField = Color(0xFF0E1210)
val WalkieBorder = Color(0xFF2A332E)
val WalkieGreen = Color(0xFF19C37D)
val WalkieGreenDark = Color(0xFF0E7A52)
val WalkieRed = Color(0xFFFF4D3D)
val WalkieAmber = Color(0xFFFFB020)
val WalkiePanel = Color(0xFFEDEFEA)
val WalkieInk = Color(0xFF0A0A0A)
val WalkieOffline = Color(0xFF8C8C8C)
val WalkieText = Color(0xFFEFF2ED)
val WalkieMuted = Color(0xFF8C968F)
val WalkieGold = Color(0xFFE3A51A)

@Composable
fun WalkieTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = WalkieGreen,
            onPrimary = Color(0xFF06110C),
            secondary = WalkieAmber,
            background = WalkieBg,
            surface = WalkieSurface,
            onBackground = WalkieText,
            onSurface = WalkieText,
            error = WalkieRed,
        ),
        content = content,
    )
}
