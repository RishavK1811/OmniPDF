package com.offlinepdf.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offlinepdf.app.R
import com.offlinepdf.app.ui.components.InsetDivider
import com.offlinepdf.app.ui.theme.PdfAllTheme

private const val APACHE_2_0_NOTICE = """Apache License, Version 2.0 (January 2004)

Licensed under the Apache License, Version 2.0 (the "License"); you may not use this software except in compliance with the License.

Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied, including without limitation any warranties or conditions of title, non-infringement, merchantability, or fitness for a particular purpose.

Subject to the terms and conditions of the License, each contributor grants a perpetual, worldwide, non-exclusive, no-charge, royalty-free copyright and patent license to reproduce, prepare derivative works of, publicly display, perform, sublicense, and distribute the Work and such derivative works."""

private const val BOUNCY_CASTLE_NOTICE = """Copyright (c) 2000–2024 The Legion of the Bouncy Castle Inc. (MIT-style License)

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."""

private const val SIL_OFL_1_1_NOTICE = """SIL Open Font License, Version 1.1 (26 February 2007)

Permission is hereby granted, free of charge, to any person obtaining a copy of the Font Software, to use, study, copy, merge, embed, modify, redistribute, and sell modified and unmodified copies of the Font Software, subject to the following conditions:

1) Neither the Font Software nor any of its individual components may be sold by itself.
2) Original or modified versions of the Font Software may be bundled, redistributed and/or sold with any software, provided each copy contains the copyright notice and this license.
3) Modified versions may not use Reserved Font Names without explicit written permission.
4) Modified versions must be released under this same license.

THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED."""

@Immutable
data class OpenSourceLicenseItem(
    val name: String,
    val credit: String,
    val license: String,
    val noticeText: String
)

/**
 * Verified registry of open-source libraries and bundled fonts shipped in OmniPDF's release build.
 */
object OpenSourceLicensesRegistry {
    val entries: List<OpenSourceLicenseItem> = listOf(
        OpenSourceLicenseItem(
            name = "Kotlin & Kotlinx Coroutines",
            credit = "JetBrains",
            license = "Apache 2.0",
            noticeText = APACHE_2_0_NOTICE
        ),
        OpenSourceLicenseItem(
            name = "AndroidX & Jetpack Compose",
            credit = "Google / Android Open Source Project",
            license = "Apache 2.0",
            noticeText = APACHE_2_0_NOTICE
        ),
        OpenSourceLicenseItem(
            name = "Dagger Hilt",
            credit = "Google",
            license = "Apache 2.0",
            noticeText = APACHE_2_0_NOTICE
        ),
        OpenSourceLicenseItem(
            name = "CameraX",
            credit = "Google / Android Open Source Project",
            license = "Apache 2.0",
            noticeText = APACHE_2_0_NOTICE
        ),
        OpenSourceLicenseItem(
            name = "Coil",
            credit = "Coil Contributors",
            license = "Apache 2.0",
            noticeText = APACHE_2_0_NOTICE
        ),
        OpenSourceLicenseItem(
            name = "PDFBox-Android",
            credit = "Tom Roush / Apache PDFBox",
            license = "Apache 2.0",
            noticeText = APACHE_2_0_NOTICE
        ),
        OpenSourceLicenseItem(
            name = "Bouncy Castle",
            credit = "Legion of the Bouncy Castle",
            license = "MIT",
            noticeText = BOUNCY_CASTLE_NOTICE
        ),
        OpenSourceLicenseItem(
            name = "Plus Jakarta Sans",
            credit = "Tokotype",
            license = "SIL OFL 1.1",
            noticeText = SIL_OFL_1_1_NOTICE
        ),
        OpenSourceLicenseItem(
            name = "Inter",
            credit = "Rasmus Andersson",
            license = "SIL OFL 1.1",
            noticeText = SIL_OFL_1_1_NOTICE
        ),
        OpenSourceLicenseItem(
            name = "DM Sans",
            credit = "Colophon Foundry",
            license = "SIL OFL 1.1",
            noticeText = SIL_OFL_1_1_NOTICE
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenSourceLicensesSheet(
    onDismiss: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val items = OpenSourceLicensesRegistry.entries
    var expandedItemName by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = palette.surface,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = palette.textTertiary.copy(alpha = 0.5f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            Text(
                text = stringResource(R.string.open_source_licenses),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = palette.textPrimary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )
            Text(
                text = "Tap any entry to view its offline license notice.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
                modifier = Modifier.padding(horizontal = 20.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp)
            ) {
                itemsIndexed(
                    items = items,
                    key = { _, item -> item.name }
                ) { index, item ->
                    val isExpanded = expandedItemName == item.name
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                expandedItemName = if (isExpanded) null else item.name
                            }
                            .padding(vertical = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = item.credit,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = palette.elevatedSurface,
                                border = BorderStroke(
                                    width = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                                )
                            ) {
                                Text(
                                    text = item.license,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Medium
                                    ),
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = if (isExpanded) {
                                    Icons.Outlined.ExpandLess
                                } else {
                                    Icons.Outlined.ExpandMore
                                },
                                contentDescription = if (isExpanded) "Collapse notice" else "Expand notice",
                                tint = palette.textTertiary,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        AnimatedVisibility(
                            visible = isExpanded,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 10.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = palette.elevatedSurface,
                                border = BorderStroke(0.5.dp, palette.hairline)
                            ) {
                                Text(
                                    text = item.noticeText,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 11.5.sp,
                                        lineHeight = 16.sp
                                    ),
                                    color = palette.textSecondary,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }
                    if (index < items.lastIndex) {
                        InsetDivider(startPadding = 0.dp)
                    }
                }

                item(key = "footer") {
                    Text(
                        text = stringResource(R.string.open_source_licenses_footer),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textTertiary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp, bottom = 18.dp)
                    )
                }
            }
        }
    }
}
