package de.cleandroid.pro.ui

import android.Manifest
import android.app.Activity
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import de.cleandroid.pro.ui.components.DryRunReviewDialog
import de.cleandroid.pro.ui.components.ExecutionReportDialog
import de.cleandroid.pro.ui.components.OnboardingDialog
import de.cleandroid.pro.ui.screens.AppsScreen
import de.cleandroid.pro.ui.screens.DashboardReviewShortcut
import de.cleandroid.pro.ui.screens.DashboardScreen
import de.cleandroid.pro.ui.screens.DiagnosticsSettingsScreen
import de.cleandroid.pro.ui.screens.HistoryScreen
import de.cleandroid.pro.ui.screens.ReviewScreen
import de.cleandroid.pro.ui.screens.ReviewSegment
import de.cleandroid.pro.ui.theme.EmeraldSafe
import de.cleandroid.pro.ui.theme.ObsidianCanvas
import de.cleandroid.pro.ui.theme.SkyAccent
import de.cleandroid.pro.ui.theme.SlateSurface
import de.cleandroid.pro.ui.theme.SlateSurfaceHigh
import de.cleandroid.pro.ui.viewmodel.CleanDroidViewModel
import de.cleandroid.pro.util.PermissionHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class CleanDroidTab(
    val route: String,
    val label: String,
    val icon: ImageVector
) {
    DASHBOARD("dashboard", "Übersicht", Icons.Outlined.Storage),
    REVIEW("review", "Prüfen", Icons.AutoMirrored.Outlined.ManageSearch),
    APPS("apps", "Apps", Icons.Outlined.Apps),
    DIAGNOSTICS("diagnostics", "Diagnose", Icons.Outlined.Shield),
    HISTORY("history", "Historie", Icons.Outlined.History)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanDroidAppRoot(viewModel: CleanDroidViewModel) {
    val context = LocalContext.current

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val shizukuState by viewModel.shizukuState.collectAsStateWithLifecycle()
    val shizukuCapabilities by viewModel.shizukuCapabilities.collectAsStateWithLifecycle()
    val accessibilityActive by viewModel.accessibilityServiceConnected.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val totalFreedBytes by viewModel.totalFreedBytes.collectAsStateWithLifecycle()
    val totalRuns by viewModel.totalRuns.collectAsStateWithLifecycle()
    val storageSnapshots by viewModel.storageSnapshots.collectAsStateWithLifecycle()
    val topGrowingApps by viewModel.topGrowingApps.collectAsStateWithLifecycle()
    val quarantineItems by viewModel.quarantineItems.collectAsStateWithLifecycle()
    val exclusions by viewModel.exclusions.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val snackbarHostState = remember { SnackbarHostState() }

    var reviewInitialSegment by rememberSaveable { mutableStateOf(ReviewSegment.DUPLICATES) }
    var showReportDialog by rememberSaveable { mutableStateOf(false) }
    var lastShownPlanId by rememberSaveable { mutableStateOf<String?>(null) }
    var launchedMediaTrashKey by rememberSaveable { mutableStateOf<String?>(null) }
    var autoOpenedFallbackPkg by rememberSaveable { mutableStateOf<String?>(null) }

    val navigateToTab: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.updateNotifications(true)
            viewModel.postStatusMessage("Benachrichtigungsberechtigung erteilt.")
        } else {
            viewModel.updateNotifications(false)
            viewModel.postStatusMessage("Benachrichtigungsberechtigung abgelehnt.")
        }
    }

    val mediaTrashLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onMediaTrashCompleted(result.resultCode == Activity.RESULT_OK)
    }

    LaunchedEffect(uiState.statusMessage) {
        val message = uiState.statusMessage ?: return@LaunchedEffect
        if (message.isNotBlank()) {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = message,
                withDismissAction = true
            )
        }
        viewModel.dismissStatusMessage()
    }

    LaunchedEffect(uiState.lastReport?.planId) {
        val report = uiState.lastReport
        if (report == null) {
            showReportDialog = false
            autoOpenedFallbackPkg = null
        } else if (report.planId != lastShownPlanId) {
            lastShownPlanId = report.planId
            showReportDialog = true
        }
    }

    LaunchedEffect(uiState.pendingAutoLaunchFallbackPackage) {
        val pkg = uiState.pendingAutoLaunchFallbackPackage ?: return@LaunchedEffect
        val launched = PermissionHelper.launchIntentSafely(
            context,
            PermissionHelper.createNativeAppDetailsIntent(pkg)
        )
        if (launched) {
            autoOpenedFallbackPkg = pkg
        } else {
            viewModel.postStatusMessage("Android App-Info für $pkg konnte nicht geöffnet werden.")
        }
        viewModel.consumeAutoLaunchFallbackPackage(pkg)
    }

    LaunchedEffect(uiState.pendingMediaTrashUris) {
        val uris = uiState.pendingMediaTrashUris
        if (uris.isEmpty()) {
            launchedMediaTrashKey = null
            return@LaunchedEffect
        }
        val trashKey = uris.joinToString(separator = "|") { it.toString() }
        if (launchedMediaTrashKey == trashKey) return@LaunchedEffect
        launchedMediaTrashKey = trashKey

        runCatching {
            val pendingIntent = withContext(Dispatchers.IO) {
                MediaStore.createTrashRequest(
                    context.contentResolver,
                    uris,
                    true
                )
            }
            val request = IntentSenderRequest.Builder(pendingIntent.intentSender).build()
            mediaTrashLauncher.launch(request)
        }.onFailure { error ->
            if (error is CancellationException) throw error
            launchedMediaTrashKey = null
            viewModel.onMediaTrashCompleted(false)
            viewModel.postStatusMessage(
                "System-Papierkorb-Anfrage fehlgeschlagen: ${error.message ?: error::class.simpleName}"
            )
        }
    }

    Scaffold(
        containerColor = ObsidianCanvas,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = SlateSurfaceHigh,
                    contentColor = Color(0xFFF1F5F9),
                    actionColor = SkyAccent,
                    dismissActionContentColor = Color(0xFF94A3B8)
                )
            }
        },
        topBar = {
            TopAppBar(
                title = { Text("CleanDroid Pro", fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = ObsidianCanvas,
                    titleContentColor = Color(0xFFF1F5F9)
                ),
                actions = {
                    val scanActionEnabled = !uiState.isScanning && !uiState.isCleaning
                    TextButton(
                        onClick = { viewModel.startFullScan() },
                        enabled = scanActionEnabled
                    ) {
                        Text(
                            text = if (uiState.isScanning) "Scannt…" else "Neu scannen",
                            color = if (scanActionEnabled) SkyAccent else Color(0xFF64748B)
                        )
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = SlateSurface) {
                CleanDroidTab.entries.forEach { tab ->
                    val selected = currentDestination?.hierarchy?.any { it.route == tab.route } == true
                    NavigationBarItem(
                        selected = selected,
                        onClick = { navigateToTab(tab.route) },
                        icon = {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label
                            )
                        },
                        label = {
                            Text(
                                text = tab.label,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = SkyAccent,
                            selectedTextColor = SkyAccent,
                            indicatorColor = SkyAccent.copy(alpha = 0.16f),
                            unselectedIconColor = Color(0xFF94A3B8),
                            unselectedTextColor = Color(0xFF94A3B8)
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = CleanDroidTab.DASHBOARD.route,
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize(),
            enterTransition = { fadeIn(animationSpec = tween(180)) },
            exitTransition = { fadeOut(animationSpec = tween(180)) },
            popEnterTransition = { fadeIn(animationSpec = tween(180)) },
            popExitTransition = { fadeOut(animationSpec = tween(180)) }
        ) {
            composable(CleanDroidTab.DASHBOARD.route) {
                DashboardScreen(
                    uiState = uiState,
                    shizukuState = shizukuState,
                    shizukuCapabilities = shizukuCapabilities,
                    quarantineCount = quarantineItems.size,
                    onStartOneClickDryRun = viewModel::prepareSafeOneClickDryRun,
                    onStartBulkTrimCaches = viewModel::prepareBulkTrimCachesDryRun,
                    onOpenAppsTab = { navigateToTab(CleanDroidTab.APPS.route) },
                    onOpenReviewShortcut = { shortcut ->
                        reviewInitialSegment = shortcut.toReviewSegment()
                        navigateToTab(CleanDroidTab.REVIEW.route)
                    },
                    onOpenDiagnosticsTab = { navigateToTab(CleanDroidTab.DIAGNOSTICS.route) },
                    onOpenReportDialog = { showReportDialog = true },
                    onDismissReport = viewModel::dismissReport,
                    onCancelActiveOperation = viewModel::cancelActiveOperation
                )
            }

            composable(CleanDroidTab.REVIEW.route) {
                ReviewScreen(
                    scanResult = uiState.scanResult,
                    quarantineItems = quarantineItems,
                    trashModeEnabled = settings.trashModeEnabled,
                    initialSegment = reviewInitialSegment,
                    onPrepareManualClean = viewModel::prepareManualFilesDryRun,
                    onExcludePath = { path, label -> viewModel.addExclusion(path, "PATH", label) },
                    onRestoreQuarantine = viewModel::restoreQuarantineItem,
                    onPurgeQuarantine = viewModel::purgeQuarantineItem,
                    onShowMessage = viewModel::postStatusMessage
                )
            }

            composable(CleanDroidTab.APPS.route) {
                AppsScreen(
                    apps = uiState.scanResult?.apps.orEmpty(),
                    shizukuState = shizukuState,
                    shizukuCapabilities = shizukuCapabilities,
                    accessibilityActive = accessibilityActive,
                    onCleanSelectedApps = viewModel::prepareSelectiveAppsDryRun,
                    onStartBulkTrimCaches = viewModel::prepareBulkTrimCachesDryRun,
                    onRefreshAppCaches = viewModel::refreshAppCaches,
                    onExcludePackage = { pkg, name -> viewModel.addExclusion(pkg, "PACKAGE", name) },
                    onRemoveExclusion = viewModel::removeExclusion,
                    onShowMessage = viewModel::postStatusMessage
                )
            }

            composable(CleanDroidTab.DIAGNOSTICS.route) {
                DiagnosticsSettingsScreen(
                    checks = uiState.diagnosticChecks,
                    isRunningDiagnostics = uiState.isRunningDiagnostics,
                    shizukuState = shizukuState,
                    accessibilityActive = accessibilityActive,
                    settings = settings,
                    exclusions = exclusions,
                    onRequestShizuku = viewModel::requestShizukuPermission,
                    onRefreshDiagnostics = viewModel::refreshShizukuState,
                    onScheduleChange = viewModel::updateSchedule,
                    onScheduleCategoriesChange = viewModel::updateScheduleCategories,
                    onNotificationsChange = viewModel::updateNotifications,
                    onLargeFileThresholdChange = viewModel::updateLargeFileThresholdMb,
                    onOldApkDaysChange = viewModel::updateOldApkDaysThreshold,
                    onTempAgeHoursChange = viewModel::updateTempFileMinAgeHours,
                    onExcludeWorkProfileChange = viewModel::updateExcludeWorkProfile,
                    onTrashModeChange = viewModel::updateTrashModeEnabled,
                    onQuarantineRetentionDaysChange = viewModel::updateQuarantineRetentionDays,
                    onAddExclusion = viewModel::addExclusion,
                    onRemoveExclusion = viewModel::removeExclusion,
                    onExportBackupJson = viewModel::exportSettingsJson,
                    onImportBackupJson = viewModel::importSettingsJson,
                    onExportDiagnosticsText = viewModel::buildDiagnosticsReportText,
                    onShowMessage = viewModel::postStatusMessage
                )
            }

            composable(CleanDroidTab.HISTORY.route) {
                HistoryScreen(
                    history = history,
                    totalFreedBytes = totalFreedBytes,
                    totalRuns = totalRuns,
                    storageSnapshots = storageSnapshots,
                    topGrowingApps = topGrowingApps,
                    onClearHistory = viewModel::clearHistory
                )
            }
        }
    }

    uiState.pendingDryRunPlan?.let { plan ->
        DryRunReviewDialog(
            plan = plan,
            isManualPlan = uiState.pendingDryRunIsManual,
            trashModeEnabled = settings.trashModeEnabled,
            shizukuCapabilities = shizukuCapabilities,
            accessibilityActive = accessibilityActive,
            onToggleAction = viewModel::toggleDryRunAction,
            onDismiss = viewModel::dismissDryRun,
            onConfirm = viewModel::confirmAndExecuteDryRun
        )
    }

    val currentReport = uiState.lastReport
    if (showReportDialog && currentReport != null) {
        ExecutionReportDialog(
            report = currentReport,
            apps = uiState.scanResult?.apps.orEmpty(),
            shizukuState = shizukuState,
            shizukuCapabilities = shizukuCapabilities,
            accessibilityActive = accessibilityActive,
            initialOpenedPackage = autoOpenedFallbackPkg,
            onRefreshFallbackCaches = viewModel::refreshAppCaches,
            onTriggerBulkTrimCaches = {
                showReportDialog = false
                autoOpenedFallbackPkg = null
                viewModel.prepareBulkTrimCachesDryRun()
            },
            onStartAccessibilityAutoClean = { pkgs ->
                autoOpenedFallbackPkg = pkgs.firstOrNull()
                viewModel.startAccessibilityCacheQueue(pkgs)
            },
            onBuildCopyReportText = { viewModel.buildExecutionLogCopyText(currentReport) },
            onDismiss = {
                showReportDialog = false
                autoOpenedFallbackPkg = null
            },
            onShowMessage = viewModel::postStatusMessage
        )
    }

    if (!settings.onboardingCompleted) {
        OnboardingDialog(
            shizukuState = shizukuState,
            onRequestNotifications = {
                if (PermissionHelper.hasNotificationPermission(context)) {
                    viewModel.updateNotifications(true)
                    viewModel.postStatusMessage("Benachrichtigungsberechtigung ist bereits erteilt.")
                } else {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
            onRequestShizuku = viewModel::requestShizukuPermission,
            onComplete = viewModel::completeOnboarding
        )
    }

    if (uiState.shizukuRationaleVisible) {
        ShizukuRationaleDialog(
            onConfirm = viewModel::forceRequestShizukuPermission,
            onDismiss = viewModel::dismissShizukuRationale
        )
    }
}

@Composable
private fun ShizukuRationaleDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateSurface,
        title = {
            Text(
                text = "Shizuku-Berechtigung anfordern",
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Text(
                text = "CleanDroid Pro nutzt Shizuku ausschließlich für sichere Cache-Befehle " +
                    "(pm clear --cache-only / pm trim-caches) ohne Root. App-Daten, Arbeitsprofile " +
                    "und geschützte Systempakete bleiben unangetastet. Bei Ablehnung bleibt der " +
                    "native Android-Dialog als Fallback aktiv.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFCBD5E1)
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldSafe,
                    contentColor = Color(0xFF052E16)
                )
            ) {
                Text("Berechtigung anfordern")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Abbrechen", color = Color(0xFF94A3B8))
            }
        }
    )
}

private fun DashboardReviewShortcut.toReviewSegment(): ReviewSegment = when (this) {
    DashboardReviewShortcut.DUPLICATES -> ReviewSegment.DUPLICATES
    DashboardReviewShortcut.LARGE_FILES -> ReviewSegment.LARGE_FILES
    DashboardReviewShortcut.ORPHANED_EMPTY -> ReviewSegment.ORPHANED_EMPTY
    DashboardReviewShortcut.MESSENGER -> ReviewSegment.MESSENGER
    DashboardReviewShortcut.QUARANTINE -> ReviewSegment.QUARANTINE
}
