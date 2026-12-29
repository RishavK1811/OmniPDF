package com.offlinepdf.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offlinepdf.app.ui.theme.AmoledAccent
import com.offlinepdf.app.ui.theme.AmoledAccentPill
import com.offlinepdf.app.ui.theme.AmoledBackground
import com.offlinepdf.app.ui.theme.AmoledBadgeFill
import com.offlinepdf.app.ui.theme.AmoledSliderInactiveTrack
import com.offlinepdf.app.ui.theme.AmoledTextPrimary
import com.offlinepdf.app.ui.theme.AmoledTextSecondary
import com.offlinepdf.app.ui.theme.PdfAllTheme
import kotlin.math.abs

/**
 * Navigation item descriptor for [AmoledMinimalBottomBar].
 */
@Immutable
data class AmoledNavItem(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

/**
 * Flat zero-card row for Pure AMOLED (`#000000`) screens while staying crisp in Light Mode.
 * No card container, no outline border, and no horizontal divider line.
 */
@Composable
fun AmoledFlatRow(
    icon: ImageVector? = null,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    iconTint: Color? = null,
    titleFontWeight: FontWeight = FontWeight.Medium,
    maxTitleLines: Int = 2,
    maxSubtitleLines: Int = 3,
    onClick: (() -> Unit)? = null
) {
    val palette = PdfAllTheme.colors
    val primaryColor = if (palette.isDark) AmoledTextPrimary else palette.textPrimary
    val secondaryColor = if (palette.isDark) AmoledTextSecondary else palette.textSecondary
    val effectiveIconTint = iconTint ?: if (enabled) primaryColor else secondaryColor.copy(alpha = 0.55f)
    val effectiveTitleColor = if (enabled) primaryColor else secondaryColor.copy(alpha = 0.65f)

    val rowMod = if (onClick != null) {
        modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
    } else {
        modifier.fillMaxWidth()
    }

    Row(
        modifier = rowMod
            .heightIn(min = 48.dp)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when {
            leadingContent != null -> {
                leadingContent()
                Spacer(modifier = Modifier.width(16.dp))
            }
            icon != null -> {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = effectiveIconTint,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(20.dp))
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                fontWeight = titleFontWeight,
                color = effectiveTitleColor,
                maxLines = maxTitleLines,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Normal,
                    color = secondaryColor,
                    maxLines = maxSubtitleLines,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (trailing != null) {
            Spacer(modifier = Modifier.width(12.dp))
            trailing()
        }
    }
}

/**
 * Clean left-aligned section header (`14.sp` SemiBold, `20.dp` horizontal, `24.dp` top / `8.dp` bottom).
 */
@Composable
fun AmoledSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null
) {
    val palette = PdfAllTheme.colors
    val primaryColor = if (palette.isDark) AmoledTextPrimary else palette.textPrimary

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 24.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = primaryColor,
            modifier = Modifier.padding(end = 8.dp)
        )
        if (trailing != null) {
            trailing()
        }
    }
}

/**
 * Borderless inline search bar sitting directly on `#000000` (or light canvas in Light Mode)
 * with a `24.dp` outlined search icon, muted placeholder, live input, and clear (`X`) icon.
 */
@Composable
fun AmoledInlineSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    val primaryColor = if (palette.isDark) AmoledTextPrimary else palette.textPrimary
    val secondaryColor = if (palette.isDark) AmoledTextSecondary else palette.textSecondary
    val accent = if (palette.isDark) AmoledAccent else palette.primaryAction

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = secondaryColor,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(20.dp))
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart
        ) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    fontSize = 16.sp,
                    color = secondaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = primaryColor,
                    fontSize = 16.sp,
                    fontFamily = MaterialTheme.typography.bodyLarge.fontFamily
                ),
                cursorBrush = SolidColor(accent),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (query.isNotEmpty()) {
            IconButton(
                onClick = { onQueryChange("") },
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Clear search",
                    tint = secondaryColor,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/**
 * Flat switch row built on [AmoledFlatRow] using the `#5B6BFF` accent when checked.
 */
@Composable
fun AmoledSwitchRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true
) {
    val palette = PdfAllTheme.colors
    val accent = if (palette.isDark) AmoledAccent else palette.primaryAction
    val uncheckedTrack = if (palette.isDark) AmoledBadgeFill else palette.elevatedSurface
    val uncheckedThumb = if (palette.isDark) AmoledTextSecondary else palette.textSecondary

    AmoledFlatRow(
        icon = icon,
        title = title,
        subtitle = subtitle,
        enabled = enabled,
        modifier = modifier,
        onClick = if (enabled) {
            { onCheckedChange(!checked) }
        } else {
            null
        },
        trailing = {
            Switch(
                checked = checked,
                enabled = enabled,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = accent,
                    checkedBorderColor = Color.Transparent,
                    uncheckedThumbColor = uncheckedThumb,
                    uncheckedTrackColor = uncheckedTrack,
                    uncheckedBorderColor = Color.Transparent,
                    disabledCheckedThumbColor = Color.White.copy(alpha = 0.6f),
                    disabledCheckedTrackColor = accent.copy(alpha = 0.4f),
                    disabledUncheckedThumbColor = uncheckedThumb.copy(alpha = 0.45f),
                    disabledUncheckedTrackColor = uncheckedTrack.copy(alpha = 0.5f),
                    disabledUncheckedBorderColor = Color.Transparent
                )
            )
        }
    )
}

/**
 * Expressive thick stepped slider for discrete numeric settings:
 * - Header row: left outlined icon + title + optional subtitle, right pill badge (`#24242E` fill).
 * - Track: `10.dp` rounded pill track, `#5B6BFF` active fill, `#4A4660` inactive track with subtle
 *   step dots, and a tall vertical rounded bar thumb (`4.dp × 28.dp` in `#5B6BFF`).
 * - Supports both tap-to-seek and smooth drag snapping with haptics and accessibility semantics.
 */
@Composable
fun AmoledSteppedSlider(
    icon: ImageVector,
    title: String,
    value: Int,
    valueRange: IntRange,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    stepSize: Int = 1,
    subtitle: String? = null,
    enabled: Boolean = true,
    contentPadding: androidx.compose.foundation.layout.PaddingValues =
        androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 14.dp),
    valueLabel: (Int) -> String = { it.toString() },
    onValueChangeFinished: (() -> Unit)? = null
) {
    val palette = PdfAllTheme.colors
    val haptic = LocalHapticFeedback.current

    val minVal = valueRange.first
    val maxVal = valueRange.last.coerceAtLeast(minVal + 1)
    val discreteValues = remember(minVal, maxVal, steps, stepSize) {
        if (steps > 0) {
            val count = steps + 2
            (0 until count).map { idx ->
                val frac = idx.toFloat() / (count - 1).toFloat()
                (minVal + frac * (maxVal - minVal)).toInt().coerceIn(minVal, maxVal)
            }.distinct()
        } else {
            val safeStep = stepSize.coerceAtLeast(1)
            buildList {
                var v = minVal
                while (v < maxVal) {
                    add(v)
                    v += safeStep
                }
                add(maxVal)
            }
        }
    }

    val snappedValue = remember(value, discreteValues) {
        discreteValues.minByOrNull { abs(it - value) } ?: minVal
    }
    var lastHapticValue by remember { mutableIntStateOf(snappedValue) }
    val latestOnValueChange = rememberUpdatedState(onValueChange)
    val latestOnFinished = rememberUpdatedState(onValueChangeFinished)
    val latestValues = rememberUpdatedState(discreteValues)

    val primaryColor = if (palette.isDark) AmoledTextPrimary else palette.textPrimary
    val secondaryColor = if (palette.isDark) AmoledTextSecondary else palette.textSecondary
    val accent = if (palette.isDark) AmoledAccent else palette.primaryAction
    val inactiveTrack = if (palette.isDark) AmoledSliderInactiveTrack else palette.hairline
    val badgeFill = if (palette.isDark) AmoledBadgeFill else palette.elevatedSurface
    val badgeTextColor = if (palette.isDark) AmoledTextPrimary else palette.textPrimary
    val haloColor = if (palette.isDark) AmoledBackground else palette.background

    val fraction = ((snappedValue - minVal).toFloat() / (maxVal - minVal).toFloat()).coerceIn(0f, 1f)
    val alphaFactor = if (enabled) 1f else 0.45f

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(contentPadding)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) primaryColor else secondaryColor.copy(alpha = 0.55f),
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(20.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) primaryColor else secondaryColor.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = secondaryColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = badgeFill
            ) {
                Text(
                    text = valueLabel(snappedValue),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = badgeTextColor.copy(alpha = alphaFactor),
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = snappedValue.toFloat(),
                        range = minVal.toFloat()..maxVal.toFloat(),
                        steps = (discreteValues.size - 2).coerceAtLeast(0)
                    )
                    if (enabled) {
                        setProgress { target ->
                            val nearest = discreteValues.minByOrNull { abs(it - target) } ?: return@setProgress false
                            latestOnValueChange.value(nearest)
                            latestOnFinished.value?.invoke()
                            true
                        }
                    }
                }
                .pointerInput(enabled, minVal, maxVal, steps, stepSize) {
                    if (!enabled) return@pointerInput

                    fun emitForX(x: Float) {
                        val thumbPad = 6.dp.toPx()
                        val usableW = (size.width - thumbPad * 2f).coerceAtLeast(1f)
                        val norm = ((x - thumbPad) / usableW).coerceIn(0f, 1f)
                        val raw = minVal + norm * (maxVal - minVal)
                        val nearest = latestValues.value.minByOrNull { abs(it - raw) } ?: minVal
                        if (nearest != lastHapticValue) {
                            lastHapticValue = nearest
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        latestOnValueChange.value(nearest)
                    }

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        emitForX(down.position.x)
                        try {
                            drag(down.id) { change ->
                                change.consume()
                                emitForX(change.position.x)
                            }
                        } finally {
                            latestOnFinished.value?.invoke()
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
            ) {
                val trackH = 10.dp.toPx()
                val trackRadius = CornerRadius(trackH / 2f, trackH / 2f)
                val thumbW = 4.dp.toPx()
                val thumbH = 28.dp.toPx()
                val thumbHaloW = thumbW + 6.dp.toPx()
                val thumbPad = 6.dp.toPx()
                val centerY = size.height / 2f
                val trackTop = centerY - trackH / 2f
                val usableW = (size.width - thumbPad * 2f).coerceAtLeast(1f)
                val thumbX = thumbPad + usableW * fraction

                // Inactive full track pill
                drawRoundRect(
                    color = inactiveTrack.copy(alpha = alphaFactor),
                    topLeft = Offset(0f, trackTop),
                    size = Size(size.width, trackH),
                    cornerRadius = trackRadius
                )

                // Active track fill pill
                val activeWidth = thumbX.coerceIn(0f, size.width)
                if (activeWidth > 0f) {
                    drawRoundRect(
                        color = accent.copy(alpha = alphaFactor),
                        topLeft = Offset(0f, trackTop),
                        size = Size(activeWidth, trackH),
                        cornerRadius = trackRadius
                    )
                }

                // Subtle step dots
                if (discreteValues.size in 2..20) {
                    val dotRadius = 2.dp.toPx()
                    discreteValues.forEach { stepVal ->
                        val stepNorm = ((stepVal - minVal).toFloat() / (maxVal - minVal).toFloat()).coerceIn(0f, 1f)
                        val dotX = thumbPad + usableW * stepNorm
                        if (abs(dotX - thumbX) > thumbHaloW * 0.6f) {
                            val isActiveDot = dotX < thumbX
                            drawCircle(
                                color = if (isActiveDot) {
                                    Color.White.copy(alpha = 0.42f * alphaFactor)
                                } else {
                                    Color.White.copy(alpha = 0.30f * alphaFactor)
                                },
                                radius = dotRadius,
                                center = Offset(dotX, centerY)
                            )
                        }
                    }
                }

                // Subtle cutout around the tall vertical bar thumb
                drawRoundRect(
                    color = haloColor,
                    topLeft = Offset(thumbX - thumbHaloW / 2f, centerY - (thumbH + 2.dp.toPx()) / 2f),
                    size = Size(thumbHaloW, thumbH + 2.dp.toPx()),
                    cornerRadius = CornerRadius(thumbHaloW / 2f, thumbHaloW / 2f)
                )

                // Tall vertical rounded bar thumb (4.dp × 28.dp in #5B6BFF)
                drawRoundRect(
                    color = accent.copy(alpha = alphaFactor),
                    topLeft = Offset(thumbX - thumbW / 2f, centerY - thumbH / 2f),
                    size = Size(thumbW, thumbH),
                    cornerRadius = CornerRadius(thumbW / 2f, thumbW / 2f)
                )
            }
        }
    }
}

/**
 * Pure AMOLED minimal bottom navigation bar with icon-only tabs, `#1C1E33` active pill
 * wrapping `#5B6BFF` filled icon, zero top hairline/elevation in dark mode, and clean
 * `WindowInsets.navigationBars` handling.
 */
@Composable
fun AmoledMinimalBottomBar(
    items: List<AmoledNavItem>,
    selectedRoute: String?,
    onSelect: (AmoledNavItem) -> Unit,
    modifier: Modifier = Modifier,
    centerActionIcon: ImageVector? = null,
    centerActionDescription: String = "",
    onCenterActionClick: (() -> Unit)? = null
) {
    val palette = PdfAllTheme.colors
    val isDark = palette.isDark
    val barBg = if (isDark) AmoledBackground else palette.surface
    val activePillBg = if (isDark) AmoledAccentPill else palette.primarySoft
    val activeTint = if (isDark) AmoledAccent else palette.primaryAction
    val inactiveTint = if (isDark) AmoledTextSecondary else palette.textSecondary
    val centerBg = if (isDark) AmoledAccentPill else palette.primaryAction
    val centerFg = if (isDark) AmoledAccent else palette.onPrimaryAction

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = barBg,
        tonalElevation = 0.dp,
        shadowElevation = if (isDark) 0.dp else 4.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (!isDark) {
                HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .height(64.dp)
                    .padding(horizontal = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                val splitIndex = if (centerActionIcon != null && onCenterActionClick != null && items.size == 2) 1 else -1
                items.forEachIndexed { index, item ->
                    val selected = item.route == selectedRoute
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onSelect(item) }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .width(64.dp)
                                .height(38.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (selected) activePillBg else Color.Transparent),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                contentDescription = item.label,
                                tint = if (selected) activeTint else inactiveTint,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    if (index == splitIndex - 1 && centerActionIcon != null && onCenterActionClick != null) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(centerBg, CircleShape)
                                .bounceClick(onClick = onCenterActionClick),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = centerActionIcon,
                                contentDescription = centerActionDescription,
                                tint = centerFg,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
