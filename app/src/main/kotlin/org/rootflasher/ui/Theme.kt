package org.rootflasher.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Navy = Color(0xFF192E4C)
private val Green = Color(0xFF197D41)

private val Light = lightColorScheme(
    primary = Navy,
    secondary = Green,
    background = Color(0xFFF4F6F9),
    surface = Color.White,
)
private val Dark = darkColorScheme(
    primary = Color(0xFF9DB4D6),
    secondary = Color(0xFF7FD6A0),
)

@Composable
fun RootFlasherTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
