package com.halidelab.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val DarkroomColorScheme = darkColorScheme(
  primary = SafelightAmber,
  onPrimary = ObsidianBg,
  secondary = HalationCrimson,
  onSecondary = SilverCream,
  tertiary = CyanShadow,
  onTertiary = ObsidianBg,
  background = ObsidianBg,
  onBackground = SilverCream,
  surface = DarkroomSurface,
  onSurface = SilverCream,
  surfaceVariant = DarkroomElevated,
  onSurfaceVariant = FilmMist,
  outline = DarkroomBorder,
  error = HalationCrimson,
  onError = SilverCream,
)

@Composable
fun HalideLabTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = DarkroomColorScheme,
    typography = HalideTypography,
    content = content,
  )
}
