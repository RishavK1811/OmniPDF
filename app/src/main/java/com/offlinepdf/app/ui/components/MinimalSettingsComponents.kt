package com.offlinepdf.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight

/**
 * Thin compatibility wrappers delegating to [AmoledFlatRow], [AmoledSectionHeader],
 * and [AmoledSwitchRow] so all Settings screens share a single flat design system.
 */
@Composable
fun MinimalSettingsItem(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    iconTint: Color? = null,
    titleFontWeight: FontWeight = FontWeight.Medium,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null
) = AmoledFlatRow(
    icon = icon,
    title = title,
    modifier = modifier,
    subtitle = subtitle,
    enabled = enabled,
    iconTint = iconTint,
    titleFontWeight = titleFontWeight,
    trailing = trailing,
    onClick = onClick
)

@Composable
fun MinimalSettingsSectionHeader(
    text: String,
    modifier: Modifier = Modifier
) = AmoledSectionHeader(title = text, modifier = modifier)

@Composable
fun MinimalSettingsSwitchItem(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true
) = AmoledSwitchRow(
    icon = icon,
    title = title,
    checked = checked,
    onCheckedChange = onCheckedChange,
    modifier = modifier,
    subtitle = subtitle,
    enabled = enabled
)
