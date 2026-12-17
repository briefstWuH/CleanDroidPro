package de.cleandroid.pro.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.cleandroid.pro.domain.model.AppStorageInfo
import de.cleandroid.pro.domain.model.CleaningExecutionReport
import de.cleandroid.pro.domain.model.CleaningMethod
import de.cleandroid.pro.domain.model.DryRunPlan
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.shizuku.ShizukuCapabilities
import de.cleandroid.pro.ui.CleanDroidFormatters
import de.cleandroid.pro.ui.theme.AmberReview
import de.cleandroid.pro.ui.theme.CrimsonBlocked
import de.cleandroid.pro.ui.theme.EmeraldSafe
import de.cleandroid.pro.ui.theme.SkyAccent
import de.cleandroid.pro.ui.theme.SlateSurface
import de.cleandroid.pro.ui.theme.SlateSurfaceHigh
import de.cleandroid.pro.util.PermissionHelper

private val DialogBorderColor = Color(0xFF293347)
private val DialogMutedColor = Color(0xFF94A3B8)

@Composable
fun DryRunReviewDialog(
    plan: DryRunPlan,
    isManualPlan: Boolean,
    trashModeEnabled: Boolean,
    shizukuCapabilities: ShizukuCapabilities = ShizukuCapabilities(),
    accessibilityActive: Boolean = false,
    onToggleAction: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    var showSkipped by remember(plan.planId) { mutableStateOf(false) }
    val context = LocalContext.current
    val selectedActions = remember(plan.actions) { plan.actions.filter { it.selected } }
    val selectedCount = selectedActions.size
    val hasSelectedActions = selectedCount > 0
    val hasFallbackActions = remember(selectedActions) {
        selectedActions.any { it.method == CleaningMethod.NATIVE_ANDROID_FALLBACK }
    }
    val hasExternalCacheActions = remember(selectedActions) {
        selectedActions.any { it.method == CleaningMethod.SHIZUKU_EXTERNAL_CACHE }
    }
    val hasAutoAssistedActions =
        (shizukuCapabilities.uiAutomationSupported || accessibilityActive) &&
            (hasFallbackActions || hasExternalCacheActions)
    val allSelectedAreNativeFallback = remember(selectedActions) {
        selectedActions.isNotEmpty() &&
            selectedActions.all { it.method == CleaningMethod.NATIVE_ANDROID_FALLBACK }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateSurface,
        title = {
            Text("Dry-Run-Vorschau vor Bereinigung", fontWeight = FontWeight.SemiBold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Ausgewählt: $selectedCount / ${plan.actions.size} · Geschützt/übersprungen: ${plan.skippedItems.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = DialogMutedColor
                )
                Text(
                    text = "Geschätzte Freigabe: ${CleanDroidFormatters.formatBytes(plan.totalEstimatedBytes)}",
                    color = EmeraldSafe,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace
                )

                if (isManualPlan && trashModeEnabled) {
                    Text(
                        text = "Papierkorb-Modus aktiv: Dateien wandern nach Möglichkeit in Papierkorb/Quarantäne statt endgültiger Löschung.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SkyAccent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SkyAccent.copy(alpha = 0.10f), RoundedCornerShape(8.dp))
                            .border(1.dp, SkyAccent.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    )
                }

                if (hasAutoAssistedActions) {
                    Text(
                        text = if (shizukuCapabilities.uiAutomationSupported) {
                            "Shizuku Auto-Cache aktiv: CleanDroid öffnet automatisch ‚Speicher & Cache‘ → ‚Cache leeren‘ für jede gewählte App, wartet auf 0 B und kehrt zurück."
                        } else {
                            "Auto-Cache-Assistent aktiv: CleanDroid öffnet automatisch ‚Speicher & Cache‘ → ‚Cache leeren‘ für jede gewählte App und kehrt zurück."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = EmeraldSafe
                    )
                } else if (hasFallbackActions || hasExternalCacheActions) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(AmberReview.copy(alpha = 0.10f), RoundedCornerShape(8.dp))
                            .border(1.dp, AmberReview.copy(alpha = 0.40f), RoundedCornerShape(8.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Auto-Cache-Assistent (Bedienungshilfe) ist aktuell AUS – Android öffnet sonst nur ‚App-Info‘ und klickt nicht automatisch auf ‚Speicher & Cache‘ → ‚Cache leeren‘.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AmberReview
                        )
                        OutlinedButton(
                            onClick = {
                                PermissionHelper.launchIntentSafely(
                                    context,
                                    PermissionHelper.createAccessibilitySettingsIntent()
                                )
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Bedienungshilfe öffnen")
                        }
                        TextButton(
                            onClick = {
                                PermissionHelper.launchIntentSafely(
                                    context,
                                    PermissionHelper.createNativeAppDetailsIntent(context.packageName)
                                )
                            }
                        ) {
                            Text("Eingeschränkte Einstellungen (⋮)", color = SkyAccent)
                        }
                    }
                }

                HorizontalDivider(color = DialogBorderColor)

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (plan.actions.isEmpty()) {
                        item(key = "empty_actions") {
                            Text(
                                text = "Keine bereinigbaren Aktionen in diesem Plan vorhanden.",
                                style = MaterialTheme.typography.bodySmall,
                                color = DialogMutedColor
                            )
                        }
                    } else {
                        items(
                            items = plan.actions,
                            key = { it.actionId },
                            contentType = { "action" }
                        ) { act ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(SlateSurfaceHigh, RoundedCornerShape(10.dp))
                                    .border(
                                        1.dp,
                                        if (act.selected) SkyAccent.copy(alpha = 0.45f) else DialogBorderColor,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { onToggleAction(act.actionId) }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Checkbox(
                                    checked = act.selected,
                                    onCheckedChange = { onToggleAction(act.actionId) }
                                )
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(top = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = act.targetLabel,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(Modifier.size(8.dp))
                                        Text(
                                            text = CleanDroidFormatters.formatBytes(act.estimatedBytes),
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = EmeraldSafe
                                        )
                                    }
                                    Text(
                                        text = "${cleaningMethodLabel(act.method)} · ${act.category.displayName}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SkyAccent
                                    )
                                    if (act.targetPathOrPackage != act.targetLabel) {
                                        Text(
                                            text = act.targetPathOrPackage,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = DialogMutedColor,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    act.exactCommand?.let { cmd ->
                                        Text(
                                            text = cmd,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = Color(0xFFCBD5E1)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (plan.skippedItems.isNotEmpty()) {
                        item(key = "skipped_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showSkipped = !showSkipped }
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Geschützte / übersprungene Elemente (${plan.skippedItems.size})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AmberReview,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    imageVector = if (showSkipped) {
                                        Icons.Outlined.ExpandLess
                                    } else {
                                        Icons.Outlined.ExpandMore
                                    },
                                    contentDescription = null,
                                    tint = AmberReview
                                )
                            }
                        }
                        if (showSkipped) {
                            items(
                                items = plan.skippedItems,
                                key = { it.actionId },
                                contentType = { "skipped" }
                            ) { skipped ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            AmberReview.copy(alpha = 0.08f),
                                            RoundedCornerShape(8.dp)
                                        )
                                        .border(
                                            1.dp,
                                            AmberReview.copy(alpha = 0.3f),
                                            RoundedCornerShape(8.dp)
                                        )
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = skipped.targetLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = skipped.skipReason ?: "Geschützt / übersprungen",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = AmberReview
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val confirmLabel = when {
                hasAutoAssistedActions -> "Automatisch leeren"
                allSelectedAreNativeFallback && selectedCount == 1 -> "App-Info manuell öffnen"
                allSelectedAreNativeFallback -> "Fallback-Assistent starten"
                else -> "Sicher ausführen"
            }
            Button(
                onClick = onConfirm,
                enabled = hasSelectedActions,
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldSafe,
                    contentColor = Color(0xFF052E16)
                )
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Abbrechen", color = CrimsonBlocked)
            }
        }
    )
}

@Composable
fun ExecutionReportDialog(
    report: CleaningExecutionReport,
    apps: List<AppStorageInfo>,
    shizukuState: ShizukuConnectionState = ShizukuConnectionState.BINDER_NOT_RUNNING,
    shizukuCapabilities: ShizukuCapabilities = ShizukuCapabilities(),
    accessibilityActive: Boolean = false,
    initialOpenedPackage: String? = null,
    onRefreshFallbackCaches: (List<String>) -> Unit = {},
    onTriggerBulkTrimCaches: (() -> Unit)? = null,
    onStartAccessibilityAutoClean: ((List<String>) -> Unit)? = null,
    onBuildCopyReportText: (() -> String)? = null,
    onDismiss: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val fallbackPackages = remember(report.fallbackRequiredPackages) {
        report.fallbackRequiredPackages.distinct()
    }
    val appsByPackage = remember(apps) { apps.associateBy { it.packageName } }

    DisposableEffect(lifecycleOwner, fallbackPackages) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && fallbackPackages.isNotEmpty()) {
                onRefreshFallbackCaches(fallbackPackages)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var fallbackStepIndex by remember(report.planId) { mutableIntStateOf(0) }
    var fallbackWizardCompleted by remember(report.planId) { mutableStateOf(false) }
    var openedPackages by remember(report.planId) {
        mutableStateOf(setOfNotNull(initialOpenedPackage))
    }
    LaunchedEffect(report.planId, initialOpenedPackage) {
        if (!initialOpenedPackage.isNullOrBlank()) {
            openedPackages = openedPackages + initialOpenedPackage
        }
    }
    var showLogs by remember(report.planId) {
        mutableStateOf(report.failedCount > 0 || report.fallbackRequiredPackages.isNotEmpty())
    }
    LaunchedEffect(report.failedCount, report.fallbackRequiredPackages.size) {
        if (report.failedCount > 0 || report.fallbackRequiredPackages.isNotEmpty()) {
            showLogs = true
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateSurface,
        title = {
            Text("Abschlussbericht", fontWeight = FontWeight.SemiBold)
        },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    Text(
                        text = report.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                }

                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SlateSurfaceHigh, RoundedCornerShape(10.dp))
                            .border(1.dp, DialogBorderColor, RoundedCornerShape(10.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ReportMetricRow(
                            label = "Real freigegeben (StatFs)",
                            value = CleanDroidFormatters.formatBytes(report.measuredFreedBytes),
                            valueColor = EmeraldSafe
                        )
                        ReportMetricRow(
                            label = "Cache-Delta (StorageStatsManager)",
                            value = CleanDroidFormatters.formatBytes(report.measuredCacheDeltaBytes),
                            valueColor = SkyAccent
                        )
                        ReportMetricRow(
                            label = "Gelöschte Dateien",
                            value = CleanDroidFormatters.formatBytes(report.deletedFilesBytes)
                        )
                        ReportMetricRow(
                            label = "In Quarantäne verschoben",
                            value = "${report.quarantinedCount}"
                        )
                        ReportMetricRow(
                            label = "Aktionen (Erfolg / Fehler)",
                            value = "${report.succeededCount} / ${report.failedCount}"
                        )
                    }
                }

                if (fallbackPackages.isNotEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(AmberReview.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
                                .border(1.dp, AmberReview.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Geführter nativer Fallback-Assistent",
                                style = MaterialTheme.typography.titleSmall,
                                color = AmberReview,
                                fontWeight = FontWeight.SemiBold
                            )

                            if (fallbackWizardCompleted) {
                                Text(
                                    text = "Alle ${fallbackPackages.size} Apps wurden durchlaufen.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = EmeraldSafe
                                )
                                TextButton(
                                    onClick = {
                                        fallbackStepIndex = 0
                                        fallbackWizardCompleted = false
                                    }
                                ) {
                                    Text("Erneut starten", color = SkyAccent)
                                }
                            } else {
                                val currentIndex = fallbackStepIndex.coerceIn(0, fallbackPackages.lastIndex)
                                val currentPkg = fallbackPackages[currentIndex]
                                val appInfo = appsByPackage[currentPkg]
                                val appLabel = appInfo?.appName ?: currentPkg
                                val hasOpenedCurrent = currentPkg in openedPackages

                                Text(
                                    text = "App ${currentIndex + 1} von ${fallbackPackages.size}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = AmberReview,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = appLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = currentPkg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = DialogMutedColor,
                                    fontFamily = FontFamily.Monospace
                                )
                                Text(
                                    text = "Im geöffneten Android-Menü auf ‚Speicher und Cache‘ → ‚Cache leeren‘ tippen und dann hierher zurückkehren.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFCBD5E1)
                                )
                                if (appInfo != null) {
                                    Text(
                                        text = "Gemessener Cache: ${CleanDroidFormatters.formatBytes(appInfo.cacheBytes)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (appInfo.cacheBytes > 0L) SkyAccent else EmeraldSafe,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }

                                Button(
                                    onClick = {
                                        val ok = PermissionHelper.launchIntentSafely(
                                            context,
                                            PermissionHelper.createNativeAppDetailsIntent(currentPkg)
                                        )
                                        if (ok) {
                                            openedPackages = openedPackages + currentPkg
                                        } else {
                                            onShowMessage(
                                                "Android-App-Info für $appLabel konnte nicht geöffnet werden."
                                            )
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = EmeraldSafe,
                                        contentColor = Color(0xFF052E16)
                                    )
                                ) {
                                    Text(
                                        text = if (hasOpenedCurrent) {
                                            "Android-App-Info erneut öffnen"
                                        } else {
                                            "Android-App-Info öffnen"
                                        }
                                    )
                                }

                                val shizukuAutoActive = shizukuState == ShizukuConnectionState.CONNECTED_READY &&
                                    shizukuCapabilities.uiAutomationSupported
                                if ((shizukuAutoActive || accessibilityActive) && onStartAccessibilityAutoClean != null) {
                                    Button(
                                        onClick = { onStartAccessibilityAutoClean(fallbackPackages) },
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = SkyAccent,
                                            contentColor = Color(0xFF082F49)
                                        )
                                    ) {
                                        Text("Alle ${fallbackPackages.size} App(s) automatisch leeren")
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = {
                                            val launched = PermissionHelper.launchIntentSafely(
                                                context,
                                                PermissionHelper.createAccessibilitySettingsIntent()
                                            )
                                            if (!launched) {
                                                onShowMessage("Bedienungshilfe-Einstellungen konnten nicht geöffnet werden.")
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Auto-Cache-Assistent aktivieren (Bedienungshilfe)")
                                    }
                                    TextButton(
                                        onClick = {
                                            val launched = PermissionHelper.launchIntentSafely(
                                                context,
                                                PermissionHelper.createNativeAppDetailsIntent(context.packageName)
                                            )
                                            if (!launched) {
                                                onShowMessage("App-Info für CleanDroid Pro konnte nicht geöffnet werden.")
                                            }
                                        }
                                    ) {
                                        Text(
                                            text = "Falls blockiert: Eingeschränkte Einstellungen (⋮)",
                                            color = AmberReview
                                        )
                                    }
                                }

                                if (shizukuState == ShizukuConnectionState.CONNECTED_READY &&
                                    shizukuCapabilities.trimCachesSupported &&
                                    onTriggerBulkTrimCaches != null
                                ) {
                                    OutlinedButton(
                                        onClick = onTriggerBulkTrimCaches,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Stattdessen alle Caches trimmen (pm trim-caches)")
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = if (hasOpenedCurrent) Arrangement.Start else Arrangement.End
                                ) {
                                    if (hasOpenedCurrent) {
                                        OutlinedButton(
                                            onClick = {
                                                if (currentIndex < fallbackPackages.lastIndex) {
                                                    fallbackStepIndex = currentIndex + 1
                                                } else {
                                                    fallbackWizardCompleted = true
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = if (currentIndex < fallbackPackages.lastIndex) {
                                                    "Weiter"
                                                } else {
                                                    "Fertig"
                                                },
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    } else {
                                        TextButton(
                                            onClick = {
                                                if (currentIndex < fallbackPackages.lastIndex) {
                                                    fallbackStepIndex = currentIndex + 1
                                                } else {
                                                    fallbackWizardCompleted = true
                                                }
                                            }
                                        ) {
                                            Text(
                                                text = "Überspringen",
                                                color = DialogMutedColor,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (report.logs.isNotEmpty() || onBuildCopyReportText != null) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (onBuildCopyReportText != null) {
                                OutlinedButton(
                                    onClick = {
                                        val payload = onBuildCopyReportText()
                                        if (PermissionHelper.copyTextToClipboard(context, "CleanDroid Protokoll", payload)) {
                                            onShowMessage("Ausführungsprotokoll in Zwischenablage kopiert.")
                                        } else {
                                            onShowMessage("Zwischenablage nicht verfügbar.")
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.size(6.dp))
                                    Text("Protokoll kopieren")
                                }
                            }
                            if (report.logs.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { showLogs = !showLogs }
                                        .padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Ausführungsprotokoll (${report.logs.size})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SkyAccent,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Icon(
                                        imageVector = if (showLogs) {
                                            Icons.Outlined.ExpandLess
                                        } else {
                                            Icons.Outlined.ExpandMore
                                        },
                                        contentDescription = null,
                                        tint = SkyAccent
                                    )
                                }
                            }
                        }
                    }
                    if (showLogs && report.logs.isNotEmpty()) {
                        items(report.logs) { line ->
                            val lineColor = when {
                                line.startsWith("OK") -> EmeraldSafe
                                line.startsWith("FALLBACK") -> AmberReview
                                line.startsWith("FEHLER") || line.startsWith("BLOCKIERT") -> CrimsonBlocked
                                else -> Color(0xFFCBD5E1)
                            }
                            SelectionContainer {
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = lineColor
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Schließen")
            }
        }
    )
}

@Composable
fun OnboardingDialog(
    shizukuState: ShizukuConnectionState,
    onRequestNotifications: () -> Unit,
    onRequestShizuku: () -> Unit,
    onComplete: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var refreshTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hasUsageStats = remember(refreshTick) {
        PermissionHelper.hasUsageStatsPermission(context)
    }
    val hasAllFiles = remember(refreshTick) {
        PermissionHelper.hasAllFilesAccess()
    }
    val hasNotifications = remember(refreshTick) {
        PermissionHelper.hasNotificationPermission(context)
    }
    val shizukuReady = shizukuState == ShizukuConnectionState.CONNECTED_READY

    AlertDialog(
        onDismissRequest = onComplete,
        containerColor = SlateSurface,
        title = {
            Text("Willkommen bei CleanDroid Pro", fontWeight = FontWeight.SemiBold)
        },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Text(
                        text = "Prüfe die empfohlenen Berechtigungen für vollständige Speicheranalyse und sicheres Cache-Cleaning:",
                        style = MaterialTheme.typography.bodySmall,
                        color = DialogMutedColor
                    )
                }

                item {
                    OnboardingPermissionCard(
                        title = "Nutzungszugriff",
                        description = "Liest echte App-Cache-Größen via StorageStatsManager und Nutzungszeiten.",
                        isActive = hasUsageStats,
                        actionLabel = "Öffnen",
                        onAction = {
                            PermissionHelper.launchIntentSafely(
                                context,
                                PermissionHelper.createUsageAccessIntent()
                            )
                        }
                    )
                }

                item {
                    OnboardingPermissionCard(
                        title = "Speicherzugriff (All-Files)",
                        description = "Erlaubt sichere Analyse von Temp-Dateien, alten APKs, Ordnern & Duplikaten.",
                        isActive = hasAllFiles,
                        actionLabel = "Öffnen",
                        onAction = {
                            PermissionHelper.launchIntentSafely(
                                context,
                                PermissionHelper.createAllFilesAccessIntent(context)
                            )
                        }
                    )
                }

                item {
                    OnboardingPermissionCard(
                        title = "Benachrichtigungen",
                        description = "Informiert nach automatischen WorkManager-Bereinigungen.",
                        isActive = hasNotifications,
                        actionLabel = "Erlauben",
                        onAction = onRequestNotifications
                    )
                }

                item {
                    OnboardingPermissionCard(
                        title = "Shizuku (Optional)",
                        description = when (shizukuState) {
                            ShizukuConnectionState.CONNECTED_READY ->
                                "Verbunden – App-Caches werden direkt per --cache-only geleert."
                            ShizukuConnectionState.PERMISSION_REQUIRED ->
                                "Shizuku läuft – Berechtigung für automatisches Cache-Cleaning anfordern."
                            else ->
                                "Optional für automatisches Cache-Cleaning. Ohne Shizuku bleibt der native Android-Dialog aktiv."
                        },
                        isActive = shizukuReady,
                        actionLabel = "Shizuku prüfen",
                        onAction = onRequestShizuku
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onComplete,
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldSafe,
                    contentColor = Color(0xFF052E16)
                )
            ) {
                Text("Später / Loslegen")
            }
        }
    )
}

@Composable
private fun ReportMetricRow(
    label: String,
    value: String,
    valueColor: Color = Color(0xFFE2E8F0)
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = DialogMutedColor,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = valueColor
        )
    }
}

@Composable
private fun OnboardingPermissionCard(
    title: String,
    description: String,
    isActive: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    val badgeColor = if (isActive) EmeraldSafe else AmberReview
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurfaceHigh, RoundedCornerShape(10.dp))
            .border(1.dp, DialogBorderColor, RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .background(badgeColor.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
                    .border(1.dp, badgeColor.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(
                    text = if (isActive) "Aktiv" else "Offen",
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeColor,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = DialogMutedColor
        )
        if (!isActive) {
            OutlinedButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

private fun cleaningMethodLabel(method: CleaningMethod): String = when (method) {
    CleaningMethod.SHIZUKU_CACHE_ONLY -> "Shizuku --cache-only"
    CleaningMethod.SHIZUKU_EXTERNAL_CACHE -> "Shizuku Ext.-Cache (+ App-Info)"
    CleaningMethod.SHIZUKU_TRIM_CACHES -> "Shizuku pm trim-caches"
    CleaningMethod.DIRECT_SAFE_DELETE -> "Sicheres Entfernen"
    CleaningMethod.MANUAL_SAFE_DELETE -> "Manuelle Prüfung / Papierkorb"
    CleaningMethod.NATIVE_ANDROID_FALLBACK -> "Nativer Android-Dialog"
    CleaningMethod.SKIPPED_PROTECTED -> "Geschützt / übersprungen"
}
