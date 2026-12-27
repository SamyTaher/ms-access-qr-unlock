package com.accessqr.unlock.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Slate950 = Color(0xFF0B1120)
val Slate900 = Color(0xFF0F172A)
val Slate800 = Color(0xFF1E293B)
val Slate700 = Color(0xFF334155)
val Slate400 = Color(0xFF94A3B8)
val Slate50 = Color(0xFFF8FAFC)

val Emerald500 = Color(0xFF10B981)
val Emerald400 = Color(0xFF34D399)
val Emerald950 = Color(0xFF052E16)
val Blue500 = Color(0xFF3B82F6)
val Amber500 = Color(0xFFF59E0B)
val Red500 = Color(0xFFEF4444)

private val AppColorScheme = darkColorScheme(
    primary = Emerald500,
    onPrimary = Emerald950,
    secondary = Blue500,
    onSecondary = Color.White,
    background = Slate900,
    onBackground = Slate50,
    surface = Slate800,
    onSurface = Slate50,
    surfaceVariant = Slate700,
    onSurfaceVariant = Slate400,
    error = Red500,
    onError = Color.White
)

@Composable
fun AccessQrTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AppColorScheme,
        content = content
    )
}
