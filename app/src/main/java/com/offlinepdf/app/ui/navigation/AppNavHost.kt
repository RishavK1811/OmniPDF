package com.offlinepdf.app.ui.navigation

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.BrandingWatermark
import androidx.compose.material.icons.automirrored.outlined.MergeType
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offlinepdf.app.PendingExternalAction
import com.offlinepdf.app.data.repository.FileStorageHelper
import com.offlinepdf.app.data.security.AppShortcutTarget
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.offlinepdf.app.ui.components.InsetDivider
import com.offlinepdf.app.ui.components.InsetGroupedCard
import com.offlinepdf.app.ui.components.LocalAppLockManager
import com.offlinepdf.app.ui.components.bounceClick
import com.offlinepdf.app.ui.components.takePersistableReadPermission
import com.offlinepdf.app.ui.home.FilesScreen
import com.offlinepdf.app.ui.settings.SettingsScreen
import com.offlinepdf.app.ui.theme.CategoryTint
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.OmniMotion
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.theme.rememberOmniMotionPolicy
import com.offlinepdf.app.ui.tools.ToolsScreen
import com.offlinepdf.app.ui.tools.compress.CompressPdfScreen
import com.offlinepdf.app.ui.tools.crop.MarginCropScreen
import com.offlinepdf.app.ui.tools.imagestopdf.ImagesToPdfScreen
import com.offlinepdf.app.ui.tools.merge.MergePdfScreen
import com.offlinepdf.app.ui.tools.metadata.MetadataInspectorScreen
import com.offlinepdf.app.ui.tools.organize.OrganizePagesScreen
import com.offlinepdf.app.ui.tools.pdftoimages.PdfToImagesScreen
import com.offlinepdf.app.ui.tools.scanner.DocumentScannerScreen
import com.offlinepdf.app.ui.tools.security.SecurityToolMode
import com.offlinepdf.app.ui.tools.security.SecurityToolScreen
import com.offlinepdf.app.ui.tools.split.SplitPdfScreen
import com.offlinepdf.app.ui.tools.watermark.WatermarkScreen
import com.offlinepdf.app.ui.tools.wordtopdf.WordToPdfScreen
import com.offlinepdf.app.ui.viewer.PdfViewerScreen
import kotlin.math.roundToInt

object AppRoutes {
    const val FILES = "files"
    const val TOOLS = "tools"
    const val SETTINGS = "settings"

    const val VIEWER_ARG_URI = "uri"
    const val VIEWER_ARG_REDACT = "redact"
    const val VIEWER_ARG_SIGN = "sign"
    const val VIEWER = "viewer/{$VIEWER_ARG_URI}?$VIEWER_ARG_REDACT={$VIEWER_ARG_REDACT}&$VIEWER_ARG_SIGN={$VIEWER_ARG_SIGN}"
    const val MERGE = "merge"
    const val SPLIT = "split"
    const val ORGANIZE = "organize"
    const val IMAGES_TO_PDF = "images_to_pdf"
    const val WORD_TO_PDF = "word_to_pdf"
    const val PDF_TO_IMAGES_ARG_URI = "uri"
    const val PDF_TO_IMAGES = "pdf_to_images?$PDF_TO_IMAGES_ARG_URI={$PDF_TO_IMAGES_ARG_URI}"
    const val COMPRESS = "compress"
    const val SECURITY_ARG_MODE = "mode"
    const val SECURITY = "security/{$SECURITY_ARG_MODE}"
    const val WATERMARK_ARG_URI = "uri"
    const val WATERMARK = "watermark?$WATERMARK_ARG_URI={$WATERMARK_ARG_URI}"
    const val METADATA_ARG_URI = "uri"
    const val METADATA_INSPECTOR = "metadata_inspector?$METADATA_ARG_URI={$METADATA_ARG_URI}"
    const val MARGIN_CROP_ARG_URI = "uri"
    const val MARGIN_CROP = "margin_crop?$MARGIN_CROP_ARG_URI={$MARGIN_CROP_ARG_URI}"
    const val DOCUMENT_SCANNER = "document_scanner"

    fun viewerRoute(
        uri: Uri,
        startInRedactMode: Boolean = false,
        startInSignMode: Boolean = false
    ): String {
        return "viewer/${Uri.encode(uri.toString())}?$VIEWER_ARG_REDACT=$startInRedactMode&$VIEWER_ARG_SIGN=$startInSignMode"
    }

    fun securityRoute(mode: SecurityToolMode): String {
        return "security/${mode.name}"
    }

    fun watermarkRoute(uri: Uri? = null): String {
        return if (uri != null) {
            "watermark?$WATERMARK_ARG_URI=${Uri.encode(uri.toString())}"
        } else {
            "watermark"
        }
    }

    fun metadataInspectorRoute(uri: Uri? = null): String {
        return if (uri != null) {
            "metadata_inspector?$METADATA_ARG_URI=${Uri.encode(uri.toString())}"
        } else {
            "metadata_inspector"
        }
    }

    fun pdfToImagesRoute(uri: Uri? = null): String {
        return if (uri != null) {
            "pdf_to_images?$PDF_TO_IMAGES_ARG_URI=${Uri.encode(uri.toString())}"
        } else {
            "pdf_to_images"
        }
    }

    fun marginCropRoute(uri: Uri? = null): String {
        return if (uri != null) {
            "margin_crop?$MARGIN_CROP_ARG_URI=${Uri.encode(uri.toString())}"
        } else {
            "margin_crop"
        }
    }

    /**
     * Safely decodes a URI passed through Compose Navigation routes.
     * Decodes percent-encoded URIs when they do not yet contain `://` and contain `%3A`,
     * and returns `null` for blank, malformed, or schemeless values.
     */
    fun decodeRouteUri(raw: String?): Uri? {
        if (raw.isNullOrBlank()) return null
        val decoded = if (!raw.contains("://") && raw.contains("%3A", ignoreCase = true)) {
            runCatching { Uri.decode(raw) }.getOrNull() ?: return null
        } else {
            raw
        }
        if (decoded.isBlank()) return null
        val uri = runCatching { Uri.parse(decoded) }.getOrNull() ?: return null
        return uri.takeIf { !it.scheme.isNullOrBlank() }
    }
}

private fun NavHostController.navigateSingleTop(route: String) {
    navigate(route) {
        launchSingleTop = true
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ExternalInboxEntryPoint {
    fun fileStorageHelper(): FileStorageHelper
}

private data class BottomTabItem(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val bottomTabs = listOf(
    BottomTabItem(
        route = AppRoutes.FILES,
        label = "Home",
        selectedIcon = Icons.Filled.Folder,
        unselectedIcon = Icons.Outlined.FolderOpen
    ),
    BottomTabItem(
        route = AppRoutes.TOOLS,
        label = "Tools",
        selectedIcon = Icons.Filled.GridView,
        unselectedIcon = Icons.Outlined.GridView
    )
)

private val topLevelRoutes = setOf(AppRoutes.FILES, AppRoutes.TOOLS)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNavHost(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
    pendingExternalAction: PendingExternalAction? = null,
    isAppLocked: Boolean = false,
    onConsumeExternalAction: (PendingExternalAction) -> Unit = {}
) {
    val context = LocalContext.current
    val appLockManager = LocalAppLockManager.current
    val coroutineScope = rememberCoroutineScope()
    val fileStorageHelper = remember(context) {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            ExternalInboxEntryPoint::class.java
        ).fileStorageHelper()
    }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val showBottomBar = currentDestination?.route in topLevelRoutes
    var showQuickCreateSheet by remember { mutableStateOf(false) }

    val openPdfInViewer: (Uri) -> Unit = { uri ->
        navController.navigateSingleTop(AppRoutes.viewerRoute(uri))
    }

    val openPdfFromBarLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermission(context, uri)
            openPdfInViewer(uri)
        }
    }

    LaunchedEffect(isAppLocked, pendingExternalAction) {
        val action = pendingExternalAction ?: return@LaunchedEffect
        if (isAppLocked) return@LaunchedEffect

        when (action) {
            is PendingExternalAction.OpenPdf -> {
                navController.navigateSingleTop(AppRoutes.viewerRoute(action.uri))
                onConsumeExternalAction(action)
            }

            is PendingExternalAction.ChoosePdfAction -> {
                // Handled via SharedPdfActionBottomSheet below once unlocked.
            }

            is PendingExternalAction.OpenShortcut -> {
                val targetRoute = when (action.target) {
                    AppShortcutTarget.SCAN_DOCUMENT -> AppRoutes.DOCUMENT_SCANNER
                    AppShortcutTarget.KYC_WATERMARK -> AppRoutes.watermarkRoute()
                    AppShortcutTarget.MERGE_PDF -> AppRoutes.MERGE
                }
                navController.navigate(targetRoute) {
                    launchSingleTop = true
                }
                onConsumeExternalAction(action)
            }

            is PendingExternalAction.MergePdfs -> {
                if (navController.currentDestination?.route != AppRoutes.MERGE) {
                    navController.navigate(AppRoutes.MERGE) {
                        launchSingleTop = true
                    }
                }
            }

            is PendingExternalAction.ConvertImages -> {
                if (navController.currentDestination?.route != AppRoutes.IMAGES_TO_PDF) {
                    navController.navigate(AppRoutes.IMAGES_TO_PDF) {
                        launchSingleTop = true
                    }
                }
            }
        }
    }

    val palette = PdfAllTheme.colors
    val motionPolicy = rememberOmniMotionPolicy()
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        bottomBar = {
            if (showBottomBar) {
                val homeTab = bottomTabs[0]
                val toolsTab = bottomTabs[1]
                val isHomeSelected = currentDestination?.hierarchy?.any {
                    it.route == homeTab.route
                } == true
                val isToolsSelected = currentDestination?.hierarchy?.any {
                    it.route == toolsTab.route
                } == true

                OptionABottomBar(
                    homeSelected = isHomeSelected,
                    toolsSelected = isToolsSelected,
                    onHomeClick = {
                        navController.navigate(homeTab.route) {
                            popUpTo(navController.graph.findStartDestination().id) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onToolsClick = {
                        navController.navigate(toolsTab.route) {
                            popUpTo(navController.graph.findStartDestination().id) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onCenterAddClick = { showQuickCreateSheet = true }
                )
            }
        }
    ) { scaffoldPadding ->
        NavHost(
            navController = navController,
            startDestination = AppRoutes.FILES,
            modifier = Modifier.fillMaxSize(),
            enterTransition = {
                val betweenTabs = initialState.destination.route in topLevelRoutes &&
                    targetState.destination.route in topLevelRoutes
                if (betweenTabs) {
                    fadeIn(animationSpec = motionPolicy.calmFadeSpec())
                } else {
                    slideIntoContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.Start,
                        animationSpec = motionPolicy.navGlideIntOffsetSpec(),
                        initialOffset = { fullWidth ->
                            (fullWidth * OmniMotion.NAV_SLIDE_FRACTION).roundToInt()
                        }
                    ) + fadeIn(animationSpec = motionPolicy.navGlideFloatSpec())
                }
            },
            exitTransition = {
                val betweenTabs = initialState.destination.route in topLevelRoutes &&
                    targetState.destination.route in topLevelRoutes
                if (betweenTabs) {
                    fadeOut(animationSpec = motionPolicy.calmFadeSpec())
                } else {
                    slideOutOfContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.Start,
                        animationSpec = motionPolicy.navGlideIntOffsetSpec(),
                        targetOffset = { fullWidth ->
                            (fullWidth * OmniMotion.NAV_SLIDE_FRACTION).roundToInt()
                        }
                    ) + fadeOut(animationSpec = motionPolicy.calmFadeSpec())
                }
            },
            popEnterTransition = {
                val betweenTabs = initialState.destination.route in topLevelRoutes &&
                    targetState.destination.route in topLevelRoutes
                if (betweenTabs) {
                    fadeIn(animationSpec = motionPolicy.calmFadeSpec())
                } else {
                    slideIntoContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.End,
                        animationSpec = motionPolicy.navGlideIntOffsetSpec(),
                        initialOffset = { fullWidth ->
                            (fullWidth * OmniMotion.NAV_SLIDE_FRACTION).roundToInt()
                        }
                    ) + fadeIn(animationSpec = motionPolicy.navGlideFloatSpec())
                }
            },
            popExitTransition = {
                val betweenTabs = initialState.destination.route in topLevelRoutes &&
                    targetState.destination.route in topLevelRoutes
                if (betweenTabs) {
                    fadeOut(animationSpec = motionPolicy.calmFadeSpec())
                } else {
                    slideOutOfContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.End,
                        animationSpec = motionPolicy.navGlideIntOffsetSpec(),
                        targetOffset = { fullWidth ->
                            (fullWidth * OmniMotion.NAV_SLIDE_FRACTION).roundToInt()
                        }
                    ) + fadeOut(animationSpec = motionPolicy.calmFadeSpec())
                }
            }
        ) {
            composable(route = AppRoutes.FILES) {
                FilesScreen(
                    onOpenPdfViewer = openPdfInViewer,
                    onNavigateToSettings = {
                        navController.navigate(AppRoutes.SETTINGS) {
                            launchSingleTop = true
                        }
                    },
                    bottomBarPadding = scaffoldPadding
                )
            }

            composable(route = AppRoutes.TOOLS) {
                ToolsScreen(
                    onNavigateToImagesToPdf = { navController.navigateSingleTop(AppRoutes.IMAGES_TO_PDF) },
                    onNavigateToWordToPdf = { navController.navigateSingleTop(AppRoutes.WORD_TO_PDF) },
                    onNavigateToPdfToImages = { navController.navigateSingleTop(AppRoutes.pdfToImagesRoute()) },
                    onNavigateToMerge = { navController.navigateSingleTop(AppRoutes.MERGE) },
                    onNavigateToSplit = { navController.navigateSingleTop(AppRoutes.SPLIT) },
                    onNavigateToOrganize = { navController.navigateSingleTop(AppRoutes.ORGANIZE) },
                    onNavigateToCompress = { navController.navigateSingleTop(AppRoutes.COMPRESS) },
                    onNavigateToWatermark = { navController.navigateSingleTop(AppRoutes.watermarkRoute()) },
                    onNavigateToSecurity = { mode ->
                        navController.navigateSingleTop(AppRoutes.securityRoute(mode))
                    },
                    onOpenPdfForRedaction = { uri ->
                        navController.navigateSingleTop(AppRoutes.viewerRoute(uri, startInRedactMode = true))
                    },
                    onOpenPdfForSigning = { uri ->
                        navController.navigateSingleTop(AppRoutes.viewerRoute(uri, startInSignMode = true))
                    },
                    onNavigateToMetadataInspector = {
                        navController.navigateSingleTop(AppRoutes.metadataInspectorRoute())
                    },
                    onNavigateToScanner = {
                        navController.navigateSingleTop(AppRoutes.DOCUMENT_SCANNER)
                    },
                    onNavigateToMarginCrop = {
                        navController.navigateSingleTop(AppRoutes.marginCropRoute())
                    },
                    bottomBarPadding = scaffoldPadding
                )
            }

            composable(route = AppRoutes.SETTINGS) {
                SettingsScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            composable(
                route = AppRoutes.VIEWER,
                arguments = listOf(
                    navArgument(AppRoutes.VIEWER_ARG_URI) {
                        type = NavType.StringType
                    },
                    navArgument(AppRoutes.VIEWER_ARG_REDACT) {
                        type = NavType.BoolType
                        defaultValue = false
                    },
                    navArgument(AppRoutes.VIEWER_ARG_SIGN) {
                        type = NavType.BoolType
                        defaultValue = false
                    }
                ),
                enterTransition = {
                    scaleIn(
                        initialScale = OmniMotion.VIEWER_REVEAL_INITIAL_SCALE,
                        animationSpec = motionPolicy.viewerRevealFloatSpec()
                    ) + fadeIn(animationSpec = motionPolicy.viewerRevealFloatSpec())
                },
                exitTransition = {
                    fadeOut(animationSpec = motionPolicy.calmFadeSpec())
                },
                popEnterTransition = {
                    fadeIn(animationSpec = motionPolicy.calmFadeSpec())
                },
                popExitTransition = {
                    scaleOut(
                        targetScale = OmniMotion.VIEWER_REVEAL_INITIAL_SCALE,
                        animationSpec = motionPolicy.viewerRevealFloatSpec()
                    ) + fadeOut(animationSpec = motionPolicy.viewerRevealFloatSpec())
                }
            ) {
                PdfViewerScreen(
                    onNavigateBack = { navController.popBackStack() },
                    onInspectMetadata = { uri ->
                        navController.navigateSingleTop(AppRoutes.metadataInspectorRoute(uri))
                    },
                    onExportAsImages = { uri ->
                        navController.navigateSingleTop(AppRoutes.pdfToImagesRoute(uri))
                    },
                    onAutoCropMargins = { uri ->
                        navController.navigateSingleTop(AppRoutes.marginCropRoute(uri))
                    }
                )
            }

            composable(route = AppRoutes.MERGE) {
                val mergeAction = pendingExternalAction as? PendingExternalAction.MergePdfs
                MergePdfScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPdf = openPdfInViewer,
                    pendingExternalUris = if (!isAppLocked) mergeAction?.uris.orEmpty() else emptyList(),
                    onConsumeExternalUris = {
                        mergeAction?.let(onConsumeExternalAction)
                    }
                )
            }

            composable(route = AppRoutes.SPLIT) {
                SplitPdfScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPdf = openPdfInViewer
                )
            }

            composable(route = AppRoutes.ORGANIZE) {
                OrganizePagesScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPdf = openPdfInViewer
                )
            }

            composable(route = AppRoutes.IMAGES_TO_PDF) {
                val imagesAction = pendingExternalAction as? PendingExternalAction.ConvertImages
                ImagesToPdfScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPdf = openPdfInViewer,
                    pendingExternalUris = if (!isAppLocked) imagesAction?.uris.orEmpty() else emptyList(),
                    onConsumeExternalUris = {
                        imagesAction?.let(onConsumeExternalAction)
                    }
                )
            }

            composable(route = AppRoutes.WORD_TO_PDF) {
                WordToPdfScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPdf = openPdfInViewer
                )
            }

            composable(
                route = AppRoutes.PDF_TO_IMAGES,
                arguments = listOf(
                    navArgument(AppRoutes.PDF_TO_IMAGES_ARG_URI) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    }
                )
            ) {
                PdfToImagesScreen(
                    onBack = { navController.popBackStack() }
                )
            }

            composable(route = AppRoutes.COMPRESS) {
                CompressPdfScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPdf = openPdfInViewer
                )
            }

            composable(
                route = AppRoutes.SECURITY,
                arguments = listOf(
                    navArgument(AppRoutes.SECURITY_ARG_MODE) {
                        type = NavType.StringType
                    }
                )
            ) {
                SecurityToolScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPdf = openPdfInViewer
                )
            }

            composable(
                route = AppRoutes.WATERMARK,
                arguments = listOf(
                    navArgument(AppRoutes.WATERMARK_ARG_URI) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    }
                )
            ) {
                WatermarkScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPdf = openPdfInViewer
                )
            }

            composable(
                route = AppRoutes.METADATA_INSPECTOR,
                arguments = listOf(
                    navArgument(AppRoutes.METADATA_ARG_URI) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    }
                )
            ) {
                MetadataInspectorScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPdf = openPdfInViewer
                )
            }

            composable(
                route = AppRoutes.MARGIN_CROP,
                arguments = listOf(
                    navArgument(AppRoutes.MARGIN_CROP_ARG_URI) {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    }
                )
            ) {
                MarginCropScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPdf = openPdfInViewer
                )
            }

            composable(route = AppRoutes.DOCUMENT_SCANNER) {
                DocumentScannerScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPdf = openPdfInViewer
                )
            }
        }
    }

    if (showQuickCreateSheet) {
        QuickCreateBottomSheet(
            onDismiss = { showQuickCreateSheet = false },
            onOpenPdf = {
                showQuickCreateSheet = false
                appLockManager?.suppressNextLockOnce()
                openPdfFromBarLauncher.launch(arrayOf("application/pdf"))
            },
            onScanDocument = {
                showQuickCreateSheet = false
                navController.navigate(AppRoutes.DOCUMENT_SCANNER) {
                    launchSingleTop = true
                }
            },
            onImagesToPdf = {
                showQuickCreateSheet = false
                navController.navigate(AppRoutes.IMAGES_TO_PDF) {
                    launchSingleTop = true
                }
            },
            onMergePdfs = {
                showQuickCreateSheet = false
                navController.navigate(AppRoutes.MERGE) {
                    launchSingleTop = true
                }
            }
        )
    }

    val sharedPdfAction = if (!isAppLocked) {
        pendingExternalAction as? PendingExternalAction.ChoosePdfAction
    } else {
        null
    }
    if (sharedPdfAction != null) {
        SharedPdfActionBottomSheet(
            pdfUri = sharedPdfAction.uri,
            onDismiss = {
                val uriToRelease = sharedPdfAction.uri
                onConsumeExternalAction(sharedPdfAction)
                coroutineScope.launch(Dispatchers.IO + NonCancellable) {
                    fileStorageHelper.releaseExternalInboxUri(uriToRelease)
                }
            },
            onViewPdf = {
                onConsumeExternalAction(sharedPdfAction)
                navController.navigateSingleTop(AppRoutes.viewerRoute(sharedPdfAction.uri))
            },
            onWatermarkPdf = {
                onConsumeExternalAction(sharedPdfAction)
                navController.navigateSingleTop(AppRoutes.watermarkRoute(sharedPdfAction.uri))
            },
            onRedactPdf = {
                onConsumeExternalAction(sharedPdfAction)
                navController.navigateSingleTop(
                    AppRoutes.viewerRoute(sharedPdfAction.uri, startInRedactMode = true)
                )
            }
        )
    }
}

@Composable
private fun OptionABottomBar(
    homeSelected: Boolean,
    toolsSelected: Boolean,
    onHomeClick: () -> Unit,
    onToolsClick: () -> Unit,
    onCenterAddClick: () -> Unit
) {
    val palette = PdfAllTheme.colors
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp),
            color = palette.surface,
            tonalElevation = 0.dp,
            shadowElevation = if (palette.isDark) 0.dp else 6.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .height(64.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    OptionABottomTab(
                        label = "Home",
                        selected = homeSelected,
                        selectedIcon = Icons.Filled.Folder,
                        unselectedIcon = Icons.Outlined.FolderOpen,
                        onClick = onHomeClick,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(84.dp))
                    OptionABottomTab(
                        label = "Tools",
                        selected = toolsSelected,
                        selectedIcon = Icons.Filled.GridView,
                        unselectedIcon = Icons.Outlined.GridView,
                        onClick = onToolsClick,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .size(56.dp)
                .shadow(
                    elevation = if (palette.isDark) 8.dp else 12.dp,
                    shape = CircleShape,
                    ambientColor = palette.primaryAction.copy(alpha = 0.45f),
                    spotColor = palette.primaryAction.copy(alpha = 0.55f)
                )
                .clip(CircleShape)
                .background(palette.primaryAction, CircleShape)
                .bounceClick(onClick = onCenterAddClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = "Quick create or open PDF",
                tint = palette.onPrimaryAction,
                modifier = Modifier.size(28.dp)
            )
        }
    }
}

@Composable
private fun OptionABottomTab(
    label: String,
    selected: Boolean,
    selectedIcon: ImageVector,
    unselectedIcon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = PdfAllTheme.colors
    val tint = if (selected) palette.primaryAction else palette.textSecondary
    Column(
        modifier = modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = if (selected) selectedIcon else unselectedIcon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = tint,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickCreateBottomSheet(
    onDismiss: () -> Unit,
    onOpenPdf: () -> Unit,
    onScanDocument: () -> Unit,
    onImagesToPdf: () -> Unit,
    onMergePdfs: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val categories = PdfAllTheme.categories
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = palette.surface,
        contentColor = palette.textPrimary,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = palette.textTertiary.copy(alpha = 0.45f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Quick Create",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = palette.textPrimary
            )
            InsetGroupedCard(cornerRadius = 18.dp) {
                QuickCreateActionRow(
                    title = "Open PDF",
                    subtitle = "Browse and read a PDF on your device",
                    icon = Icons.Outlined.FolderOpen,
                    tint = CategoryTint(palette.primarySoft, palette.primaryAction),
                    onClick = onOpenPdf
                )
                InsetDivider(startPadding = 68.dp)
                QuickCreateActionRow(
                    title = "Scan Document",
                    subtitle = "Camera scanner with perspective crop & filters",
                    icon = Icons.Outlined.DocumentScanner,
                    tint = categories.sky,
                    onClick = onScanDocument
                )
                InsetDivider(startPadding = 68.dp)
                QuickCreateActionRow(
                    title = "Images to PDF",
                    subtitle = "Convert photos into a clean PDF file",
                    icon = Icons.Outlined.Image,
                    tint = categories.indigo,
                    onClick = onImagesToPdf
                )
                InsetDivider(startPadding = 68.dp)
                QuickCreateActionRow(
                    title = "Merge PDFs",
                    subtitle = "Combine multiple documents in order",
                    icon = Icons.AutoMirrored.Outlined.MergeType,
                    tint = categories.peach,
                    onClick = onMergePdfs
                )
            }
        }
    }
}

@Composable
private fun QuickCreateActionRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    tint: CategoryTint,
    onClick: () -> Unit
) {
    val palette = PdfAllTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = RoundedCornerShape(12.dp),
            color = tint.container
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint.content,
                modifier = Modifier.padding(9.dp)
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = palette.textPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SharedPdfActionBottomSheet(
    pdfUri: Uri,
    onDismiss: () -> Unit,
    onViewPdf: () -> Unit,
    onWatermarkPdf: () -> Unit,
    onRedactPdf: () -> Unit
) {
    val palette = PdfAllTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val displayName = pdfUri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "shared.pdf"

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
        contentColor = palette.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "Open Shared PDF with OmniPDF",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = palette.textPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = displayName,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(16.dp))

            SharedPdfActionRow(
                title = "View PDF",
                subtitle = "Read, search, annotate, or sign offline",
                icon = Icons.Outlined.Description,
                onClick = onViewPdf
            )
            HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
            SharedPdfActionRow(
                title = "KYC Watermark",
                subtitle = "Stamp date & purpose across pages",
                icon = Icons.AutoMirrored.Outlined.BrandingWatermark,
                onClick = onWatermarkPdf
            )
            HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
            SharedPdfActionRow(
                title = "Redact PDF",
                subtitle = "Black out & permanently flatten sensitive info",
                icon = Icons.Outlined.VisibilityOff,
                onClick = onRedactPdf
            )
        }
    }
}

@Composable
private fun SharedPdfActionRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit
) {
    val palette = PdfAllTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = RoundedCornerShape(12.dp),
            color = palette.primarySoft
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.primaryAction,
                modifier = Modifier.padding(9.dp)
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = palette.textPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary
            )
        }
    }
}
