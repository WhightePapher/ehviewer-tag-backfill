package com.whightepapher.ehlocal.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Colors = darkColorScheme(
    primary = Color(0xFF2F6FEB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1E3B6E),
    onPrimaryContainer = Color(0xFFD6E3FF),
    secondary = Color(0xFF8AB4F8),
    onSecondary = Color(0xFF0B1B2E),
    background = Color(0xFF14161A),
    onBackground = Color(0xFFD7DBE0),
    surface = Color(0xFF1B1F26),
    onSurface = Color(0xFFE6E9EE),
    surfaceVariant = Color(0xFF262C36),
    onSurfaceVariant = Color(0xFF9AA4B2),
    error = Color(0xFFFF6B6B),
)

@Composable
fun EhlocalTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}
