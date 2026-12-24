package com.offlinepdf.app.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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

@Immutable
data class OpenSourceLicenseItem(
    val name: String,
    val credit: String,
    val license: String
)

/**
 * Verified registry of open-source libraries and bundled fonts shipped in OmniPDF's release build.
 */
object OpenSourceLicensesRegistry {
    val entries: List<OpenSourceLicenseItem> = listOf(
        OpenSourceLicenseItem(
            name = "Kotlin & Kotlinx Coroutines",
            credit = "JetBrains",
            license = "Apache 2.0"
        ),
        OpenSourceLicenseItem(
            name = "AndroidX & Jetpack Compose",
            credit = "Google / Android Open Source Project",
            license = "Apache 2.0"
        ),
        OpenSourceLicenseItem(
            name = "Dagger Hilt",
            credit = "Google",
            license = "Apache 2.0"
        ),
        OpenSourceLicenseItem(
            name = "CameraX",
            credit = "Google / Android Open Source Project",
            license = "Apache 2.0"
        ),
        OpenSourceLicenseItem(
            name = "Coil",
            credit = "Coil Contributors",
            license = "Apache 2.0"
        ),
        OpenSourceLicenseItem(
            name = "PDFBox-Android",
            credit = "Tom Roush / Apache PDFBox",
            license = "Apache 2.0"
        ),
        OpenSourceLicenseItem(
            name = "Bouncy Castle",
            credit = "Legion of the Bouncy Castle",
            license = "MIT"
        ),
        OpenSourceLicenseItem(
            name = "Plus Jakarta Sans",
            credit = "Tokotype",
            license = "SIL OFL 1.1"
        ),
        OpenSourceLicenseItem(
            name = "Inter",
            credit = "Rasmus Andersson",
            license = "SIL OFL 1.1"
        ),
        OpenSourceLicenseItem(
            name = "DM Sans",
            credit = "Colophon Foundry",
            license = "SIL OFL 1.1"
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
            Spacer(modifier = Modifier.height(6.dp))

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp)
            ) {
                itemsIndexed(
                    items = items,
                    key = { _, item -> item.name }
                ) { index, item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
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
