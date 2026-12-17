package de.cleandroid.pro.ui.screens

import android.Manifest
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Rule
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.cleandroid.pro.data.local.CleanDroidSettings
import de.cleandroid.pro.data.local.ExclusionRuleEntity
import de.cleandroid.pro.domain.model.DiagnosticCheck
import de.cleandroid.pro.domain.model.ScheduleFrequency
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.ui.theme.AmberReview
import de.cleandroid.pro.ui.theme.CrimsonBlocked
import de.cleandroid.pro.ui.theme.EmeraldSafe
import de.cleandroid.pro.ui.theme.SkyAccent
import de.cleandroid.pro.ui.theme.SlateSurface
import de.cleandroid.pro.ui.theme.SlateSurfaceHigh
import de.cleandroid.pro.util.PermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

private val CardBorderColor = Color(0xFF293347)
private val MutedTextColor = Color(0xFF94A3B8)
private val BodyTextColor = Color(0xFFCBD5E1)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsSettingsScreen(
    checks: List<DiagnosticCheck>,
    isRunningDiagnostics: Boolean,
    shizukuState: ShizukuConnectionState,
    accessibilityActive: Boolean = false,
    settings: CleanDroidSettings,
    exclusions: List<ExclusionRuleEntity>,
    onRequestShizuku: () -> Unit,
    onRefreshDiagnostics: () -> Unit,
    onScheduleChange: (ScheduleFrequency, Boolean) -> Unit,
    onScheduleCategoriesChange: (caches: Boolean, temp: Boolean, oldApks: Boolean, incompleteDownloads: Boolean) -> Unit,
    onNotificationsChange: (Boolean) -> Unit,
    onLargeFileThresholdChange: (Long) -> Unit,
    onOldApkDaysChange: (Long) -> Unit,
    onTempAgeHoursChange: (Long) -> Unit,
    onExcludeWorkProfileChange: (Boolean) -> Unit,
    onTrashModeChange: (Boolean) -> Unit,
    onQuarantineRetentionDaysChange: (Long) -> Unit,
    onAddExclusion: (targetValue: String, ruleType: String, displayLabel: String) -> Unit,
    onRemoveExclusion: (targetValue: String) -> Unit,
    onExportBackupJson: () -> String,
    onImportBackupJson: (String) -> Unit,
    onExportDiagnosticsText: () -> String,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    // Re-evaluate live OS permission badges whenever user returns from system settings.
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

    val hasUsageStats = remember(permissionRefreshTick, context) {
        PermissionHelper.hasUsageStatsPermission(context)
    }
    val hasAllFiles = remember(permissionRefreshTick) {
        PermissionHelper.hasAllFilesAccess()
    }
    val hasNotifications = remember(permissionRefreshTick, context) {
        PermissionHelper.hasNotificationPermission(context)
    }
    val hasAccessibility = accessibilityActive || remember(permissionRefreshTick, context) {
        PermissionHelper.isAccessibilityServiceEnabled(context)
    }

    var manualPathDialogVisible by remember { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionRefreshTick++
        if (granted) {
            onNotificationsChange(true)
            onShowMessage("Benachrichtigungsberechtigung erteilt.")
        } else {
            onNotificationsChange(false)
            onShowMessage("Benachrichtigungsberechtigung abgelehnt. Statusmeldungen bleiben deaktiviert.")
        }
    }

    val excludeFolderTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        when (val resolution = resolveTreeExclusionUri(uri)) {
            is TreePathResolution.Success -> {
                onAddExclusion(resolution.path, "PATH", resolution.displayLabel)
                onShowMessage("Ordner ausgeschlossen: ${resolution.path}")
            }
            is TreePathResolution.RootRejected -> {
                onShowMessage("Das gesamte Hauptverzeichnis (/storage/emulated/0) kann nicht ausgeschlossen werden. Bitte einen Unterordner wählen.")
            }
            is TreePathResolution.UnsupportedProvider -> {
                onShowMessage(resolution.reason)
            }
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            val payload = onExportBackupJson()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { output ->
                        output.bufferedWriter(Charsets.UTF_8).use { writer ->
                            writer.write(payload)
                        }
                    } ?: error("Ausgabestream konnte nicht geöffnet werden.")
                }
            }
            result.onSuccess {
                onShowMessage("Offline-Backup erfolgreich exportiert.")
            }.onFailure { err ->
                onShowMessage("Backup-Export fehlgeschlagen: ${err.message ?: err::class.simpleName}")
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        input.bufferedReader(Charsets.UTF_8).use { reader ->
                            reader.readText()
                        }
                    } ?: error("Eingabestream konnte nicht geöffnet werden.")
                }
            }
            result.onSuccess { rawJson ->
                onImportBackupJson(rawJson)
            }.onFailure { err ->
                onShowMessage("Backup-Datei konnte nicht gelesen werden: ${err.message ?: err::class.simpleName}")
            }
        }
    }

    val exportDiagnosticsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            val reportText = onExportDiagnosticsText()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { output ->
                        output.bufferedWriter(Charsets.UTF_8).use { writer ->
                            writer.write(reportText)
                        }
                    } ?: error("Ausgabestream konnte nicht geöffnet werden.")
                }
            }
            result.onSuccess {
                onShowMessage("Diagnosebericht erfolgreich exportiert.")
            }.onFailure { err ->
                onShowMessage("Diagnosebericht-Export fehlgeschlagen: ${err.message ?: err::class.simpleName}")
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Einrichtungsassistent & Berechtigungen
        item {
            SectionCard(
                title = "Einrichtungsassistent & Berechtigungen",
                icon = Icons.Outlined.Shield
            ) {
                PermissionRow(
                    title = "Nutzungszugriff (StorageStatsManager)",
                    subtitle = "Exakte Messung von App-Größen, Caches & letzter Nutzung",
                    granted = hasUsageStats,
                    buttonLabel = if (hasUsageStats) "Prüfen" else "Freigeben",
                    onClick = {
                        val launched = PermissionHelper.launchIntentSafely(
                            context,
                            PermissionHelper.createUsageAccessIntent()
                        )
                        if (!launched) {
                            onShowMessage("Nutzungszugriff-Einstellungen konnten nicht geöffnet werden.")
                        }
                    }
                )
                HorizontalDivider(color = CardBorderColor)

                PermissionRow(
                    title = "All-Files-Zugriff (MANAGE_EXTERNAL_STORAGE)",
                    subtitle = "Scan nach Temp-Dateien, alten APKs, Duplikaten & leeren Ordnern",
                    granted = hasAllFiles,
                    buttonLabel = if (hasAllFiles) "Prüfen" else "Freigeben",
                    onClick = {
                        val launched = PermissionHelper.launchIntentSafely(
                            context,
                            PermissionHelper.createAllFilesAccessIntent(context)
                        )
                        if (!launched) {
                            onShowMessage("Speicherzugriff-Einstellungen konnten nicht geöffnet werden.")
                        }
                    }
                )
                HorizontalDivider(color = CardBorderColor)

                PermissionRow(
                    title = "Benachrichtigungen (POST_NOTIFICATIONS)",
                    subtitle = "Statusmeldungen nach abgeschlossener geplanter Bereinigung",
                    granted = hasNotifications,
                    buttonLabel = if (hasNotifications) "Erteilt" else "Anfordern",
                    buttonEnabled = !hasNotifications,
                    onClick = {
                        if (PermissionHelper.hasNotificationPermission(context)) {
                            permissionRefreshTick++
                            onShowMessage("Benachrichtigungsberechtigung ist bereits erteilt.")
                        } else {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                )
                HorizontalDivider(color = CardBorderColor)

                val shizukuReady = shizukuState == ShizukuConnectionState.CONNECTED_READY
                PermissionRow(
                    title = "Shizuku-Dienst (${shizukuStatusLabel(shizukuState)})",
                    subtitle = "Ermöglicht sichere App-Cache-Bereinigung via 'pm clear --cache-only'",
                    granted = shizukuReady,
                    buttonLabel = when (shizukuState) {
                        ShizukuConnectionState.CONNECTED_READY -> "Aktiv"
                        ShizukuConnectionState.PERMISSION_REQUIRED -> "Anfordern"
                        else -> "Status"
                    },
                    buttonEnabled = !shizukuReady,
                    onClick = onRequestShizuku
                )
                HorizontalDivider(color = CardBorderColor)

                PermissionRow(
                    title = "Auto-Cache-Assistent (Bedienungshilfe)",
                    subtitle = "Tippt bei bestätigten Bereinigungen automatisch ‚Speicher & Cache‘ → ‚Cache leeren‘ (100 % offline, nur com.android.settings).",
                    granted = hasAccessibility,
                    buttonLabel = if (hasAccessibility) "Prüfen" else "Aktivieren",
                    onClick = {
                        val launched = PermissionHelper.launchIntentSafely(
                            context,
                            PermissionHelper.createAccessibilitySettingsIntent()
                        )
                        if (!launched) {
                            onShowMessage("Bedienungshilfe-Einstellungen konnten nicht geöffnet werden.")
                        }
                    }
                )
                if (!hasAccessibility) {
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
                            text = "Android 13–17 Sideload-Hinweis: App-Info (⋮) für ‚Eingeschränkte Einstellungen‘ öffnen",
                            color = AmberReview
                        )
                    }
                }
                HorizontalDivider(color = CardBorderColor)

                OutlinedButton(
                    onClick = {
                        val launched = PermissionHelper.launchIntentSafely(
                            context,
                            PermissionHelper.createNativeStorageManagerIntent()
                        )
                        if (!launched) {
                            onShowMessage("Nativer Android-Speichermanager konnte nicht geöffnet werden.")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Nativen Android-Speichermanager (Fallback) öffnen")
                }
            }
        }

        // 2. Automatische Bereinigung (WorkManager)
        item {
            SectionCard(
                title = "Automatische Bereinigung (WorkManager)",
                icon = Icons.Outlined.Schedule
            ) {
                Text(
                    text = "Ausführungsintervall (nur im Leerlauf & bei ausreichendem Akku)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedTextColor
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ScheduleFrequency.entries.forEach { freq ->
                        val selected = settings.scheduleFrequency == freq
                        FilterChip(
                            selected = selected,
                            onClick = { onScheduleChange(freq, settings.scheduleRequireCharging) },
                            label = { Text(scheduleFrequencyLabel(freq)) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = EmeraldSafe.copy(alpha = 0.18f),
                                selectedLabelColor = EmeraldSafe
                            )
                        )
                    }
                }

                SwitchSettingRow(
                    title = "Nur beim Laden ausführen",
                    subtitle = "Geplante Bereinigung nur starten, wenn das Gerät am Ladegerät hängt",
                    checked = settings.scheduleRequireCharging,
                    onCheckedChange = { requireCharging ->
                        onScheduleChange(settings.scheduleFrequency, requireCharging)
                    }
                )

                HorizontalDivider(color = CardBorderColor)
                Text(
                    text = "Erlaubte Kategorien für automatischen Zeitplan",
                    style = MaterialTheme.typography.labelLarge,
                    color = BodyTextColor
                )
                SwitchSettingRow(
                    title = "App-Caches",
                    subtitle = "Benötigt aktives Shizuku im Hintergrund",
                    checked = settings.scheduleCleanAppCaches,
                    onCheckedChange = { checked ->
                        onScheduleCategoriesChange(
                            checked,
                            settings.scheduleCleanTempFiles,
                            settings.scheduleCleanOldApks,
                            settings.scheduleCleanIncompleteDownloads
                        )
                    }
                )
                SwitchSettingRow(
                    title = "Temp-Dateien",
                    subtitle = "Temporäre Dateien (.tmp/.temp/.dmp) und gealterte Logs/Caches",
                    checked = settings.scheduleCleanTempFiles,
                    onCheckedChange = { checked ->
                        onScheduleCategoriesChange(
                            settings.scheduleCleanAppCaches,
                            checked,
                            settings.scheduleCleanOldApks,
                            settings.scheduleCleanIncompleteDownloads
                        )
                    }
                )
                SwitchSettingRow(
                    title = "Alte APKs",
                    subtitle = "Installationspakete älter als ${settings.oldApkDaysThreshold} Tage",
                    checked = settings.scheduleCleanOldApks,
                    onCheckedChange = { checked ->
                        onScheduleCategoriesChange(
                            settings.scheduleCleanAppCaches,
                            settings.scheduleCleanTempFiles,
                            checked,
                            settings.scheduleCleanIncompleteDownloads
                        )
                    }
                )
                SwitchSettingRow(
                    title = "Unvollständige Downloads",
                    subtitle = "Abgebrochene Transfers (.crdownload, .part, .partial)",
                    checked = settings.scheduleCleanIncompleteDownloads,
                    onCheckedChange = { checked ->
                        onScheduleCategoriesChange(
                            settings.scheduleCleanAppCaches,
                            settings.scheduleCleanTempFiles,
                            settings.scheduleCleanOldApks,
                            checked
                        )
                    }
                )

                HorizontalDivider(color = CardBorderColor)
                SwitchSettingRow(
                    title = "Benachrichtigung nach Bereinigung",
                    subtitle = "Zeigt real freigegebenen Speicher nach erfolgreicher Bereinigung",
                    checked = settings.notificationsEnabled,
                    leadingIcon = Icons.Outlined.Notifications,
                    onCheckedChange = { enabled ->
                        if (enabled && !PermissionHelper.hasNotificationPermission(context)) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            onNotificationsChange(enabled)
                        }
                    }
                )
            }
        }

        // 3. Regeln, Schwellenwerte & Papierkorb
        item {
            SectionCard(
                title = "Regeln, Schwellenwerte & Papierkorb",
                icon = Icons.Outlined.Tune
            ) {
                ThresholdSliderControl(
                    title = "Große Dateien ab",
                    subtitle = "Dateien ab dieser Größe werden zur manuellen Prüfung markiert",
                    value = settings.largeFileThresholdMb,
                    min = 25L,
                    max = 1024L,
                    stepIncrement = 25L,
                    unitLabel = "MB",
                    onValueCommitted = onLargeFileThresholdChange
                )
                HorizontalDivider(color = CardBorderColor)

                ThresholdSliderControl(
                    title = "Alte APK-Dateien ab",
                    subtitle = "Mindestalter für sichere Bereinigung alter Installationspakete",
                    value = settings.oldApkDaysThreshold,
                    min = 1L,
                    max = 90L,
                    stepIncrement = 1L,
                    unitLabel = "Tage",
                    onValueCommitted = onOldApkDaysChange
                )
                HorizontalDivider(color = CardBorderColor)

                ThresholdSliderControl(
                    title = "Mindestalter Temp-Dateien",
                    subtitle = "Schutzfrist für frisch angelegte temporäre Dateien",
                    value = settings.tempFileMinAgeHours,
                    min = 1L,
                    max = 168L,
                    stepIncrement = 6L,
                    unitLabel = "Std.",
                    onValueCommitted = onTempAgeHoursChange
                )
                HorizontalDivider(color = CardBorderColor)

                SwitchSettingRow(
                    title = "Arbeitsprofil-Apps standardmäßig ausschließen",
                    subtitle = "Schützt geschäftliche/verwaltete Profile vor Cache-Eingriffen",
                    checked = settings.excludeWorkProfileByDefault,
                    onCheckedChange = onExcludeWorkProfileChange
                )
                SwitchSettingRow(
                    title = "Papierkorb / Quarantäne vor endgültigem Löschen",
                    subtitle = "Manuell gewählte Dateien nach Möglichkeit wiederherstellbar sichern",
                    checked = settings.trashModeEnabled,
                    onCheckedChange = onTrashModeChange
                )

                ThresholdSliderControl(
                    title = "Quarantäne-Aufbewahrung",
                    subtitle = "Aufbewahrungsdauer im lokalen Papierkorb bis zur automatischen Löschung",
                    value = settings.quarantineRetentionDays,
                    min = 1L,
                    max = 30L,
                    stepIncrement = 1L,
                    unitLabel = "Tage",
                    enabled = settings.trashModeEnabled,
                    onValueCommitted = onQuarantineRetentionDaysChange
                )
            }
        }

        // 4. Ausschlusslisten-Manager
        item {
            SectionCard(
                title = "Ausschlusslisten-Manager (${exclusions.size})",
                icon = Icons.AutoMirrored.Outlined.Rule
            ) {
                Text(
                    text = "Ausgeschlossene Apps und Ordner werden weder automatisch noch manuell bereinigt.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedTextColor
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { excludeFolderTreeLauncher.launch(null) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.Outlined.CreateNewFolder,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Ordner per Picker", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { manualPathDialogVisible = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.Outlined.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Pfad manuell", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                if (exclusions.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SlateSurfaceHigh, RoundedCornerShape(10.dp))
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "Keine Ausschlussregeln vorhanden.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MutedTextColor
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        exclusions.forEach { rule ->
                            ExclusionRuleRow(
                                rule = rule,
                                onRemove = { onRemoveExclusion(rule.targetValue) }
                            )
                        }
                    }
                }
            }
        }

        // 5. Offline-Backup & Export (SAF)
        item {
            SectionCard(
                title = "Offline-Backup & Export (SAF)",
                icon = Icons.Outlined.Backup
            ) {
                Text(
                    text = "Einstellungen und Ausschlussregeln lokal als JSON sichern oder einen Diagnosebericht als Textdatei speichern.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedTextColor
                )

                Button(
                    onClick = {
                        val reportText = onExportDiagnosticsText()
                        if (PermissionHelper.copyTextToClipboard(context, "CleanDroid Diagnose", reportText)) {
                            onShowMessage("Diagnosebericht (inkl. Auto-Cache-Protokoll) in Zwischenablage kopiert.")
                        } else {
                            onShowMessage("Zwischenablage nicht verfügbar.")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldSafe,
                        contentColor = Color(0xFF052E16)
                    )
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Diagnosebericht kopieren", fontWeight = FontWeight.SemiBold)
                }

                OutlinedButton(
                    onClick = {
                        exportBackupLauncher.launch("cleandroid-backup-${fileTimestampNow()}.json")
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Backup exportieren (.json)", fontWeight = FontWeight.SemiBold)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Backup importieren (.json)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = {
                            exportDiagnosticsLauncher.launch("cleandroid-diagnose-${fileTimestampNow()}.txt")
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Diagnose (.txt)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        // 6. Diagnosemodus
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Diagnosemodus",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        val passedCount = checks.count { it.passed }
                        Text(
                            text = if (checks.isEmpty()) "Noch keine Prüfungen" else "$passedCount von ${checks.size} Prüfungen bestanden",
                            style = MaterialTheme.typography.bodySmall,
                            color = MutedTextColor
                        )
                    }
                    TextButton(
                        onClick = onRefreshDiagnostics,
                        enabled = !isRunningDiagnostics
                    ) {
                        if (isRunningDiagnostics) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = SkyAccent
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Prüft…", color = SkyAccent)
                        } else {
                            Icon(
                                Icons.Outlined.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = SkyAccent
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Erneut prüfen", color = SkyAccent)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val reportText = onExportDiagnosticsText()
                            if (PermissionHelper.copyTextToClipboard(context, "CleanDroid Diagnose", reportText)) {
                                onShowMessage("Diagnosebericht (inkl. Auto-Cache-Protokoll) in Zwischenablage kopiert.")
                            } else {
                                onShowMessage("Zwischenablage nicht verfügbar.")
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Diagnose kopieren", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = {
                            exportDiagnosticsLauncher.launch("cleandroid-diagnose-${fileTimestampNow()}.txt")
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Als .txt speichern", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        if (checks.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SlateSurface, RoundedCornerShape(12.dp))
                        .border(1.dp, CardBorderColor, RoundedCornerShape(12.dp))
                        .padding(16.dp)
                ) {
                    Text(
                        text = if (isRunningDiagnostics) {
                            "Systemprüfungen werden ausgeführt…"
                        } else {
                            "Keine Diagnoseergebnisse vorhanden. Tippe auf „Erneut prüfen“."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedTextColor
                    )
                }
            }
        } else {
            itemsIndexed(
                items = checks,
                key = { index, check -> "${check.id}_$index" }
            ) { _, check ->
                DiagnosticCheckCard(check = check)
            }
        }
    }

    if (manualPathDialogVisible) {
        ManualPathExclusionDialog(
            onDismiss = { manualPathDialogVisible = false },
            onConfirm = { path, label ->
                onAddExclusion(path, "PATH", label)
                onShowMessage("Pfad ausgeschlossen: $path")
                manualPathDialogVisible = false
            }
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    icon: ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurface, RoundedCornerShape(14.dp))
            .border(1.dp, CardBorderColor, RoundedCornerShape(14.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = SkyAccent, modifier = Modifier.size(20.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        content()
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    buttonLabel: String,
    buttonEnabled: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadge(
                    label = if (granted) "AKTIV" else "OFFEN",
                    color = if (granted) EmeraldSafe else AmberReview
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MutedTextColor
            )
        }
        OutlinedButton(
            onClick = onClick,
            enabled = buttonEnabled
        ) {
            Text(buttonLabel)
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    leadingIcon: ImageVector? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = MutedTextColor,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedTextColor
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ThresholdSliderControl(
    title: String,
    subtitle: String,
    value: Long,
    min: Long,
    max: Long,
    stepIncrement: Long,
    unitLabel: String,
    enabled: Boolean = true,
    onValueCommitted: (Long) -> Unit
) {
    var sliderValue by remember(value, min, max) {
        mutableFloatStateOf(value.coerceIn(min, max).toFloat())
    }
    val displayValue = sliderValue.roundToLong().coerceIn(min, max)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) Color(0xFFF1F5F9) else MutedTextColor
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedTextColor
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(SlateSurfaceHigh)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "$displayValue $unitLabel",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) SkyAccent else MutedTextColor,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    val next = (displayValue - stepIncrement).coerceIn(min, max)
                    sliderValue = next.toFloat()
                    onValueCommitted(next)
                },
                enabled = enabled && displayValue > min,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(Icons.Outlined.Remove, contentDescription = "Verringern", modifier = Modifier.size(18.dp))
            }
            Slider(
                value = sliderValue,
                onValueChange = { sliderValue = it },
                onValueChangeFinished = {
                    val committed = sliderValue.roundToLong().coerceIn(min, max)
                    sliderValue = committed.toFloat()
                    onValueCommitted(committed)
                },
                valueRange = min.toFloat()..max.toFloat(),
                enabled = enabled,
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = SkyAccent,
                    activeTrackColor = SkyAccent,
                    inactiveTrackColor = SlateSurfaceHigh
                )
            )
            IconButton(
                onClick = {
                    val next = (displayValue + stepIncrement).coerceIn(min, max)
                    sliderValue = next.toFloat()
                    onValueCommitted(next)
                },
                enabled = enabled && displayValue < max,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "Erhöhen", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun ExclusionRuleRow(
    rule: ExclusionRuleEntity,
    onRemove: () -> Unit
) {
    val isPackage = rule.ruleType.equals("PACKAGE", ignoreCase = true)
    val badgeColor = if (isPackage) SkyAccent else AmberReview

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurfaceHigh, RoundedCornerShape(10.dp))
            .border(1.dp, CardBorderColor, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusBadge(label = rule.ruleType.uppercase(Locale.ROOT), color = badgeColor)
                Text(
                    text = rule.displayLabel.ifBlank { rule.targetValue },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (rule.displayLabel != rule.targetValue) {
                Text(
                    text = rule.targetValue,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MutedTextColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = Icons.Outlined.DeleteOutline,
                contentDescription = "Ausschluss entfernen",
                tint = CrimsonBlocked
            )
        }
    }
}

@Composable
private fun DiagnosticCheckCard(check: DiagnosticCheck) {
    val statusColor = if (check.passed) EmeraldSafe else AmberReview
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurface, RoundedCornerShape(12.dp))
            .border(1.dp, CardBorderColor, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (check.passed) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = statusColor,
                modifier = Modifier.size(18.dp)
            )
            StatusBadge(
                label = if (check.passed) "OK" else "PRÜFEN",
                color = statusColor
            )
            Text(
                text = check.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = check.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = BodyTextColor
                )
                check.recommendation?.takeIf { it.isNotBlank() }?.let { rec ->
                    Text(
                        text = rec,
                        style = MaterialTheme.typography.bodySmall,
                        color = SkyAccent
                    )
                }
            }
        }
    }
}

@Composable
private fun ManualPathExclusionDialog(
    onDismiss: () -> Unit,
    onConfirm: (path: String, displayLabel: String) -> Unit
) {
    var rawInput by remember { mutableStateOf("/storage/emulated/0/") }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateSurface,
        title = { Text("Pfad manuell ausschließen", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Gib den vollständigen Ordner- oder Dateipfad an, der vor jedem Scan und jeder Bereinigung geschützt werden soll.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedTextColor
                )
                OutlinedTextField(
                    value = rawInput,
                    onValueChange = {
                        rawInput = it
                        errorText = null
                    },
                    label = { Text("Pfad") },
                    placeholder = { Text("/storage/emulated/0/Backups") },
                    singleLine = true,
                    isError = errorText != null,
                    modifier = Modifier.fillMaxWidth()
                )
                errorText?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = CrimsonBlocked
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val normalized = rawInput.trim().replace(Regex("/+"), "/").trimEnd('/')
                    when {
                        normalized.isEmpty() || !normalized.startsWith("/") -> {
                            errorText = "Bitte einen gültigen absoluten Pfad (beginnend mit '/') eingeben."
                        }
                        normalized.contains("..") || normalized.contains('\u0000') -> {
                            errorText = "Ungültige Pfadzeichen ('..' oder Nullbyte) sind nicht erlaubt."
                        }
                        normalized == "/storage/emulated/0" || normalized == "/sdcard" -> {
                            errorText = "Das Hauptverzeichnis kann nicht komplett ausgeschlossen werden."
                        }
                        else -> {
                            val label = normalized.substringAfterLast('/').ifBlank { normalized }
                            onConfirm(normalized, label)
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = SkyAccent,
                    contentColor = Color(0xFF062030)
                )
            ) {
                Text("Ausschließen", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Abbrechen", color = MutedTextColor)
            }
        }
    )
}

@Composable
private fun StatusBadge(label: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            color = color,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold
        )
    }
}

private sealed interface TreePathResolution {
    data class Success(val path: String, val displayLabel: String) : TreePathResolution
    data object RootRejected : TreePathResolution
    data class UnsupportedProvider(val reason: String) : TreePathResolution
}

private fun resolveTreeExclusionUri(uri: Uri): TreePathResolution {
    val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        ?: return TreePathResolution.UnsupportedProvider(
            "Ordner-ID konnte vom Speicheranbieter nicht gelesen werden. Bitte Pfad manuell hinzufügen."
        )

    if (docId == "primary" || docId == "primary:") {
        return TreePathResolution.RootRejected
    }

    if (docId.startsWith("primary:")) {
        val relative = docId.removePrefix("primary:").trim('/')
        if (relative.isEmpty()) return TreePathResolution.RootRejected
        val normalizedRelative = relative.replace(Regex("/+"), "/")
        if (normalizedRelative.contains("..") || normalizedRelative.contains('\u0000')) {
            return TreePathResolution.UnsupportedProvider("Ungültiger Ordnerpfad: $docId")
        }
        val resolvedPath = "/storage/emulated/0/$normalizedRelative"
        val label = normalizedRelative.substringAfterLast('/').ifBlank { resolvedPath }
        return TreePathResolution.Success(path = resolvedPath, displayLabel = label)
    }

    return TreePathResolution.UnsupportedProvider(
        "Speicheranbieter ('$docId') wird für die Pfadauflösung nicht unterstützt. Bitte Pfad manuell hinzufügen."
    )
}

private fun scheduleFrequencyLabel(frequency: ScheduleFrequency): String = when (frequency) {
    ScheduleFrequency.OFF -> "Aus"
    ScheduleFrequency.DAILY -> "Täglich"
    ScheduleFrequency.WEEKLY -> "Wöchentlich"
}

private fun shizukuStatusLabel(state: ShizukuConnectionState): String = when (state) {
    ShizukuConnectionState.CONNECTED_READY -> "Verbunden"
    ShizukuConnectionState.PERMISSION_REQUIRED -> "Berechtigung offen"
    ShizukuConnectionState.BINDER_NOT_RUNNING -> "Dienst inaktiv"
    ShizukuConnectionState.NOT_INSTALLED -> "Nicht installiert"
    ShizukuConnectionState.UNSUPPORTED_VERSION -> "Version veraltet"
}

private fun fileTimestampNow(): String =
    SimpleDateFormat("yyyyMMdd-HHmm", Locale.GERMANY).format(Date())
