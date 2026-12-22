package com.awangbrace.wiznote.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF1D6FE2),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8E6FF),
    onPrimaryContainer = Color(0xFF001C3B),
    secondary = Color(0xFF4F6076),
    background = Color(0xFFF8F9FB),
    surface = Color.White,
    surfaceVariant = Color(0xFFEEF1F6)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF002F65),
    primaryContainer = Color(0xFF0A458E),
    onPrimaryContainer = Color(0xFFD8E6FF),
    secondary = Color(0xFFB7C8E0),
    background = Color(0xFF111317),
    surface = Color(0xFF181B20),
    surfaceVariant = Color(0xFF232830)
)

@Composable
fun WizNoteTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
