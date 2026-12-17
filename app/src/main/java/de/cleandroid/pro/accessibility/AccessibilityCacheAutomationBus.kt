package de.cleandroid.pro.accessibility

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Thread-safe process-wide coordinator between CleanDroidViewModel and
 * CleanDroidCacheAccessibilityService during an explicit Dry-Run-confirmed session.
 */
object AccessibilityCacheAutomationBus {

    enum class PackageOutcome {
        CLEARED,
        ALREADY_EMPTY,
        FAILED
    }

    data class AutomationSession(
        val planId: String,
        val packages: List<String>,
        val currentIndex: Int = 0,
        val clearedPackages: List<String> = emptyList(),
        val alreadyEmptyPackages: List<String> = emptyList(),
        val failedPackages: List<String> = emptyList(),
        val diagnosticLogs: List<String> = emptyList()
    ) {
        val currentPackage: String?
            get() = packages.getOrNull(currentIndex)
    }

    data class AutomationResult(
        val planId: String,
        val requestedPackages: List<String>,
        val clearedPackages: List<String>,
        val alreadyEmptyPackages: List<String>,
        val failedPackages: List<String>,
        val abortedByUser: Boolean = false,
        val diagnosticLogs: List<String> = emptyList()
    )

    private const val MAX_DIAGNOSTIC_LOGS = 60
    private val lock = Any()
    private val sessionStartListeners = CopyOnWriteArrayList<() -> Unit>()
    private var lastDiagnosticTrace: List<String> = emptyList()

    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

    private val _activeSession = MutableStateFlow<AutomationSession?>(null)
    val activeSession: StateFlow<AutomationSession?> = _activeSession.asStateFlow()

    private val _completedResults = MutableSharedFlow<AutomationResult>(extraBufferCapacity = 4)
    val completedResults: SharedFlow<AutomationResult> = _completedResults.asSharedFlow()

    fun setServiceConnected(connected: Boolean) {
        _serviceConnected.value = connected
        if (!connected) {
            abort(abortedByUser = true)
        }
    }

    fun isServiceConnected(): Boolean = _serviceConnected.value

    fun registerSessionStartListener(listener: () -> Unit) {
        if (!sessionStartListeners.contains(listener)) {
            sessionStartListeners.add(listener)
        }
    }

    fun unregisterSessionStartListener(listener: () -> Unit) {
        sessionStartListeners.remove(listener)
    }

    fun appendDiagnostic(message: String) {
        val trimmed = message.trim()
        if (trimmed.isEmpty()) return
        synchronized(lock) {
            if (lastDiagnosticTrace.size < MAX_DIAGNOSTIC_LOGS) {
                lastDiagnosticTrace = lastDiagnosticTrace + trimmed
            }
            val session = _activeSession.value ?: return
            if (session.diagnosticLogs.size >= MAX_DIAGNOSTIC_LOGS) return
            _activeSession.value = session.copy(
                diagnosticLogs = session.diagnosticLogs + trimmed
            )
        }
    }

    fun beginExternalDiagnosticTrace(startLine: String) {
        val trimmed = startLine.trim()
        synchronized(lock) {
            lastDiagnosticTrace = if (trimmed.isEmpty()) emptyList() else listOf(trimmed)
        }
    }

    fun getLastDiagnosticTrace(): List<String> = synchronized(lock) { lastDiagnosticTrace }

    fun startQueue(planId: String, packages: List<String>): Boolean {
        val cleanedPackages = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanedPackages.isEmpty()) return false
        synchronized(lock) {
            if (!_serviceConnected.value) return false
            lastDiagnosticTrace = listOf(
                "AUTO-START: plan=$planId, pkgs=${cleanedPackages.joinToString(",")}"
            )
            _activeSession.value = AutomationSession(
                planId = planId,
                packages = cleanedPackages,
                currentIndex = 0
            )
        }
        sessionStartListeners.forEach { listener ->
            runCatching { listener.invoke() }
        }
        return true
    }

    /**
     * Records the outcome for [packageName] and advances to the next package in the queue.
     * Returns the next package name, or `null` when the queue has completed (emitting [AutomationResult]).
     */
    fun recordPackageOutcome(packageName: String, outcome: PackageOutcome): String? {
        val emittedResult: AutomationResult?
        val nextPackage: String?
        synchronized(lock) {
            val session = _activeSession.value ?: return null
            val expectedPkg = session.currentPackage ?: return null
            if (packageName != expectedPkg) {
                return expectedPkg
            }

            val updatedCleared = if (outcome == PackageOutcome.CLEARED) {
                session.clearedPackages + packageName
            } else {
                session.clearedPackages
            }
            val updatedAlreadyEmpty = if (outcome == PackageOutcome.ALREADY_EMPTY) {
                session.alreadyEmptyPackages + packageName
            } else {
                session.alreadyEmptyPackages
            }
            val updatedFailed = if (outcome == PackageOutcome.FAILED) {
                session.failedPackages + packageName
            } else {
                session.failedPackages
            }

            val nextIndex = session.currentIndex + 1
            if (nextIndex < session.packages.size) {
                val updated = session.copy(
                    currentIndex = nextIndex,
                    clearedPackages = updatedCleared,
                    alreadyEmptyPackages = updatedAlreadyEmpty,
                    failedPackages = updatedFailed
                )
                _activeSession.value = updated
                nextPackage = updated.currentPackage
                emittedResult = null
            } else {
                _activeSession.value = null
                nextPackage = null
                emittedResult = AutomationResult(
                    planId = session.planId,
                    requestedPackages = session.packages,
                    clearedPackages = updatedCleared,
                    alreadyEmptyPackages = updatedAlreadyEmpty,
                    failedPackages = updatedFailed,
                    abortedByUser = false,
                    diagnosticLogs = session.diagnosticLogs
                )
            }
        }

        if (emittedResult != null) {
            _completedResults.tryEmit(emittedResult)
        }
        return nextPackage
    }

    fun abort(abortedByUser: Boolean = true) {
        val emittedResult: AutomationResult
        synchronized(lock) {
            val session = _activeSession.value ?: return
            _activeSession.value = null
            val recorded = (session.clearedPackages + session.alreadyEmptyPackages + session.failedPackages).toSet()
            val remaining = session.packages.filter { it !in recorded }
            emittedResult = AutomationResult(
                planId = session.planId,
                requestedPackages = session.packages,
                clearedPackages = session.clearedPackages,
                alreadyEmptyPackages = session.alreadyEmptyPackages,
                failedPackages = session.failedPackages + remaining,
                abortedByUser = abortedByUser,
                diagnosticLogs = session.diagnosticLogs
            )
        }
        _completedResults.tryEmit(emittedResult)
    }
}
