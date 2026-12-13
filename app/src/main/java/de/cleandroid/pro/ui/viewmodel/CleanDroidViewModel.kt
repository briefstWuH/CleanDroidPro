package de.cleandroid.pro.ui.viewmodel

import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import de.cleandroid.pro.CleanDroidApplication
import de.cleandroid.pro.data.local.CleanDroidSettings
import de.cleandroid.pro.data.local.CleaningHistoryEntity
import de.cleandroid.pro.data.local.ExclusionRuleEntity
import de.cleandroid.pro.domain.cleaner.CacheCleanerGateway
import de.cleandroid.pro.domain.cleaner.CleaningOrchestrator
import de.cleandroid.pro.domain.cleaner.StorageMeter
import de.cleandroid.pro.domain.model.CleaningExecutionReport
import de.cleandroid.pro.domain.model.DiagnosticCheck
import de.cleandroid.pro.domain.model.DryRunPlan
import de.cleandroid.pro.domain.model.FullScanResult
import de.cleandroid.pro.domain.model.ScheduleFrequency
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.domain.scanner.ScanProgress
import de.cleandroid.pro.util.PermissionHelper
import de.cleandroid.pro.worker.ScheduledCleanWorker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CleanDroidUiState(
    val isScanning: Boolean = false,
    val scanProgress: ScanProgress = ScanProgress("Bereit für Speicheranalyse", 0f),
    val scanResult: FullScanResult? = null,
    val pendingDryRunPlan: DryRunPlan? = null,
    val isCleaning: Boolean = false,
    val cleaningStatusText: String = "",
    val lastReport: CleaningExecutionReport? = null,
    val diagnosticChecks: List<DiagnosticCheck> = emptyList(),
    val isRunningDiagnostics: Boolean = false,
    val statusMessage: String? = null
)

class CleanDroidViewModel(
    private val app: CleanDroidApplication
) : ViewModel() {

    private val _uiState = MutableStateFlow(CleanDroidUiState())
    val uiState: StateFlow<CleanDroidUiState> = _uiState.asStateFlow()

    val shizukuState: StateFlow<ShizukuConnectionState> = app.shizukuBridge.connectionState

    val history: StateFlow<List<CleaningHistoryEntity>> = app.database.historyDao()
        .observeAllHistory()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val totalFreedBytes: StateFlow<Long> = app.database.historyDao()
        .observeTotalFreedBytes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    val exclusions: StateFlow<List<ExclusionRuleEntity>> = app.database.exclusionDao()
        .observeAllRules()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val settings: StateFlow<CleanDroidSettings> = app.settingsRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CleanDroidSettings())

    private val orchestrator = CleaningOrchestrator(
        cacheGateway = object : CacheCleanerGateway {
            override fun currentShizukuState(): ShizukuConnectionState = app.shizukuBridge.refreshConnectionState()
            override suspend fun clearAppCacheOnly(
                packageName: String,
                excludedPackages: Set<String>,
                managedProfilePackages: Set<String>
            ): Pair<Boolean, String> {
                val res = app.shizukuBridge.clearPackageCacheOnly(packageName, excludedPackages, managedProfilePackages)
                return res.success to res.output
            }
        },
        storageMeter = object : StorageMeter {
            override fun availableBytes(): Long = app.scannerEngine.measureAvailableDataBytes()
        },
        allowedStorageRoot = Environment.getExternalStorageDirectory()
    )

    init {
        startFullScan()
        runDiagnostics()
    }

    fun startFullScan() {
        if (_uiState.value.isScanning) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isScanning = true,
                    scanProgress = ScanProgress("Starte Speicheranalyse…", 0.02f),
                    statusMessage = null
                )
            }
            val currentExclusions = app.database.exclusionDao().getAllRulesSnapshot()
            val excludedPkgs = currentExclusions.filter { it.ruleType == "PACKAGE" }.map { it.targetValue }.toSet()
            val excludedPaths = currentExclusions.filter { it.ruleType == "PATH" }.map { it.targetValue }.toSet()
            val currentSettings = app.settingsRepository.currentSettings()

            val result = app.scannerEngine.runFullScan(
                excludedPackages = excludedPkgs,
                excludedPaths = excludedPaths,
                largeFileThresholdBytes = currentSettings.largeFileThresholdMb * 1024L * 1024L,
                oldApkDaysThreshold = currentSettings.oldApkDaysThreshold,
                excludeWorkProfile = currentSettings.excludeWorkProfileByDefault,
                onProgress = { progress ->
                    _uiState.update { it.copy(scanProgress = progress) }
                }
            )
            _uiState.update { it.copy(isScanning = false, scanResult = result) }
        }
    }

    fun prepareSafeOneClickDryRun() {
        val scan = _uiState.value.scanResult ?: return
        viewModelScope.launch {
            val rules = app.database.exclusionDao().getAllRulesSnapshot()
            val excludedPkgs = rules.filter { it.ruleType == "PACKAGE" }.map { it.targetValue }.toSet()
            val excludedPaths = rules.filter { it.ruleType == "PATH" }.map { it.targetValue }.toSet()

            val plan = orchestrator.buildSafeDryRunPlan(
                apps = scan.apps,
                files = scan.files,
                excludedPackages = excludedPkgs,
                excludedPaths = excludedPaths,
                includeAppCaches = true
            )
            _uiState.update { it.copy(pendingDryRunPlan = plan) }
        }
    }

    fun dismissDryRun() {
        _uiState.update { it.copy(pendingDryRunPlan = null) }
    }

    fun confirmAndExecuteDryRun() {
        val plan = _uiState.value.pendingDryRunPlan ?: return
        val scan = _uiState.value.scanResult ?: return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    pendingDryRunPlan = null,
                    isCleaning = true,
                    cleaningStatusText = "Dry-Run bestätigt – sichere Bereinigung läuft…"
                )
            }
            val rules = app.database.exclusionDao().getAllRulesSnapshot()
            val excludedPkgs = rules.filter { it.ruleType == "PACKAGE" }.map { it.targetValue }.toSet()
            val excludedPaths = rules.filter { it.ruleType == "PATH" }.map { it.targetValue }.toSet()
            val managedPkgs = scan.apps.filter { it.isWorkProfileOrManaged }.map { it.packageName }.toSet()

            val report = orchestrator.executeReviewedPlan(
                plan = plan.copy(dryRunReviewed = true),
                excludedPackages = excludedPkgs,
                excludedPaths = excludedPaths,
                managedProfilePackages = managedPkgs,
                onStepProgress = { done, total, label ->
                    _uiState.update {
                        it.copy(cleaningStatusText = "Bereinige ($done/$total): $label")
                    }
                }
            )

            app.database.historyDao().insert(
                CleaningHistoryEntity(
                    timestampMillis = report.finishedAtMillis,
                    triggerSource = "MANUAL_ONE_CLICK",
                    measuredFreedBytes = report.measuredFreedBytes,
                    estimatedFreedBytes = report.estimatedFreedBytes,
                    itemsCleanedCount = report.succeededCount,
                    shizukuUsed = plan.usesShizuku,
                    dryRunVerified = true,
                    summary = report.summary
                )
            )

            if (settings.value.notificationsEnabled && PermissionHelper.hasNotificationPermission(app)) {
                ScheduledCleanWorker.postCompletionNotification(app, report.measuredFreedBytes, report.succeededCount)
            }

            _uiState.update {
                it.copy(
                    isCleaning = false,
                    lastReport = report,
                    statusMessage = report.summary
                )
            }
            startFullScan()
        }
    }

    fun addExclusion(targetValue: String, ruleType: String, displayLabel: String) {
        val clean = targetValue.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            app.database.exclusionDao().upsert(
                ExclusionRuleEntity(
                    targetValue = clean,
                    ruleType = ruleType,
                    displayLabel = displayLabel.ifBlank { clean },
                    addedAtMillis = System.currentTimeMillis()
                )
            )
            startFullScan()
        }
    }

    fun removeExclusion(targetValue: String) {
        viewModelScope.launch {
            app.database.exclusionDao().deleteByTarget(targetValue)
            startFullScan()
        }
    }

    fun updateSchedule(frequency: ScheduleFrequency) {
        viewModelScope.launch {
            app.settingsRepository.setScheduleFrequency(frequency)
            ScheduledCleanWorker.schedule(app, frequency)
        }
    }

    fun updateNotifications(enabled: Boolean) {
        viewModelScope.launch {
            app.settingsRepository.setNotificationsEnabled(enabled)
        }
    }

    fun requestShizukuPermission() {
        app.shizukuBridge.requestPermission()
    }

    fun refreshShizukuState() {
        app.shizukuBridge.refreshConnectionState()
        runDiagnostics()
    }

    fun runDiagnostics() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningDiagnostics = true) }
            val checks = app.diagnosticsEngine.runAllChecks()
            _uiState.update { it.copy(isRunningDiagnostics = false, diagnosticChecks = checks) }
        }
    }
}

class CleanDroidViewModelFactory(
    private val app: CleanDroidApplication
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return CleanDroidViewModel(app) as T
    }
}
