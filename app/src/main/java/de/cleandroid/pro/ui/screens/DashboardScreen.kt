package de.cleandroid.pro.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.cleandroid.pro.domain.model.ScanCategory
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.shizuku.ShizukuCapabilities
import de.cleandroid.pro.ui.CleanDroidFormatters
import de.cleandroid.pro.ui.theme.AmberReview
import de.cleandroid.pro.ui.theme.CrimsonBlocked
import de.cleandroid.pro.ui.theme.EmeraldSafe
import de.cleandroid.pro.ui.theme.SkyAccent
import de.cleandroid.pro.ui.theme.SlateSurface
import de.cleandroid.pro.ui.theme.SlateSurfaceHigh
import de.cleandroid.pro.ui.viewmodel.CleanDroidUiState
import de.cleandroid.pro.util.PermissionHelper

private const val THIRTY_DAYS_MILLIS = 30L * 24L * 60L * 60L * 1000L
private val CardBorderColor = Color(0xFF293347)
private val MutedTextColor = Color(0xFF94A3B8)

enum class DashboardReviewShortcut { DUPLICATES, LARGE_FILES, ORPHANED_EMPTY, MESSENGER, QUARANTINE }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    uiState: CleanDroidUiState,
    shizukuState: ShizukuConnectionState,
    shizukuCapabilities: ShizukuCapabilities = ShizukuCapabilities(),
    quarantineCount: Int,
    onStartOneClickDryRun: () -> Unit,
    onStartBulkTrimCaches: () -> Unit,
    onOpenAppsTab: () -> Unit,
    onOpenReviewShortcut: (DashboardReviewShortcut) -> Unit,
    onOpenDiagnosticsTab: () -> Unit,
    onOpenReportDialog: () -> Unit,
    onDismissReport: () -> Unit,
    onCancelActiveOperation: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var permissionRefreshTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionRefreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hasUsageAccess = remember(permissionRefreshTick) {
        PermissionHelper.hasUsageStatsPermission(context)
    }
    val hasAllFilesAccess = remember(permissionRefreshTick) {
        PermissionHelper.hasAllFilesAccess()
    }

    val scan = uiState.scanResult
    val overview = scan?.storageOverview
    val animatedFraction by animateFloatAsState(
        targetValue = overview?.usedFraction ?: 0f,
        animationSpec = tween(durationMillis = 750, easing = FastOutSlowInEasing),
        label = "storageRing"
    )

    val activeDuplicateGroups = remember(scan) {
        scan?.duplicateGroups.orEmpty().mapNotNull { group ->
            val activeFiles = group.files.filter { !it.isExcluded }
            if (activeFiles.size > 1) group.copy(files = activeFiles) else null
        }
    }
    val duplicateSavingsBytes = remember(activeDuplicateGroups) {
        activeDuplicateGroups.sumOf { it.potentialSavingsBytes }
    }

    val largeFiles = remember(scan) {
        scan?.files.orEmpty().filter {
            it.category == ScanCategory.LARGE_FILE && !it.isExcluded && !it.isDirectory
        }
    }
    val largeFilesBytes = remember(largeFiles) { largeFiles.sumOf { it.sizeBytes } }

    val orphanedAndEmptyDirs = remember(scan) {
        scan?.files.orEmpty().filter {
            (it.category == ScanCategory.ORPHANED_DIR || it.category == ScanCategory.EMPTY_DIR) &&
                !it.isExcluded
        }
    }
    val orphanedAndEmptyBytes = remember(orphanedAndEmptyDirs) {
        orphanedAndEmptyDirs.sumOf { it.sizeBytes }
    }

    val messengerGroups = scan?.messengerGroups.orEmpty()
    val messengerFileCount = remember(messengerGroups) {
        messengerGroups.sumOf { group -> group.files.count { !it.isExcluded } }
    }
    val messengerBytes = remember(messengerGroups) {
        messengerGroups.sumOf { it.totalBytes }
    }

    val unusedApps = remember(scan) {
        val referenceMillis = scan?.timestampMillis ?: System.currentTimeMillis()
        scan?.apps.orEmpty().filter { app ->
            !app.isSystemApp &&
                !app.isWorkProfileOrManaged &&
                !app.isProtectedSystemPackage &&
                !app.isExcluded &&
                app.lastUsedMillis != null &&
                app.lastUsedMillis > 0L &&
                (referenceMillis - app.lastUsedMillis) > THIRTY_DAYS_MILLIS
        }
    }
    val unusedAppsBytes = remember(unusedApps) { unusedApps.sumOf { it.totalBytes } }

    val previewFiles = remember(scan) {
        scan?.files.orEmpty().filter { !it.isExcluded }.take(20)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (uiState.isScanning || uiState.isCleaning) {
            item {
                val rawFraction = if (uiState.isCleaning) {
                    uiState.cleaningProgressFraction
                } else {
                    uiState.scanProgress.progressFraction
                }
                val progress = rawFraction.coerceIn(0f, 1f)
                val statusText = if (uiState.isCleaning) {
                    uiState.cleaningStatusText.ifBlank { "Bereinigung läuft…" }
                } else {
                    uiState.scanProgress.phase
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SlateSurface, RoundedCornerShape(14.dp))
                        .border(1.dp, CardBorderColor, RoundedCornerShape(14.dp))
                        .padding(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "${(progress * 100).toInt()} %",
                            style = MaterialTheme.typography.bodySmall,
                            color = SkyAccent,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = SkyAccent,
                        trackColor = SlateSurfaceHigh
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = onCancelActiveOperation) {
                            Text("Abbrechen", color = CrimsonBlocked)
                        }
                    }
                }
            }
        }

        if (scan != null && scan.warnings.isNotEmpty()) {
            item {
                val showUsageButton = !hasUsageAccess || scan.warnings.any {
                    it.contains("USAGE_STATS", ignoreCase = true) ||
                        it.contains("Nutzungszugriff", ignoreCase = true)
                }
                val showStorageButton = !hasAllFilesAccess || scan.warnings.any {
                    it.contains("MANAGE_EXTERNAL_STORAGE", ignoreCase = true) ||
                        it.contains("All-Files", ignoreCase = true)
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(AmberReview.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
                        .border(1.dp, AmberReview.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = AmberReview,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Eingeschränkte Analyse (${scan.warnings.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = AmberReview,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    scan.warnings.forEach { warning ->
                        Text(
                            text = "• $warning",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFDE68A)
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (showUsageButton) {
                            OutlinedButton(
                                onClick = {
                                    PermissionHelper.launchIntentSafely(
                                        context,
                                        PermissionHelper.createUsageAccessIntent()
                                    )
                                }
                            ) {
                                Text("Nutzungszugriff öffnen")
                            }
                        }
                        if (showStorageButton) {
                            OutlinedButton(
                                onClick = {
                                    PermissionHelper.launchIntentSafely(
                                        context,
                                        PermissionHelper.createAllFilesAccessIntent(context)
                                    )
                                }
                            ) {
                                Text("Speicherzugriff öffnen")
                            }
                        }
                        TextButton(onClick = onOpenDiagnosticsTab) {
                            Text("Setup öffnen", color = SkyAccent)
                        }
                    }
                }
            }
        }

        uiState.lastReport?.let { report ->
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SlateSurface, RoundedCornerShape(14.dp))
                        .border(1.dp, EmeraldSafe.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Assessment,
                                contentDescription = null,
                                tint = EmeraldSafe,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Letzter Abschlussbericht",
                                style = MaterialTheme.typography.titleSmall,
                                color = EmeraldSafe,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        IconButton(
                            onClick = onDismissReport,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Bericht schließen",
                                tint = MutedTextColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Text(
                        text = report.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFE2E8F0)
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(onClick = onOpenReportDialog) {
                            Text("Bericht & Details")
                        }
                        TextButton(onClick = onDismissReport) {
                            Text("Schließen", color = MutedTextColor)
                        }
                    }
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurface, RoundedCornerShape(16.dp))
                    .border(1.dp, CardBorderColor, RoundedCornerShape(16.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(188.dp)) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val strokeWidth = 16.dp.toPx()
                        val diameter = size.minDimension - strokeWidth
                        val topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f)
                        drawArc(
                            color = Color(0xFF1F2937),
                            startAngle = 140f,
                            sweepAngle = 260f,
                            useCenter = false,
                            topLeft = topLeft,
                            size = Size(diameter, diameter),
                            style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                        )
                        drawArc(
                            color = SkyAccent,
                            startAngle = 140f,
                            sweepAngle = 260f * animatedFraction,
                            useCenter = false,
                            topLeft = topLeft,
                            size = Size(diameter, diameter),
                            style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "${(animatedFraction * 100).toInt()} %",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = overview?.let {
                                "${CleanDroidFormatters.formatGb(it.usedBytes)} / ${CleanDroidFormatters.formatGb(it.totalBytes)}"
                            } ?: "–",
                            style = MaterialTheme.typography.bodySmall,
                            color = MutedTextColor
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SlateSurfaceHigh, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    StorageMetricColumn(
                        label = "Gesamt",
                        value = overview?.let { CleanDroidFormatters.formatGb(it.totalBytes) } ?: "–"
                    )
                    StorageMetricColumn(
                        label = "Belegt",
                        value = overview?.let { CleanDroidFormatters.formatGb(it.usedBytes) } ?: "–"
                    )
                    StorageMetricColumn(
                        label = "Frei",
                        value = overview?.let { CleanDroidFormatters.formatGb(it.availableBytes) } ?: "–",
                        valueColor = EmeraldSafe
                    )
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    text = "Sicher bereinigbar: ${CleanDroidFormatters.formatBytes(overview?.safeReclaimableBytes ?: 0L)}",
                    style = MaterialTheme.typography.titleMedium,
                    color = EmeraldSafe,
                    fontWeight = FontWeight.SemiBold
                )
                if ((overview?.reviewableBytes ?: 0L) > 0L) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Zur manuellen Prüfung: ${CleanDroidFormatters.formatBytes(overview?.reviewableBytes ?: 0L)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmberReview
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${shizukuLabel(shizukuState, shizukuCapabilities)} · Dry-Run vor jeder Löschung aktiv",
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedTextColor
                )
                Spacer(Modifier.height(16.dp))

                Button(
                    onClick = onStartOneClickDryRun,
                    enabled = !uiState.isScanning &&
                        !uiState.isCleaning &&
                        (overview?.safeReclaimableBytes ?: 0L) > 0L,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldSafe,
                        contentColor = Color(0xFF052E16)
                    )
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CleaningServices,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.size(8.dp))
                    Text("One-Click Sichere Bereinigung (Dry-Run)", fontWeight = FontWeight.SemiBold)
                }

                if (shizukuState == ShizukuConnectionState.CONNECTED_READY) {
                    val totalAppCacheBytes = remember(scan) { scan?.apps?.sumOf { it.cacheBytes } ?: 0L }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onStartBulkTrimCaches,
                        enabled = !uiState.isScanning && !uiState.isCleaning,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            text = if (totalAppCacheBytes > 0L) {
                                "Alle App-Caches trimmen (${CleanDroidFormatters.formatBytes(totalAppCacheBytes)})"
                            } else {
                                "System-Cache-Trim (pm trim-caches)"
                            }
                        )
                    }
                }
            }
        }

        item {
            Text(
                text = "Prüfbereiche (manuelle Kontrolle)",
                style = MaterialTheme.typography.titleSmall,
                color = MutedTextColor
            )
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ReviewShortcutCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.ContentCopy,
                        accent = SkyAccent,
                        title = "Duplikate",
                        primaryMetric = "${activeDuplicateGroups.size} Gruppen",
                        secondaryMetric = "${CleanDroidFormatters.formatBytes(duplicateSavingsBytes)} sparbar",
                        onClick = { onOpenReviewShortcut(DashboardReviewShortcut.DUPLICATES) }
                    )
                    ReviewShortcutCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.AutoMirrored.Outlined.InsertDriveFile,
                        accent = AmberReview,
                        title = "Große Dateien & Ordner",
                        primaryMetric = "${largeFiles.size} Dateien",
                        secondaryMetric = CleanDroidFormatters.formatBytes(largeFilesBytes),
                        onClick = { onOpenReviewShortcut(DashboardReviewShortcut.LARGE_FILES) }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ReviewShortcutCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.FolderOff,
                        accent = AmberReview,
                        title = "Verwaiste & Leere Ordner",
                        primaryMetric = "${orphanedAndEmptyDirs.size} Ordner",
                        secondaryMetric = CleanDroidFormatters.formatBytes(orphanedAndEmptyBytes),
                        onClick = { onOpenReviewShortcut(DashboardReviewShortcut.ORPHANED_EMPTY) }
                    )
                    ReviewShortcutCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.ChatBubbleOutline,
                        accent = SkyAccent,
                        title = "Messenger-Medien",
                        primaryMetric = "$messengerFileCount Dateien",
                        secondaryMetric = CleanDroidFormatters.formatBytes(messengerBytes),
                        onClick = { onOpenReviewShortcut(DashboardReviewShortcut.MESSENGER) }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ReviewShortcutCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.DeleteSweep,
                        accent = EmeraldSafe,
                        title = "Papierkorb / Quarantäne",
                        primaryMetric = "$quarantineCount Elemente",
                        secondaryMetric = "Wiederherstellbar",
                        onClick = { onOpenReviewShortcut(DashboardReviewShortcut.QUARANTINE) }
                    )
                    ReviewShortcutCard(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Outlined.Apps,
                        accent = AmberReview,
                        title = "Lange ungenutzte Apps",
                        primaryMetric = "${unusedApps.size} Apps (>30T)",
                        secondaryMetric = if (!hasUsageAccess) {
                            "Nutzungszugriff offen"
                        } else {
                            CleanDroidFormatters.formatBytes(unusedAppsBytes)
                        },
                        onClick = onOpenAppsTab
                    )
                }
            }
        }

        if (scan != null) {
            item {
                Text(
                    text = "Top-Scan-Dateien Vorschau (${previewFiles.size} von ${scan.files.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MutedTextColor
                )
            }

            if (previewFiles.isEmpty()) {
                item {
                    Text(
                        text = "Keine auffälligen Dateien im aktuellen Scan gefunden.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedTextColor,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SlateSurface, RoundedCornerShape(12.dp))
                            .border(1.dp, CardBorderColor, RoundedCornerShape(12.dp))
                            .padding(14.dp)
                    )
                }
            } else {
                items(previewFiles, key = { it.path }) { file ->
                    val safe = file.eligibleForSafeAutoClean
                    val statusColor = if (safe) EmeraldSafe else AmberReview
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SlateSurface, RoundedCornerShape(12.dp))
                            .border(1.dp, CardBorderColor, RoundedCornerShape(12.dp))
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = file.name,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = file.category.displayName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MutedTextColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Box(
                                    modifier = Modifier
                                        .background(
                                            statusColor.copy(alpha = 0.14f),
                                            RoundedCornerShape(6.dp)
                                        )
                                        .border(
                                            1.dp,
                                            statusColor.copy(alpha = 0.4f),
                                            RoundedCornerShape(6.dp)
                                        )
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = if (safe) "Sicher" else "Manuelle Prüfung",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = statusColor
                                    )
                                }
                            }
                        }
                        Text(
                            text = CleanDroidFormatters.formatBytes(file.sizeBytes),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StorageMetricColumn(
    label: String,
    value: String,
    valueColor: Color = Color(0xFFF1F5F9)
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MutedTextColor
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            color = valueColor
        )
    }
}

@Composable
private fun ReviewShortcutCard(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    accent: Color,
    title: String,
    primaryMetric: String,
    secondaryMetric: String,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(SlateSurface, RoundedCornerShape(14.dp))
            .border(1.dp, CardBorderColor, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = primaryMetric,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFE2E8F0),
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = secondaryMetric,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun shizukuLabel(
    state: ShizukuConnectionState,
    capabilities: ShizukuCapabilities = ShizukuCapabilities()
): String = when (state) {
    ShizukuConnectionState.CONNECTED_READY -> when {
        capabilities.probed && !capabilities.cacheOnlySupported && capabilities.trimCachesSupported ->
            "Shizuku: Verbunden (Android 15+ Modus: pm trim-caches aktiv)"
        capabilities.probed && !capabilities.cacheOnlySupported ->
            "Shizuku: Verbunden (Android 15+ Fallback)"
        else ->
            "Shizuku: Verbunden & bereit"
    }
    ShizukuConnectionState.PERMISSION_REQUIRED -> "Shizuku: Berechtigung offen"
    ShizukuConnectionState.BINDER_NOT_RUNNING -> "Shizuku: Dienst inaktiv (Fallback)"
    ShizukuConnectionState.NOT_INSTALLED -> "Shizuku: Nicht installiert (Fallback)"
    ShizukuConnectionState.UNSUPPORTED_VERSION -> "Shizuku: Version nicht unterstützt"
}
