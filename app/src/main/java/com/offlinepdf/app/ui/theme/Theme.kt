package com.offlinepdf.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class EditorialPalette(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val elevatedSurface: Color,
    val hairline: Color,
    val primaryAction: Color,
    val onPrimaryAction: Color,
    val pdfRed: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color
)

private val DarkEditorialPalette = EditorialPalette(
    isDark = true,
    background = DarkBackground,
    surface = DarkSurface,
    elevatedSurface = DarkSurfaceVariant,
    hairline = DarkOutline,
    primaryAction = DarkPrimary,
    onPrimaryAction = DarkOnPrimary,
    pdfRed = DarkPdfRed,
    textPrimary = DarkOnBackground,
    textSecondary = DarkOnSurfaceVariant,
    textTertiary = DarkTextTertiary
)

private val LightEditorialPalette = EditorialPalette(
    isDark = false,
    background = LightBackground,
    surface = LightSurface,
    elevatedSurface = LightSurfaceVariant,
    hairline = LightOutline,
    primaryAction = LightPrimary,
    onPrimaryAction = LightOnPrimary,
    pdfRed = LightPdfRed,
    textPrimary = LightOnBackground,
    textSecondary = LightOnSurfaceVariant,
    textTertiary = LightTextTertiary
)

private val LocalEditorialPalette = staticCompositionLocalOf { DarkEditorialPalette }

object PdfAllTheme {
    val colors: EditorialPalette
        @Composable get() = LocalEditorialPalette.current
}

private val DarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkSurfaceVariant,
    onPrimaryContainer = DarkOnBackground,
    secondary = DarkOnSurfaceVariant,
    onSecondary = DarkBackground,
    secondaryContainer = DarkSurfaceVariant,
    onSecondaryContainer = DarkOnBackground,
    background = DarkBackground,
    onBackground = DarkOnBackground,
    surface = DarkSurface,
    onSurface = DarkOnBackground,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceContainerLowest = DarkBackground,
    surfaceContainerLow = DarkSurface,
    surfaceContainer = DarkSurface,
    surfaceContainerHigh = DarkSurfaceVariant,
    surfaceContainerHighest = DarkSurfaceVariant,
    outline = DarkOutline,
    outlineVariant = DarkOutline,
    error = DarkPdfRed,
    onError = Color.White
)

private val LightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightSurfaceVariant,
    onPrimaryContainer = LightOnBackground,
    secondary = LightOnSurfaceVariant,
    onSecondary = LightSurface,
    secondaryContainer = LightSurfaceVariant,
    onSecondaryContainer = LightOnBackground,
    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    onSurface = LightOnBackground,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceContainerLowest = LightBackground,
    surfaceContainerLow = LightSurface,
    surfaceContainer = LightSurface,
    surfaceContainerHigh = LightSurfaceVariant,
    surfaceContainerHighest = LightSurfaceVariant,
    outline = LightOutline,
    outlineVariant = LightOutline,
    error = LightPdfRed,
    onError = Color.White
)

@Composable
fun OfflinePdfTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val editorialPalette = if (darkTheme) DarkEditorialPalette else LightEditorialPalette

    CompositionLocalProvider(LocalEditorialPalette provides editorialPalette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content
        )
    }
}
