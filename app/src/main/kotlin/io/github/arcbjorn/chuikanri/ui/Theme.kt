package io.github.arcbjorn.chuikanri.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Indigo on quiet paper. Vermilion is kept for incidents, so it still means something when it shows up. */
private val Light = lightColorScheme(
    primary = Color(0xFF1F3A5F), onPrimary = Color.White, primaryContainer = Color(0xFFDCE6F2), onPrimaryContainer = Color(0xFF14283F),
    secondary = Color(0xFF4F6072), onSecondary = Color.White, secondaryContainer = Color(0xFFDFE7EF), onSecondaryContainer = Color(0xFF22303D),
    tertiary = Color(0xFF6A5A2B), onTertiary = Color.White, tertiaryContainer = Color(0xFFF1E6C6), onTertiaryContainer = Color(0xFF3A3010),
    error = Color(0xFFB5371A), onError = Color.White, errorContainer = Color(0xFFFBE0D8), onErrorContainer = Color(0xFF5E1808),
    background = Color(0xFFF7F9FB), onBackground = Color(0xFF17202A), surface = Color(0xFFF7F9FB), onSurface = Color(0xFF17202A),
    surfaceVariant = Color(0xFFE4EAF0), onSurfaceVariant = Color(0xFF4A5764), outline = Color(0xFF75828F), outlineVariant = Color(0xFFD0D8E0),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF1F4F7), surfaceContainer = Color(0xFFEBEFF3),
    surfaceContainerHigh = Color(0xFFE5EAEF), surfaceContainerHighest = Color(0xFFDFE5EB),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFA9C4E6), onPrimary = Color(0xFF10263F), primaryContainer = Color(0xFF2B4767), onPrimaryContainer = Color(0xFFDCE6F2),
    secondary = Color(0xFFB6C5D4), onSecondary = Color(0xFF22303D), secondaryContainer = Color(0xFF364555), onSecondaryContainer = Color(0xFFDFE7EF),
    tertiary = Color(0xFFDCC98F), onTertiary = Color(0xFF3A3010), tertiaryContainer = Color(0xFF514519), onTertiaryContainer = Color(0xFFF1E6C6),
    error = Color(0xFFFFB4A0), onError = Color(0xFF5E1808), errorContainer = Color(0xFF7E2710), onErrorContainer = Color(0xFFFBE0D8),
    background = Color(0xFF101418), onBackground = Color(0xFFE1E7ED), surface = Color(0xFF101418), onSurface = Color(0xFFE1E7ED),
    surfaceVariant = Color(0xFF3F4A55), onSurfaceVariant = Color(0xFFBCC7D2), outline = Color(0xFF8793A0), outlineVariant = Color(0xFF3A4550),
    surfaceContainerLowest = Color(0xFF0B0F12), surfaceContainerLow = Color(0xFF161B20), surfaceContainer = Color(0xFF1B2127),
    surfaceContainerHigh = Color(0xFF242B32), surfaceContainerHighest = Color(0xFF2E363E),
)

@Composable
fun ChuiTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
