package de.cleandroid.pro.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.cleandroid.pro.data.local.CleaningHistoryEntity
import de.cleandroid.pro.domain.model.AppStorageInfo
import de.cleandroid.pro.domain.model.CleaningMethod
import de.cleandroid.pro.domain.model.DiagnosticCheck
import de.cleandroid.pro.domain.model.DryRunPlan
import de.cleandroid.pro.domain.model.ScheduleFrequency
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.ui.theme.AmberReview
import de.cleandroid.pro.ui.theme.CrimsonBlocked
import de.cleandroid.pro.ui.theme.EmeraldSafe
import de.cleandroid.pro.ui.theme.ObsidianCanvas
import de.cleandroid.pro.ui.theme.SkyAccent
import de.cleandroid.pro.ui.theme.SlateSurface
import de.cleandroid.pro.ui.viewmodel.CleanDroidUiState
import de.cleandroid.pro.ui.viewmodel.CleanDroidViewModel
import de.cleandroid.pro.util.PermissionHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanDroidAppRoot(viewModel: CleanDroidViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val shizukuState by viewModel.shizukuState.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val totalFreed by viewModel.totalFreedBytes.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) }

    Scaffold(
        containerColor = ObsidianCanvas,
        topBar = {
            TopAppBar(
                title = { Text("CleanDroid Pro", fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = ObsidianCanvas,
                    titleContentColor = Color(0xFFF1F5F9)
                ),
                actions = {
                    TextButton(onClick = { viewModel.startFullScan() }, enabled = !uiState.isScanning) {
                        Text(if (uiState.isScanning) "Scannt…" else "Neu scannen", color = SkyAccent)
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = SlateSurface) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Outlined.Storage, contentDescription = "Übersicht") },
                    label = { Text("Übersicht") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Outlined.Apps, contentDescription = "Apps") },
                    label = { Text("Apps") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Outlined.Shield, contentDescription = "Diagnose") },
                    label = { Text("Diagnose") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Outlined.History, contentDescription = "Historie") },
                    label = { Text("Historie") }
                )
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
            when (selectedTab) {
                0 -> DashboardTab(
                    uiState = uiState,
                    shizukuState = shizukuState,
                    onStartDryRun = { viewModel.prepareSafeOneClickDryRun() }
                )
                1 -> AppsTab(
                    apps = uiState.scanResult?.apps.orEmpty(),
                    onExcludePackage = { pkg, name -> viewModel.addExclusion(pkg, "PACKAGE", name) }
                )
                2 -> DiagnosticsAndSetupTab(
                    checks = uiState.diagnosticChecks,
                    shizukuState = shizukuState,
                    scheduleFrequency = settings.scheduleFrequency,
                    notificationsEnabled = settings.notificationsEnabled,
                    onRequestShizuku = { viewModel.requestShizukuPermission() },
                    onRefreshDiagnostics = { viewModel.refreshShizukuState() },
                    onScheduleChange = { viewModel.updateSchedule(it) },
                    onNotificationsChange = { viewModel.updateNotifications(it) }
                )
                3 -> HistoryTab(history = history, totalFreedBytes = totalFreed)
            }
        }
    }

    uiState.pendingDryRunPlan?.let { plan ->
        DryRunReviewDialog(
            plan = plan,
            onDismiss = { viewModel.dismissDryRun() },
            onConfirm = { viewModel.confirmAndExecuteDryRun() }
        )
    }
}

@Composable
private fun DashboardTab(
    uiState: CleanDroidUiState,
    shizukuState: ShizukuConnectionState,
    onStartDryRun: () -> Unit
) {
    val overview = uiState.scanResult?.storageOverview
    val animatedFraction by animateFloatAsState(
        targetValue = overview?.usedFraction ?: 0f,
        animationSpec = tween(durationMillis = 750, easing = FastOutSlowInEasing),
        label = "storageRing"
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (uiState.isScanning || uiState.isCleaning) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SlateSurface, RoundedCornerShape(14.dp))
                        .border(1.dp, Color(0xFF293347), RoundedCornerShape(14.dp))
                        .padding(16.dp)
                ) {
                    Text(
                        text = if (uiState.isCleaning) uiState.cleaningStatusText else uiState.scanProgress.phase,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { if (uiState.isCleaning) 0.65f else uiState.scanProgress.progressFraction },
                        modifier = Modifier.fillMaxWidth(),
                        color = SkyAccent,
                        trackColor = Color(0xFF1B2230)
                    )
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurface, RoundedCornerShape(16.dp))
                    .border(1.dp, Color(0xFF293347), RoundedCornerShape(16.dp))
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
                            text = overview?.let { "${formatGb(it.usedBytes)} / ${formatGb(it.totalBytes)}" } ?: "–",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8)
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    text = "Sicher bereinigbar: ${formatBytes(overview?.safeReclaimableBytes ?: 0L)}",
                    style = MaterialTheme.typography.titleMedium,
                    color = EmeraldSafe,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Shizuku: ${shizukuState.name} · Dry-Run vor jeder Löschung aktiv",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF94A3B8)
                )
                Spacer(Modifier.height(16.dp))

                Button(
                    onClick = onStartDryRun,
                    enabled = !uiState.isScanning && !uiState.isCleaning && (overview?.safeReclaimableBytes ?: 0L) > 0L,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldSafe, contentColor = Color(0xFF052E16))
                ) {
                    Icon(Icons.Outlined.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("One-Click Sichere Bereinigung (Dry-Run)", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        uiState.scanResult?.let { scan ->
            item {
                Text(
                    "Scan-Ergebnisse (${scan.files.size} Dateien, ${scan.duplicateGroups.size} Duplikatgruppen)",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color(0xFF94A3B8)
                )
            }
            items(scan.files.take(25)) { file ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SlateSurface, RoundedCornerShape(12.dp))
                        .border(1.dp, Color(0xFF293347), RoundedCornerShape(12.dp))
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(file.name, fontWeight = FontWeight.Medium, maxLines = 1)
                        Text(
                            "${file.category.displayName} · ${if (file.eligibleForSafeAutoClean) "Sicher" else "Nur manuelle Prüfung"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (file.eligibleForSafeAutoClean) EmeraldSafe else AmberReview
                        )
                    }
                    Text(
                        formatBytes(file.sizeBytes),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun AppsTab(
    apps: List<AppStorageInfo>,
    onExcludePackage: (String, String) -> Unit
) {
    val context = LocalContext.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(apps.take(60)) { app ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurface, RoundedCornerShape(12.dp))
                    .border(1.dp, Color(0xFF293347), RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(app.appName, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${app.packageName}${if (app.isWorkProfileOrManaged) " · Arbeitsprofil geschützt" else ""}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    Text(
                        formatBytes(app.totalBytes),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Cache: ${formatBytes(app.cacheBytes)} · Daten: ${formatBytes(app.dataBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = SkyAccent,
                        fontFamily = FontFamily.Monospace
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            context.startActivity(PermissionHelper.createNativeAppDetailsIntent(app.packageName))
                        }) {
                            Text("Android-Dialog")
                        }
                        if (!app.isExcluded && !app.isWorkProfileOrManaged) {
                            TextButton(onClick = { onExcludePackage(app.packageName, app.appName) }) {
                                Text("Ausschließen", color = AmberReview)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsAndSetupTab(
    checks: List<DiagnosticCheck>,
    shizukuState: ShizukuConnectionState,
    scheduleFrequency: ScheduleFrequency,
    notificationsEnabled: Boolean,
    onRequestShizuku: () -> Unit,
    onRefreshDiagnostics: () -> Unit,
    onScheduleChange: (ScheduleFrequency) -> Unit,
    onNotificationsChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurface, RoundedCornerShape(14.dp))
                    .border(1.dp, Color(0xFF293347), RoundedCornerShape(14.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Einrichtungsassistent & Berechtigungen", fontWeight = FontWeight.SemiBold)
                OutlinedButton(
                    onClick = { context.startActivity(PermissionHelper.createUsageAccessIntent()) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("1. Nutzungszugriff (StorageStatsManager) öffnen") }
                OutlinedButton(
                    onClick = { context.startActivity(PermissionHelper.createAllFilesAccessIntent(context)) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("2. Speicherzugriff (MANAGE_EXTERNAL_STORAGE) öffnen") }
                Button(
                    onClick = onRequestShizuku,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = shizukuState == ShizukuConnectionState.PERMISSION_REQUIRED
                ) { Text("3. Shizuku-Berechtigung anfordern (${shizukuState.name})") }
                OutlinedButton(
                    onClick = { context.startActivity(PermissionHelper.createNativeStorageManagerIntent()) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Nativen Android-Speichermanager (Fallback) öffnen") }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurface, RoundedCornerShape(14.dp))
                    .border(1.dp, Color(0xFF293347), RoundedCornerShape(14.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Automatische Bereinigung (WorkManager)", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScheduleFrequency.entries.forEach { freq ->
                        OutlinedButton(onClick = { onScheduleChange(freq) }) {
                            Text(
                                text = freq.name,
                                color = if (scheduleFrequency == freq) EmeraldSafe else Color(0xFF94A3B8)
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Benachrichtigung nach Bereinigung")
                    Switch(checked = notificationsEnabled, onCheckedChange = onNotificationsChange)
                }
            }
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Diagnosemodus", fontWeight = FontWeight.SemiBold)
                TextButton(onClick = onRefreshDiagnostics) { Text("Erneut prüfen", color = SkyAccent) }
            }
        }

        items(checks) { check ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurface, RoundedCornerShape(12.dp))
                    .border(1.dp, Color(0xFF293347), RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Text(
                    text = "${if (check.passed) "OK" else "PRÜFEN"} · ${check.title}",
                    color = if (check.passed) EmeraldSafe else AmberReview,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(check.detail, style = MaterialTheme.typography.bodySmall, color = Color(0xFFCBD5E1))
                check.recommendation?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = SkyAccent)
                }
            }
        }
    }
}

@Composable
private fun HistoryTab(history: List<CleaningHistoryEntity>, totalFreedBytes: Long) {
    val formatter = remember { SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurface, RoundedCornerShape(14.dp))
                    .border(1.dp, Color(0xFF293347), RoundedCornerShape(14.dp))
                    .padding(16.dp)
            ) {
                Text("Real freigegebener Speicher (Gesamt)", color = Color(0xFF94A3B8), style = MaterialTheme.typography.bodySmall)
                Text(
                    formatBytes(totalFreedBytes),
                    style = MaterialTheme.typography.headlineMedium,
                    color = EmeraldSafe,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
        items(history) { item ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurface, RoundedCornerShape(12.dp))
                    .border(1.dp, Color(0xFF293347), RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatter.format(Date(item.timestampMillis)), fontFamily = FontFamily.Monospace)
                    Text(formatBytes(item.measuredFreedBytes), color = EmeraldSafe, fontFamily = FontFamily.Monospace)
                }
                Spacer(Modifier.height(4.dp))
                Text(item.summary, style = MaterialTheme.typography.bodySmall, color = Color(0xFFCBD5E1))
            }
        }
    }
}

@Composable
private fun DryRunReviewDialog(
    plan: DryRunPlan,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateSurface,
        title = { Text("Dry-Run-Vorschau vor Bereinigung", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Geplante sichere Aktionen: ${plan.actions.size} · Geschützte/übersprungene Elemente: ${plan.skippedItems.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF94A3B8)
                )
                Text(
                    "Geschätzte Freigabe: ${formatBytes(plan.totalEstimatedBytes)}",
                    color = EmeraldSafe,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace
                )
                HorizontalDivider(color = Color(0xFF293347))
                plan.actions.take(6).forEach { act ->
                    Text(
                        text = "• ${act.targetLabel} (${act.method.name})${act.exactCommand?.let { "\n  $it" } ?: ""}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
                if (plan.actions.any { it.method == CleaningMethod.NATIVE_ANDROID_FALLBACK }) {
                    Text(
                        "Hinweis: Ohne aktives Shizuku werden App-Caches über native Android-Dialoge angeboten.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmberReview
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldSafe, contentColor = Color(0xFF052E16))
            ) { Text("Sicher ausführen") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Abbrechen", color = CrimsonBlocked) }
        }
    )
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.GERMANY, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.GERMANY, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.GERMANY, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}

private fun formatGb(bytes: Long): String =
    String.format(Locale.GERMANY, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
