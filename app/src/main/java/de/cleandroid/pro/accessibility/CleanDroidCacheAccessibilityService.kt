package de.cleandroid.pro.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import de.cleandroid.pro.MainActivity

/**
 * Optional, strictly offline AccessibilityService scoped to `com.android.settings`.
 * Only acts during an active queue in [AccessibilityCacheAutomationBus] initiated from
 * an explicit Dry-Run-confirmed cleaning plan.
 */
class CleanDroidCacheAccessibilityService : AccessibilityService() {

    private enum class Step {
        IDLE,
        WAIT_APP_INFO,
        WAIT_STORAGE_SCREEN,
        VERIFY_CLEARED
    }

    private val handler = Handler(Looper.getMainLooper())

    private var activePlanId: String? = null
    private var activeAppIndex: Int = -1
    private var activePackageName: String? = null
    private var step: Step = Step.IDLE
    private var appStartedAtMs: Long = 0L
    private var storageScreenEnteredAtMs: Long = 0L
    private var clickedClearAtMs: Long = 0L
    private var scrolledOnce: Boolean = false
    private var retriedOpenStorage: Boolean = false

    private val processRunnable = Runnable { processCurrentWindow() }

    private val sessionStartListener: () -> Unit = {
        handler.post { processCurrentWindow() }
    }

    private val watchdogRunnable = Runnable {
        val session = AccessibilityCacheAutomationBus.activeSession.value ?: return@Runnable
        val pkg = session.currentPackage ?: return@Runnable
        if (session.planId == activePlanId && pkg == activePackageName) {
            AccessibilityCacheAutomationBus.appendDiagnostic(collectSanitizedWatchdogDiagnostic())
            advanceAfterOutcome(pkg, AccessibilityCacheAutomationBus.PackageOutcome.FAILED)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityCacheAutomationBus.registerSessionStartListener(sessionStartListener)
        AccessibilityCacheAutomationBus.setServiceConnected(true)
        if (AccessibilityCacheAutomationBus.activeSession.value != null) {
            handler.post { processCurrentWindow() }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (AccessibilityCacheAutomationBus.activeSession.value == null) return
        scheduleProcess(EVENT_DEBOUNCE_MS)
    }

    override fun onInterrupt() {
        cancelAllCallbacks()
        resetPerAppState()
        AccessibilityCacheAutomationBus.abort(abortedByUser = true)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AccessibilityCacheAutomationBus.unregisterSessionStartListener(sessionStartListener)
        cancelAllCallbacks()
        resetPerAppState()
        AccessibilityCacheAutomationBus.setServiceConnected(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AccessibilityCacheAutomationBus.unregisterSessionStartListener(sessionStartListener)
        cancelAllCallbacks()
        resetPerAppState()
        AccessibilityCacheAutomationBus.setServiceConnected(false)
        super.onDestroy()
    }

    private fun scheduleProcess(delayMs: Long) {
        handler.removeCallbacks(processRunnable)
        handler.postDelayed(processRunnable, delayMs)
    }

    private fun cancelAllCallbacks() {
        handler.removeCallbacksAndMessages(null)
    }

    private fun resetPerAppState() {
        activePlanId = null
        activeAppIndex = -1
        activePackageName = null
        step = Step.IDLE
        appStartedAtMs = 0L
        storageScreenEnteredAtMs = 0L
        clickedClearAtMs = 0L
        scrolledOnce = false
        retriedOpenStorage = false
    }

    private fun beginAppWatchdog() {
        handler.removeCallbacks(watchdogRunnable)
        handler.postDelayed(watchdogRunnable, PER_APP_TIMEOUT_MS)
    }

    private fun processCurrentWindow() {
        val session = AccessibilityCacheAutomationBus.activeSession.value ?: run {
            cancelAllCallbacks()
            resetPerAppState()
            return
        }
        val currentPkg = session.currentPackage ?: return

        if (session.planId != activePlanId ||
            session.currentIndex != activeAppIndex ||
            currentPkg != activePackageName
        ) {
            activePlanId = session.planId
            activeAppIndex = session.currentIndex
            activePackageName = currentPkg
            step = Step.WAIT_APP_INFO
            appStartedAtMs = SystemClock.elapsedRealtime()
            storageScreenEnteredAtMs = 0L
            clickedClearAtMs = 0L
            scrolledOnce = false
            retriedOpenStorage = false
            beginAppWatchdog()
        }

        val root = findSettingsRootWindow() ?: run {
            scheduleProcess(RETRY_POLL_MS)
            return
        }

        val now = SystemClock.elapsedRealtime()
        val (snapshots, nodeMap) = captureTree(root)

        when (step) {
            Step.IDLE -> Unit

            Step.WAIT_APP_INFO -> {
                if (activeAppIndex > 0 && (now - appStartedAtMs) < NEXT_APP_SETTLE_MS) {
                    scheduleProcess(NEXT_APP_SETTLE_MS - (now - appStartedAtMs))
                    return
                }

                if (CacheClearAccessibilityMatcher.classifyScreen(snapshots) == SettingsScreenType.STORAGE_CACHE) {
                    step = Step.WAIT_STORAGE_SCREEN
                    storageScreenEnteredAtMs = now
                    scheduleProcess(SHORT_POLL_MS)
                    return
                }

                val storageRowId = CacheClearAccessibilityMatcher.findStorageAndCacheRow(snapshots)
                if (storageRowId != null) {
                    val clicked = nodeMap[storageRowId]?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                    if (clicked) {
                        AccessibilityCacheAutomationBus.appendDiagnostic("AUTO-STEP ($currentPkg): Speicher & Cache angetippt")
                        step = Step.WAIT_STORAGE_SCREEN
                        storageScreenEnteredAtMs = now
                        scheduleProcess(SHORT_POLL_MS)
                    } else {
                        scheduleProcess(RETRY_POLL_MS)
                    }
                } else if (!scrolledOnce && (now - appStartedAtMs) >= SCROLL_AFTER_MS) {
                    scrolledOnce = true
                    findFirstScrollableNode(root)?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    scheduleProcess(SHORT_POLL_MS)
                } else {
                    scheduleProcess(RETRY_POLL_MS)
                }
            }

            Step.WAIT_STORAGE_SCREEN -> {
                when (val match = CacheClearAccessibilityMatcher.findClearCacheButton(snapshots)) {
                    is ClearCacheMatch.Clickable -> {
                        val target = nodeMap[match.targetNodeId]
                        if (target != null && target.isEnabled &&
                            (target.isClickable || target.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) &&
                            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        ) {
                            AccessibilityCacheAutomationBus.appendDiagnostic("AUTO-STEP ($currentPkg): Cache leeren angetippt")
                            step = Step.VERIFY_CLEARED
                            clickedClearAtMs = now
                            scheduleProcess(SHORT_POLL_MS)
                        } else {
                            scheduleProcess(RETRY_POLL_MS)
                        }
                    }

                    is ClearCacheMatch.DisabledAlreadyEmpty -> {
                        val computing = CacheClearAccessibilityMatcher.isComputingStorage(snapshots)
                        val settled = !computing && (now - storageScreenEnteredAtMs) >= EMPTY_SETTLE_MS
                        if (settled) {
                            advanceAfterOutcome(currentPkg, AccessibilityCacheAutomationBus.PackageOutcome.ALREADY_EMPTY)
                        } else {
                            scheduleProcess(SHORT_POLL_MS)
                        }
                    }

                    is ClearCacheMatch.NotFound -> {
                        val onAppInfo = CacheClearAccessibilityMatcher.findStorageAndCacheRow(snapshots) != null
                        if (onAppInfo && !retriedOpenStorage && (now - storageScreenEnteredAtMs) >= RETRY_OPEN_STORAGE_MS) {
                            retriedOpenStorage = true
                            step = Step.WAIT_APP_INFO
                            scheduleProcess(EVENT_DEBOUNCE_MS)
                        } else {
                            scheduleProcess(SHORT_POLL_MS)
                        }
                    }
                }
            }

            Step.VERIFY_CLEARED -> {
                val match = CacheClearAccessibilityMatcher.findClearCacheButton(snapshots)
                val computing = CacheClearAccessibilityMatcher.isComputingStorage(snapshots)
                val verifiedEmpty = match is ClearCacheMatch.DisabledAlreadyEmpty && !computing
                val elapsedAfterClick = now - clickedClearAtMs
                if (verifiedEmpty || elapsedAfterClick >= VERIFY_AFTER_CLICK_MS) {
                    advanceAfterOutcome(currentPkg, AccessibilityCacheAutomationBus.PackageOutcome.CLEARED)
                } else {
                    scheduleProcess(SHORT_POLL_MS)
                }
            }
        }
    }

    private fun advanceAfterOutcome(
        packageName: String,
        outcome: AccessibilityCacheAutomationBus.PackageOutcome
    ) {
        handler.removeCallbacks(processRunnable)
        handler.removeCallbacks(watchdogRunnable)

        val nextPkg = AccessibilityCacheAutomationBus.recordPackageOutcome(packageName, outcome)
        if (nextPkg != null) {
            activeAppIndex += 1
            activePackageName = nextPkg
            step = Step.WAIT_APP_INFO
            appStartedAtMs = SystemClock.elapsedRealtime()
            storageScreenEnteredAtMs = 0L
            clickedClearAtMs = 0L
            scrolledOnce = false
            retriedOpenStorage = false
            beginAppWatchdog()

            runCatching {
                val intent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$nextPkg")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                startActivity(intent)
            }.onFailure {
                advanceAfterOutcome(nextPkg, AccessibilityCacheAutomationBus.PackageOutcome.FAILED)
            }
        } else {
            resetPerAppState()
            returnToCleanDroidPro()
        }
    }

    private fun returnToCleanDroidPro() {
        val launchedMain = runCatching {
            val intent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            startActivity(intent)
            true
        }.getOrDefault(false)

        if (!launchedMain) {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
        // Fallback: if background activity launch is blocked by OEM/OS policy, back out of Settings screens.
        handler.postDelayed({
            if (rootInActiveWindow?.packageName?.toString() == SETTINGS_PACKAGE) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                handler.postDelayed({
                    if (rootInActiveWindow?.packageName?.toString() == SETTINGS_PACKAGE) {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    }
                }, BACK_FALLBACK_STEP_MS)
            }
        }, RETURN_CHECK_DELAY_MS)
    }

    private fun findSettingsRootWindow(): AccessibilityNodeInfo? {
        val activeRoot = rootInActiveWindow
        if (activeRoot?.packageName?.toString() == SETTINGS_PACKAGE) {
            return activeRoot
        }
        val appWindows = runCatching { windows }.getOrNull().orEmpty()
        for (window in appWindows) {
            if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                val winRoot = runCatching { window.root }.getOrNull() ?: continue
                if (winRoot.packageName?.toString() == SETTINGS_PACKAGE) {
                    return winRoot
                }
            }
        }
        return null
    }

    private fun collectSanitizedWatchdogDiagnostic(): String {
        val activePkg = rootInActiveWindow?.packageName?.toString() ?: "null"
        val settingsRoot = findSettingsRootWindow()
            ?: return "AUTO-TIMEOUT ($activePackageName): step=${step.name}, activePkg=$activePkg, settingsWindow=none"
        val (snapshots, _) = captureTree(settingsRoot)
        val screenType = CacheClearAccessibilityMatcher.classifyScreen(snapshots)
        val sampleLabels = snapshots
            .asSequence()
            .filter { it.isClickable }
            .mapNotNull { snap ->
                val label = (snap.text.ifBlank { snap.contentDescription }).trim()
                    .replace(Regex("\\s+"), " ")
                if (label.isEmpty()) null else label.take(32)
            }
            .distinct()
            .take(8)
            .joinToString(" | ")
        return "AUTO-TIMEOUT ($activePackageName): step=${step.name}, activePkg=$activePkg, screen=${screenType.name}, clickables=[$sampleLabels]"
    }

    private fun captureTree(
        root: AccessibilityNodeInfo
    ): Pair<List<UiNodeSnapshot>, Map<Int, AccessibilityNodeInfo>> {
        val rawNodes = ArrayList<TempCapturedNode>(64)
        val nodeMap = HashMap<Int, AccessibilityNodeInfo>(64)
        val queue = ArrayDeque<Triple<AccessibilityNodeInfo, Int?, Int>>()
        queue.add(Triple(root, null, 0))

        while (queue.isNotEmpty() && rawNodes.size < MAX_CAPTURE_NODES) {
            val (node, parentId, depth) = queue.removeFirst()
            val id = rawNodes.size
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            val viewId = node.viewIdResourceName.orEmpty()
            val isNodeClickable = node.isClickable ||
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
            rawNodes.add(
                TempCapturedNode(
                    id = id,
                    parentId = parentId,
                    text = text,
                    contentDescription = desc,
                    viewIdResourceName = viewId,
                    isClickable = isNodeClickable,
                    isEnabled = node.isEnabled
                )
            )
            nodeMap[id] = node

            if (depth < MAX_CAPTURE_DEPTH) {
                val childCount = node.childCount
                for (i in 0 until childCount) {
                    val child = node.getChild(i) ?: continue
                    queue.add(Triple(child, id, depth + 1))
                }
            }
        }

        val subtreeTextsByNode = Array<MutableList<String>?>(rawNodes.size) { null }
        for (item in rawNodes) {
            val labelText = item.text.trim()
            val labelDesc = item.contentDescription.trim()
            if (labelText.isEmpty() && labelDesc.isEmpty()) continue

            var ancId = item.parentId
            var hops = 0
            while (ancId != null && hops < MAX_CAPTURE_DEPTH) {
                val anc = rawNodes[ancId]
                if (anc.isClickable) {
                    val list = subtreeTextsByNode[anc.id]
                        ?: ArrayList<String>(4).also { subtreeTextsByNode[anc.id] = it }
                    if (labelText.isNotEmpty()) list.add(labelText)
                    if (labelDesc.isNotEmpty() && labelDesc != labelText) list.add(labelDesc)
                }
                ancId = anc.parentId
                hops++
            }
        }

        val snapshots = rawNodes.map { item ->
            UiNodeSnapshot(
                id = item.id,
                text = item.text,
                contentDescription = item.contentDescription,
                viewIdResourceName = item.viewIdResourceName,
                isClickable = item.isClickable,
                isEnabled = item.isEnabled,
                parentId = item.parentId,
                subtreeTexts = subtreeTextsByNode[item.id].orEmpty()
            )
        }
        return snapshots to nodeMap
    }

    private fun findFirstScrollableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_CAPTURE_NODES) {
            val (node, depth) = queue.removeFirst()
            visited++
            if (node.isScrollable && node.isEnabled) {
                return node
            }
            if (depth < MAX_CAPTURE_DEPTH) {
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it to depth + 1) }
                }
            }
        }
        return null
    }

    private data class TempCapturedNode(
        val id: Int,
        val parentId: Int?,
        val text: String,
        val contentDescription: String,
        val viewIdResourceName: String,
        val isClickable: Boolean,
        val isEnabled: Boolean
    )

    companion object {
        private const val SETTINGS_PACKAGE = "com.android.settings"
        private const val MAX_CAPTURE_NODES = 300
        private const val MAX_CAPTURE_DEPTH = 14
        private const val EVENT_DEBOUNCE_MS = 70L
        private const val NEXT_APP_SETTLE_MS = 300L
        private const val SHORT_POLL_MS = 350L
        private const val RETRY_POLL_MS = 450L
        private const val SCROLL_AFTER_MS = 900L
        private const val EMPTY_SETTLE_MS = 1_200L
        private const val RETRY_OPEN_STORAGE_MS = 1_500L
        private const val VERIFY_AFTER_CLICK_MS = 1_100L
        private const val PER_APP_TIMEOUT_MS = 7_500L
        private const val RETURN_CHECK_DELAY_MS = 450L
        private const val BACK_FALLBACK_STEP_MS = 250L
    }
}
