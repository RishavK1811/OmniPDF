package com.offlinepdf.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class CategoryTint(
    val container: Color,
    val content: Color
)

@Immutable
data class CategoryTints(
    val sky: CategoryTint,
    val peach: CategoryTint,
    val mint: CategoryTint,
    val lavender: CategoryTint,
    val amber: CategoryTint,
    val indigo: CategoryTint
)

@Immutable
data class EditorialPalette(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val elevatedSurface: Color,
    val hairline: Color,
    val primaryAction: Color,
    val onPrimaryAction: Color,
    val primarySoft: Color,
    val pdfRed: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val categories: CategoryTints
)

private val DarkCategoryTints = CategoryTints(
    sky = CategoryTint(container = DarkSkyBg, content = DarkSkyIcon),
    peach = CategoryTint(container = DarkPeachBg, content = DarkPeachIcon),
    mint = CategoryTint(container = DarkMintBg, content = DarkMintIcon),
    lavender = CategoryTint(container = DarkLavenderBg, content = DarkLavenderIcon),
    amber = CategoryTint(container = DarkAmberBg, content = DarkAmberIcon),
    indigo = CategoryTint(container = DarkIndigoBg, content = DarkIndigoIcon)
)

private val LightCategoryTints = CategoryTints(
    sky = CategoryTint(container = LightSkyBg, content = LightSkyIcon),
    peach = CategoryTint(container = LightPeachBg, content = LightPeachIcon),
    mint = CategoryTint(container = LightMintBg, content = LightMintIcon),
    lavender = CategoryTint(container = LightLavenderBg, content = LightLavenderIcon),
    amber = CategoryTint(container = LightAmberBg, content = LightAmberIcon),
    indigo = CategoryTint(container = LightIndigoBg, content = LightIndigoIcon)
)

private val DarkEditorialPalette = EditorialPalette(
    isDark = true,
    background = DarkBackground,
    surface = DarkSurfaceContainer,
    elevatedSurface = DarkSurfaceContainerHigh,
    hairline = DarkOutlineVariant,
    primaryAction = DarkPrimary,
    onPrimaryAction = DarkOnPrimary,
    primarySoft = DarkPrimaryContainer,
    pdfRed = DarkPdfRed,
    textPrimary = DarkOnBackground,
    textSecondary = DarkOnSurfaceVariant,
    textTertiary = DarkTextTertiary,
    categories = DarkCategoryTints
)

private val LightEditorialPalette = EditorialPalette(
    isDark = false,
    background = LightBackground,
    surface = LightSurface,
    elevatedSurface = LightSurfaceVariant,
    hairline = LightOutline,
    primaryAction = LightPrimary,
    onPrimaryAction = LightOnPrimary,
    primarySoft = LightPrimaryContainer,
    pdfRed = LightPdfRed,
    textPrimary = LightOnBackground,
    textSecondary = LightOnSurfaceVariant,
    textTertiary = LightTextTertiary,
    categories = LightCategoryTints
)

private val LocalEditorialPalette = staticCompositionLocalOf { LightEditorialPalette }

object PdfAllTheme {
    val colors: EditorialPalette
        @Composable get() = LocalEditorialPalette.current

    val categories: CategoryTints
        @Composable get() = LocalEditorialPalette.current.categories
}

private val DarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnBackground,
    secondary = DarkOnSurfaceVariant,
    onSecondary = DarkBackground,
    secondaryContainer = DarkSurfaceContainerHigh,
    onSecondaryContainer = DarkOnBackground,
    background = DarkBackground,
    onBackground = DarkOnBackground,
    surface = DarkSurface,
    onSurface = DarkOnBackground,
    surfaceDim = DarkSurfaceDim,
    surfaceTint = Color.Transparent,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceContainerLowest = DarkBackground,
    surfaceContainerLow = DarkSurfaceContainerLow,
    surfaceContainer = DarkSurfaceContainer,
    surfaceContainerHigh = DarkSurfaceContainerHigh,
    surfaceContainerHighest = DarkSurfaceContainerHighest,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = DarkPdfRed,
    onError = Color.White
)

private val LightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightPrimary,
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
    darkTheme: Boolean = false,
    fontOption: AppFontOption = AppFontOption.PLUS_JAKARTA_SANS,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val editorialPalette = if (darkTheme) DarkEditorialPalette else LightEditorialPalette
    val typography = remember(fontOption) { buildAppTypography(fontOption) }

    CompositionLocalProvider(LocalEditorialPalette provides editorialPalette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = AppShapes,
            content = content
        )
    }
}
