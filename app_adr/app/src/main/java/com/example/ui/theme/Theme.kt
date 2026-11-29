package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Chế độ sáng
private val LightColors = lightColorScheme(
  primary = Blue600,
  onPrimary = Color.White,
  primaryContainer = Blue100,
  onPrimaryContainer = Color(0xFF1E3A8A),
  secondary = Teal500,
  onSecondary = Color.White,
  tertiary = Amber400,
  background = Slate50,
  onBackground = Slate900,
  surface = Color.White,
  onSurface = Slate900,
  surfaceVariant = Slate100,
  onSurfaceVariant = Slate500,
  outline = Slate200,
  error = Red500,
  errorContainer = Red100
)

// Chế độ tối
private val DarkColors = darkColorScheme(
  primary = Sky400,
  onPrimary = Slate900,
  primaryContainer = Color(0xFF1E3A8A),
  onPrimaryContainer = Blue100,
  secondary = Teal500,
  onSecondary = Slate900,
  tertiary = Amber400,
  background = Slate900,
  onBackground = Slate100,
  surface = Slate800,
  onSurface = Slate100,
  surfaceVariant = Slate700,
  onSurfaceVariant = Slate400,
  outline = Slate700,
  error = Red500,
  errorContainer = Color(0xFF7F1D1D)
)

/** Theme của app: tự theo chế độ sáng/tối của điện thoại. */
@Composable
fun MyApplicationTheme(
  darkTheme: Boolean = isSystemInDarkTheme(),
  content: @Composable () -> Unit
) {
  MaterialTheme(
    colorScheme = if (darkTheme) DarkColors else LightColors,
    typography = Typography,
    content = content
  )
}
