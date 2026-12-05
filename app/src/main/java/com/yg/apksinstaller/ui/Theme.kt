package com.yg.apksinstaller.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF1F6FEB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7E5FF),
    onPrimaryContainer = Color(0xFF08203F),
    secondary = Color(0xFF4A5C7A),
    surface = Color(0xFFFBFBFE),
    background = Color(0xFFF6F7FB),
)

@Composable
fun ApksInstallerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = LightColors, content = content)
}