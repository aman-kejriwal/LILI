package com.example.skydive.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val SkydiveInk = Color(0xFF172942)
val SkydiveBlue = Color(0xFF2459E0)
val SkydiveBlueLight = Color(0xFF126BEB)
val SkydiveBlueDeep = Color(0xFF2E3BC7)
val SkydiveSkyTop = Color(0xFFE0F0FF)
val SkydiveSkyBottom = Color(0xFFFAFCFF)
val SkydiveRedStart = Color(0xFFD92B3B)
val SkydiveRedEnd = Color(0xFFB8142B)

private val SkydiveColorScheme = lightColorScheme(
    primary = SkydiveBlue,
    onPrimary = Color.White,
    secondary = SkydiveBlueLight,
    background = SkydiveSkyBottom,
    onBackground = SkydiveInk,
    surface = Color.White,
    onSurface = SkydiveInk,
    surfaceVariant = Color(0xFFF0F5FC),
    onSurfaceVariant = Color(0xFF4B607A),
    error = Color(0xFFC62828),
)

@Composable
fun SkydiveTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SkydiveColorScheme,
        typography = Typography,
        content = content,
    )
}
