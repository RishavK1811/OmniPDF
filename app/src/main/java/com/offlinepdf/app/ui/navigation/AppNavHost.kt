package com.offlinepdf.app.ui.navigation

import android.net.Uri
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.offlinepdf.app.PendingExternalAction
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.offlinepdf.app.ui.home.FilesScreen
import com.offlinepdf.app.ui.settings.SettingsScreen
import com.offlinepdf.app.ui.theme.MotionSpecs
import com.offlinepdf.app.ui.theme.PdfAllTheme
import com.offlinepdf.app.ui.tools.ToolsScreen
import com.offlinepdf.app.ui.tools.compress.CompressPdfScreen
import com.offlinepdf.app.ui.tools.imagestopdf.ImagesToPdfScreen
import com.offlinepdf.app.ui.tools.merge.MergePdfScreen
import com.offlinepdf.app.ui.tools.organize.OrganizePagesScreen
import com.offlinepdf.app.ui.tools.pdftoimages.PdfToImagesScreen
import com.offlinepdf.app.ui.tools.security.SecurityToolMode
import com.offlinepdf.app.ui.tools.security.SecurityToolScreen
import com.offlinepdf.app.ui.tools.split.SplitPdfScreen
import com.offlinepdf.app.ui.tools.watermark.WatermarkScreen
import com.offlinepdf.app.ui.viewer.PdfViewerScreen
import kotlin.math.roundToInt

object AppRoutes {
    const val FILES = "files"
    const val TOOLS = "tools"
    const val SETTINGS = "settings"

    const val VIEWER_ARG_URI = "uri"
    const val VIEWER_ARG_REDACT = "redact"
    const val VIEWER = "viewer/{$VIEWER_ARG_URI}?$VIEWER_ARG_REDACT={$VIEWER_ARG_REDACT}"
    const val MERGE = "merge"
    const val SPLIT = "split"
    const val ORGANIZE = "organize"
    const val IMAGES_TO_PDF = "images_to_pdf"
    const val PDF_TO_IMAGES = "pdf_to_images"
    const val COMPRESS = "compress"
    const val SECURITY_ARG_MODE = "mode"
    const val SECURITY = "security/{$SECURITY_ARG_MODE}"
    const val WATERMARK = "watermark"

    fun viewerRoute(uri: Uri, startInRedactMode: Boolean = false): String {
        return "viewer/${Uri.encode(uri.toString())}?$VIEWER_ARG_REDACT=$startInRedactMode"
    }

    fun securityRoute(mode: SecurityToolMode): String {
        return "security/${mode.name}"
    }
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
        label = "Files",
        selectedIcon = Icons.Filled.Folder,
        unselectedIcon = Icons.Outlined.FolderOpen
    ),
    BottomTabItem(
        route = AppRoutes.TOOLS,
        label = "Tools",
        selectedIcon = Icons.Filled.Build,
        unselectedIcon = Icons.Outlined.Build
    ),
    BottomTabItem(
        route = AppRoutes.SETTINGS,
        label = "Settings",
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings
    )
)

private val topLevelRoutes = setOf(AppRoutes.FILES, AppRoutes.TOOLS, AppRoutes.SETTINGS)

@Composable
fun AppNavHost(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
    pendingExternalAction: PendingExternalAction? = null,
    isAppLocked: Boolean = false,
    onConsumeExternalAction: (PendingExternalAction) -> Unit = {}
) {
    val palette = PdfAllTheme.colors
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val showBottomBar = currentDestination?.route in topLevelRoutes

    val openPdfInViewer: (Uri) -> Unit = { uri ->
        navController.navigate(AppRoutes.viewerRoute(uri))
    }

    LaunchedEffect(isAppLocked, pendingExternalAction) {
        val action = pendingExternalAction ?: return@LaunchedEffect
        if (isAppLocked) return@LaunchedEffect

        when (action) {
            is PendingExternalAction.OpenPdf -> {
                navController.navigate(AppRoutes.viewerRoute(action.uri))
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

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.background,
        bottomBar = {
            if (showBottomBar) {
                val barContainer = if (palette.isDark) palette.background else palette.surface
                Column {
                    HorizontalDivider(thickness = 0.5.dp, color = palette.hairline)
                    NavigationBar(
                        containerColor = barContainer,
                        tonalElevation = 0.dp,
                        windowInsets = NavigationBarDefaults.windowInsets
                    ) {
                        bottomTabs.forEach { tab ->
                            val selected = currentDestination?.hierarchy?.any {
                                it.route == tab.route
                            } == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                        )
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = palette.pdfRed,
                                    selectedTextColor = palette.pdfRed,
                                    indicatorColor = Color.Transparent,
                                    unselectedIconColor = palette.textSecondary,
                                    unselectedTextColor = palette.textSecondary
                                )
                            )
                        }
                    }
                }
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
                    fadeIn(
                        animationSpec = tween(
                            durationMillis = MotionSpecs.FastDuration,
                            easing = MotionSpecs.CrispEasing
                        )
                    )
                } else {
                    slideIntoContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.Start,
                        animationSpec = tween(
                            durationMillis = MotionSpecs.StandardDuration,
                            easing = MotionSpecs.EmphasizedDecelerate
                        ),
                        initialOffset = { fullWidth -> (fullWidth * 0.12f).roundToInt() }
                    ) + fadeIn(
                        animationSpec = tween(
                            durationMillis = MotionSpecs.StandardDuration,
                            easing = MotionSpecs.EmphasizedDecelerate
                        )
                    )
                }
            },
            exitTransition = {
                val betweenTabs = initialState.destination.route in topLevelRoutes &&
                    targetState.destination.route in topLevelRoutes
                if (betweenTabs) {
                    fadeOut(
                        animationSpec = tween(
                            durationMillis = MotionSpecs.FastDuration,
                            easing = MotionSpecs.CrispEasing
                        )
                    )
                } else {
                    scaleOut(
                        targetScale = 0.97f,
                        animationSpec = tween(
                            durationMillis = MotionSpecs.StandardDuration,
                            easing = MotionSpecs.EmphasizedDecelerate
                        )
                    ) + fadeOut(
                        targetAlpha = 0.55f,
                        animationSpec = tween(
                            durationMillis = MotionSpecs.StandardDuration,
                            easing = MotionSpecs.EmphasizedDecelerate
                        )
                    )
                }
            },
            popEnterTransition = {
                val betweenTabs = initialState.destination.route in topLevelRoutes &&
                    targetState.destination.route in topLevelRoutes
                if (betweenTabs) {
                    fadeIn(
                        animationSpec = tween(
                            durationMillis = MotionSpecs.FastDuration,
                            easing = MotionSpecs.CrispEasing
                        )
                    )
                } else {
                    scaleIn(
                        initialScale = 0.97f,
                        animationSpec = tween(
                            durationMillis = MotionSpecs.StandardDuration,
                            easing = MotionSpecs.EmphasizedDecelerate
                        )
                    ) + fadeIn(
                        initialAlpha = 0.55f,
                        animationSpec = tween(
                            durationMillis = MotionSpecs.StandardDuration,
                            easing = MotionSpecs.EmphasizedDecelerate
                        )
                    )
                }
            },
            popExitTransition = {
                val betweenTabs = initialState.destination.route in topLevelRoutes &&
                    targetState.destination.route in topLevelRoutes
                if (betweenTabs) {
                    fadeOut(
                        animationSpec = tween(
                            durationMillis = MotionSpecs.FastDuration,
                            easing = MotionSpecs.CrispEasing
                        )
                    )
                } else {
                    slideOutOfContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.End,
                        animationSpec = tween(
                            durationMillis = MotionSpecs.StandardDuration,
                            easing = MotionSpecs.EmphasizedDecelerate
                        ),
                        targetOffset = { fullWidth -> (fullWidth * 0.12f).roundToInt() }
                    ) + fadeOut(
                        animationSpec = tween(
                            durationMillis = MotionSpecs.FastDuration,
                            easing = MotionSpecs.CrispEasing
                        )
                    )
                }
            }
        ) {
            composable(route = AppRoutes.FILES) {
                FilesScreen(
                    onOpenPdfViewer = openPdfInViewer,
                    onNavigateToImagesToPdf = { navController.navigate(AppRoutes.IMAGES_TO_PDF) },
                    onNavigateToMerge = { navController.navigate(AppRoutes.MERGE) },
                    bottomBarPadding = scaffoldPadding
                )
            }

            composable(route = AppRoutes.TOOLS) {
                ToolsScreen(
                    onNavigateToImagesToPdf = { navController.navigate(AppRoutes.IMAGES_TO_PDF) },
                    onNavigateToPdfToImages = { navController.navigate(AppRoutes.PDF_TO_IMAGES) },
                    onNavigateToMerge = { navController.navigate(AppRoutes.MERGE) },
                    onNavigateToSplit = { navController.navigate(AppRoutes.SPLIT) },
                    onNavigateToOrganize = { navController.navigate(AppRoutes.ORGANIZE) },
                    onNavigateToCompress = { navController.navigate(AppRoutes.COMPRESS) },
                    onNavigateToWatermark = { navController.navigate(AppRoutes.WATERMARK) },
                    onNavigateToSecurity = { mode ->
                        navController.navigate(AppRoutes.securityRoute(mode))
                    },
                    onOpenPdfForRedaction = { uri ->
                        navController.navigate(AppRoutes.viewerRoute(uri, startInRedactMode = true)) {
                            launchSingleTop = true
                        }
                    },
                    bottomBarPadding = scaffoldPadding
                )
            }

            composable(route = AppRoutes.SETTINGS) {
                SettingsScreen(bottomBarPadding = scaffoldPadding)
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
                    }
                )
            ) {
                PdfViewerScreen(
                    onNavigateBack = { navController.popBackStack() }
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

            composable(route = AppRoutes.PDF_TO_IMAGES) {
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

            composable(route = AppRoutes.WATERMARK) {
                WatermarkScreen(
                    onBack = { navController.popBackStack() },
                    onOpenPdf = openPdfInViewer
                )
            }
        }
    }
}
