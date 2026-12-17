package de.cleandroid.pro.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.usage.StorageStatsManager
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import de.cleandroid.pro.MainActivity
import de.cleandroid.pro.util.PermissionHelper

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

    private sealed interface FrameworkSearchResult {
        data class Clickable(val node: AccessibilityNodeInfo, val snapshot: UiNodeSnapshot) : FrameworkSearchResult
        data object Disabled : FrameworkSearchResult
        data object NotFound : FrameworkSearchResult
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
    private var retriedClickClear: Boolean = false
    private var dumpedStorageTreeForApp: Boolean = false
    private var sawStorageScreenForApp: Boolean = false
    private var preClickCacheBytes: Long? = null
    private var stableLowStatTicks: Int = 0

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
        retriedClickClear = false
        dumpedStorageTreeForApp = false
        sawStorageScreenForApp = false
        preClickCacheBytes = null
        stableLowStatTicks = 0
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
            retriedClickClear = false
            dumpedStorageTreeForApp = false
            sawStorageScreenForApp = false
            preClickCacheBytes = null
            stableLowStatTicks = 0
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
                if (CacheClearAccessibilityMatcher.isStorageMetricsScreen(snapshots)) {
                    if (!sawStorageScreenForApp) {
                        preClickCacheBytes = readCurrentCacheBytes(currentPkg)
                    }
                    sawStorageScreenForApp = true
                }

                when (val match = CacheClearAccessibilityMatcher.findClearCacheButton(snapshots)) {
                    is ClearCacheMatch.Clickable -> {
                        val target = nodeMap[match.targetNodeId]
                        val snap = snapshots.firstOrNull { it.id == match.targetNodeId }
                        val canActionClick = target != null && target.isEnabled &&
                            isNodeClickableOrAction(target)
                        if (canActionClick) {
                            clickClearTargetAndVerify(
                                currentPkg = currentPkg,
                                target = target!!,
                                snap = snap,
                                now = now,
                                viaLabel = "id=${match.targetNodeId}, cls=${snap?.className?.substringAfterLast('.')}, b=${snap?.boundsLeft}..${snap?.boundsRight}x${snap?.boundsTop}..${snap?.boundsBottom}"
                            )
                        } else {
                            scheduleProcess(RETRY_POLL_MS)
                        }
                    }

                    is ClearCacheMatch.DisabledAlreadyEmpty -> {
                        handleDisabledAlreadyEmpty(currentPkg, snapshots, now)
                    }

                    is ClearCacheMatch.NotFound -> {
                        when (val fwResult = findClearCacheViaFrameworkSearch(root)) {
                            is FrameworkSearchResult.Clickable -> {
                                clickClearTargetAndVerify(
                                    currentPkg = currentPkg,
                                    target = fwResult.node,
                                    snap = fwResult.snapshot,
                                    now = now,
                                    viaLabel = "Framework-Suche"
                                )
                                return
                            }
                            FrameworkSearchResult.Disabled -> {
                                handleDisabledAlreadyEmpty(currentPkg, snapshots, now)
                                return
                            }
                            FrameworkSearchResult.NotFound -> Unit
                        }

                        val onAppInfo = !sawStorageScreenForApp &&
                            CacheClearAccessibilityMatcher.findStorageAndCacheRow(snapshots) != null
                        if (sawStorageScreenForApp &&
                            CacheClearAccessibilityMatcher.findStorageAndCacheRow(snapshots) != null
                        ) {
                            AccessibilityCacheAutomationBus.appendDiagnostic(
                                "AUTO-BACK ($currentPkg): Nutzer hat Speicher-Menü verlassen – Abbruch"
                            )
                            cancelAllCallbacks()
                            resetPerAppState()
                            AccessibilityCacheAutomationBus.abort(abortedByUser = true)
                            return
                        }

                        val elapsedInStorage = now - storageScreenEnteredAtMs
                        if (sawStorageScreenForApp) {
                            val computing = CacheClearAccessibilityMatcher.isComputingStorage(snapshots)
                            val displayedZero = CacheClearAccessibilityMatcher.readDisplayedCacheZero(snapshots)
                            val liveCacheBytes = readCurrentCacheBytes(currentPkg)
                            val statZeroOrDropped = liveCacheBytes != null && (
                                liveCacheBytes <= VERIFIED_EMPTY_STAT_THRESHOLD_BYTES ||
                                    (
                                        preClickCacheBytes != null &&
                                            preClickCacheBytes!! >= SIGNIFICANT_CACHE_THRESHOLD_BYTES &&
                                            liveCacheBytes <= preClickCacheBytes!! / 10L
                                        )
                                )
                            if (statZeroOrDropped) {
                                stableLowStatTicks++
                            } else {
                                stableLowStatTicks = 0
                            }
                            if (elapsedInStorage >= TREE_DUMP_AFTER_MS &&
                                !computing &&
                                (displayedZero == true || (stableLowStatTicks >= 2 && displayedZero != false))
                            ) {
                                AccessibilityCacheAutomationBus.appendDiagnostic(
                                    "AUTO-VERIFIED ($currentPkg): Cache nach Tipp sicher leer (uiZero=$displayedZero, liveBytes=${liveCacheBytes ?: -1})"
                                )
                                advanceAfterOutcome(currentPkg, AccessibilityCacheAutomationBus.PackageOutcome.CLEARED)
                                return
                            }
                        }

                        if (sawStorageScreenForApp && elapsedInStorage >= GUIDED_MANUAL_WAIT_MS) {
                            if (!dumpedStorageTreeForApp) {
                                dumpedStorageTreeForApp = true
                                dumpActionButtonBandDiagnostic(root, nodeMap, snapshots)
                            }
                            advanceAfterOutcome(currentPkg, AccessibilityCacheAutomationBus.PackageOutcome.FAILED)
                            return
                        }

                        if (!onAppInfo && !dumpedStorageTreeForApp && elapsedInStorage >= TREE_DUMP_AFTER_MS) {
                            dumpedStorageTreeForApp = true
                            dumpActionButtonBandDiagnostic(root, nodeMap, snapshots)
                        }
                        if (onAppInfo && !retriedOpenStorage && elapsedInStorage >= RETRY_OPEN_STORAGE_MS) {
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
                val displayedZero = CacheClearAccessibilityMatcher.readDisplayedCacheZero(snapshots)
                val elapsedAfterClick = now - clickedClearAtMs
                val liveCacheBytes = readCurrentCacheBytes(currentPkg)

                val statZeroOrDropped = liveCacheBytes != null && (
                    liveCacheBytes <= VERIFIED_EMPTY_STAT_THRESHOLD_BYTES ||
                        (
                            preClickCacheBytes != null &&
                                preClickCacheBytes!! >= SIGNIFICANT_CACHE_THRESHOLD_BYTES &&
                                liveCacheBytes <= preClickCacheBytes!! / 10L
                            )
                    )
                if (statZeroOrDropped) {
                    stableLowStatTicks++
                } else {
                    stableLowStatTicks = 0
                }

                val buttonDisabledSettled = match is ClearCacheMatch.DisabledAlreadyEmpty &&
                    (displayedZero != false || elapsedAfterClick >= DISABLED_UI_REFRESH_GRACE_MS)

                val isConfirmedEmpty = !computing &&
                    elapsedAfterClick >= MIN_VERIFY_SETTLE_MS &&
                    (
                        displayedZero == true ||
                            buttonDisabledSettled ||
                            (stableLowStatTicks >= 2 && displayedZero != false)
                        )

                when {
                    isConfirmedEmpty -> {
                        AccessibilityCacheAutomationBus.appendDiagnostic(
                            "AUTO-VERIFIED ($currentPkg): Cache sicher leer (uiZero=$displayedZero, liveBytes=${liveCacheBytes ?: -1})"
                        )
                        advanceAfterOutcome(currentPkg, AccessibilityCacheAutomationBus.PackageOutcome.CLEARED)
                    }

                    elapsedAfterClick >= VERIFY_MAX_WAIT_MS -> {
                        val reduced = displayedZero == true ||
                            match is ClearCacheMatch.DisabledAlreadyEmpty ||
                            (preClickCacheBytes != null && liveCacheBytes != null && liveCacheBytes < preClickCacheBytes!!)
                        if (reduced) {
                            AccessibilityCacheAutomationBus.appendDiagnostic(
                                "AUTO-VERIFIED ($currentPkg): Cache reduziert (uiZero=$displayedZero, liveBytes=${liveCacheBytes ?: -1})"
                            )
                            advanceAfterOutcome(currentPkg, AccessibilityCacheAutomationBus.PackageOutcome.CLEARED)
                        } else {
                            AccessibilityCacheAutomationBus.appendDiagnostic(collectSanitizedWatchdogDiagnostic())
                            advanceAfterOutcome(currentPkg, AccessibilityCacheAutomationBus.PackageOutcome.FAILED)
                        }
                    }

                    !retriedClickClear &&
                        !computing &&
                        elapsedAfterClick >= RETRY_CLICK_AFTER_MS &&
                        match is ClearCacheMatch.Clickable &&
                        displayedZero != true -> {
                        val target = nodeMap[match.targetNodeId]
                        val snap = snapshots.firstOrNull { it.id == match.targetNodeId }
                        val gestured = snap != null && snap.hasBounds &&
                            dispatchVerifiedSingleTap(snap.centerX, snap.centerY)
                        if (gestured) {
                            retriedClickClear = true
                            clickedClearAtMs = now
                            AccessibilityCacheAutomationBus.appendDiagnostic(
                                "AUTO-RETRY ($currentPkg): Cache leeren per Gesture-Tap (${snap!!.centerX},${snap.centerY})"
                            )
                        } else if (target != null && target.isEnabled &&
                            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        ) {
                            retriedClickClear = true
                            clickedClearAtMs = now
                            AccessibilityCacheAutomationBus.appendDiagnostic(
                                "AUTO-RETRY ($currentPkg): Cache leeren erneut angetippt"
                            )
                        }
                        scheduleProcess(SHORT_POLL_MS)
                    }

                    else -> scheduleProcess(SHORT_POLL_MS)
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
            retriedClickClear = false
            dumpedStorageTreeForApp = false
            sawStorageScreenForApp = false
            preClickCacheBytes = null
            stableLowStatTicks = 0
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
            runCatching { activeRoot.refresh() }
            return activeRoot
        }
        val appWindows = runCatching { windows }.getOrNull().orEmpty()
        for (window in appWindows) {
            if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                val winRoot = runCatching { window.root }.getOrNull() ?: continue
                if (winRoot.packageName?.toString() == SETTINGS_PACKAGE) {
                    runCatching { winRoot.refresh() }
                    return winRoot
                }
            }
        }
        return null
    }

    private fun clickClearTargetAndVerify(
        currentPkg: String,
        target: AccessibilityNodeInfo,
        snap: UiNodeSnapshot?,
        now: Long,
        viaLabel: String
    ) {
        preClickCacheBytes = readCurrentCacheBytes(currentPkg)
        val actionClicked = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val clicked = if (actionClicked) {
            AccessibilityCacheAutomationBus.appendDiagnostic(
                "AUTO-STEP ($currentPkg): Cache leeren angetippt ($viaLabel)"
            )
            true
        } else if (snap != null && snap.hasBounds &&
            dispatchVerifiedSingleTap(snap.centerX, snap.centerY)
        ) {
            AccessibilityCacheAutomationBus.appendDiagnostic(
                "AUTO-STEP ($currentPkg): Cache leeren per Gesture-Tap (${snap.centerX},${snap.centerY}) ($viaLabel)"
            )
            true
        } else {
            false
        }

        if (clicked) {
            step = Step.VERIFY_CLEARED
            clickedClearAtMs = now
            retriedClickClear = false
            stableLowStatTicks = 0
            scheduleProcess(SHORT_POLL_MS)
        } else {
            scheduleProcess(RETRY_POLL_MS)
        }
    }

    private fun handleDisabledAlreadyEmpty(
        currentPkg: String,
        snapshots: List<UiNodeSnapshot>,
        now: Long
    ) {
        val computing = CacheClearAccessibilityMatcher.isComputingStorage(snapshots)
        val displayedZero = CacheClearAccessibilityMatcher.readDisplayedCacheZero(snapshots)
        val settled = !computing &&
            (now - storageScreenEnteredAtMs) >= EMPTY_SETTLE_MS &&
            displayedZero != false
        if (settled) {
            AccessibilityCacheAutomationBus.appendDiagnostic(
                "AUTO-VERIFIED ($currentPkg): Cache bereits leer (uiZero=$displayedZero)"
            )
            advanceAfterOutcome(currentPkg, AccessibilityCacheAutomationBus.PackageOutcome.ALREADY_EMPTY)
        } else {
            scheduleProcess(SHORT_POLL_MS)
        }
    }

    private fun isNodeClickableOrAction(node: AccessibilityNodeInfo): Boolean =
        node.isClickable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }

    private fun collectDirectNodeTexts(node: AccessibilityNodeInfo, maxChildDepth: Int = 2): List<String> {
        val texts = ArrayList<String>(6)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(node to 0)
        while (queue.isNotEmpty() && texts.size < 16) {
            val (cur, depth) = queue.removeFirst()
            cur.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { texts.add(it) }
            cur.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { texts.add(it) }
            if (depth < maxChildDepth) {
                for (i in 0 until cur.childCount) {
                    cur.getChild(i)?.let { queue.add(it to depth + 1) }
                }
            }
        }
        return texts
    }

    private fun findClearCacheViaFrameworkSearch(root: AccessibilityNodeInfo): FrameworkSearchResult {
        val byTextQueries = listOf("Cache leeren", "Clear cache", "Cache löschen")
        val textCandidates = ArrayList<AccessibilityNodeInfo>()
        for (query in byTextQueries) {
            runCatching { root.findAccessibilityNodeInfosByText(query) }
                .getOrNull()
                ?.let { textCandidates.addAll(it) }
        }
        val byIdCandidates = runCatching {
            root.findAccessibilityNodeInfosByViewId(SETTINGS_BUTTON2_VIEW_ID)
        }.getOrNull().orEmpty()

        for (candidate in textCandidates + byIdCandidates) {
            val ownText = candidate.text?.toString().orEmpty()
            val ownDesc = candidate.contentDescription?.toString().orEmpty()
            val directTexts = collectDirectNodeTexts(candidate, maxChildDepth = 2)
            val matchesSafeClear = CacheClearAccessibilityMatcher.isSafeClearCacheText(ownText, ownDesc) ||
                directTexts.any { CacheClearAccessibilityMatcher.isSafeClearCacheText(it) }
            if (!matchesSafeClear) continue

            val combinedForbiddenCheck = directTexts.joinToString("\n")
            if (!CacheClearAccessibilityMatcher.isSafeClearCacheText("Cache leeren", combinedForbiddenCheck)) {
                // Checks zero forbidden words across direct children (ignoring "Cache leeren" label check by passing a safe probe)
                continue
            }

            var resolvedClickable: AccessibilityNodeInfo? = null
            if (isNodeClickableOrAction(candidate)) {
                resolvedClickable = candidate
            } else {
                var parent = candidate.parent
                var hop = 1
                while (parent != null && hop <= 2) {
                    if (isNodeClickableOrAction(parent)) {
                        val parentTexts = collectDirectNodeTexts(parent, maxChildDepth = 2)
                        val parentSafe = parentTexts.all { t ->
                            val norm = CacheClearAccessibilityMatcher.normalizeLabel(t)
                            !norm.contains("speicherinhalt") &&
                                !norm.contains("speicherplatz") &&
                                !norm.contains("clear storage") &&
                                !norm.contains("clear data") &&
                                !norm.contains("daten löschen") &&
                                !norm.contains("verwalten")
                        }
                        if (parentSafe) {
                            resolvedClickable = parent
                        }
                        break
                    }
                    parent = parent.parent
                    hop++
                }
                if (resolvedClickable == null) {
                    val clickableChildren = (0 until candidate.childCount)
                        .mapNotNull { candidate.getChild(it) }
                        .filter { isNodeClickableOrAction(it) }
                    if (clickableChildren.size == 1) {
                        resolvedClickable = clickableChildren.single()
                    }
                }
            }

            val target = resolvedClickable
            if (target != null) {
                if (!candidate.isEnabled || !target.isEnabled) {
                    return FrameworkSearchResult.Disabled
                }
                val rect = Rect()
                target.getBoundsInScreen(rect)
                val snap = UiNodeSnapshot(
                    id = -1,
                    text = target.text?.toString().orEmpty(),
                    contentDescription = target.contentDescription?.toString().orEmpty(),
                    viewIdResourceName = target.viewIdResourceName.orEmpty(),
                    isClickable = true,
                    isEnabled = target.isEnabled,
                    parentId = null,
                    boundsLeft = rect.left,
                    boundsTop = rect.top,
                    boundsRight = rect.right,
                    boundsBottom = rect.bottom,
                    className = target.className?.toString().orEmpty()
                )
                return FrameworkSearchResult.Clickable(target, snap)
            } else if (!candidate.isEnabled) {
                return FrameworkSearchResult.Disabled
            }
        }
        return FrameworkSearchResult.NotFound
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
        val cacheNodes = snapshots
            .asSequence()
            .filter { snap ->
                snap.text.contains("cache", ignoreCase = true) ||
                    snap.contentDescription.contains("cache", ignoreCase = true)
            }
            .take(4)
            .joinToString("; ") { snap ->
                "id=${snap.id},p=${snap.parentId},cls=${snap.className.substringAfterLast('.')},clk=${snap.isClickable},en=${snap.isEnabled},b=${snap.boundsLeft}..${snap.boundsRight}x${snap.boundsTop}..${snap.boundsBottom}"
            }
        return "AUTO-TIMEOUT ($activePackageName): step=${step.name}, activePkg=$activePkg, screen=${screenType.name}, clickables=[$sampleLabels], cacheNodes=[$cacheNodes]"
    }

    private fun dumpActionButtonBandDiagnostic(
        root: AccessibilityNodeInfo,
        nodeMap: Map<Int, AccessibilityNodeInfo>,
        snapshots: List<UiNodeSnapshot>
    ) {
        val windowCount = runCatching { windows?.size ?: -1 }.getOrDefault(-1)
        val byTextCount = runCatching {
            root.findAccessibilityNodeInfosByText("Cache leeren")?.size ?: 0
        }.getOrDefault(-1)
        val byIdCount = runCatching {
            root.findAccessibilityNodeInfosByViewId(SETTINGS_BUTTON2_VIEW_ID)?.size ?: 0
        }.getOrDefault(-1)
        val recyclerId = snapshots.firstOrNull {
            it.viewIdResourceName.endsWith("recycler_view")
        }?.id

        val header = "SETTINGS-TREE ($activePackageName, STORAGE_NOT_FOUND): total=${snapshots.size}, wins=$windowCount, byTxt=$byTextCount, byBtn2=$byIdCount, screen=${CacheClearAccessibilityMatcher.classifyScreen(snapshots).name}"
        AccessibilityCacheAutomationBus.appendDiagnostic(header)

        snapshots
            .asSequence()
            .filter { snap ->
                val inActionBand = snap.hasBounds && snap.boundsTop < ACTION_BAND_MAX_Y && snap.boundsBottom > ACTION_BAND_MIN_Y
                val isRecyclerDirectChild = recyclerId != null && snap.parentId == recyclerId
                inActionBand ||
                    isRecyclerDirectChild ||
                    snap.isClickable ||
                    snap.text.isNotBlank() ||
                    snap.contentDescription.isNotBlank() ||
                    snap.viewIdResourceName.isNotBlank()
            }
            .take(30)
            .forEach { snap ->
                val nodeInfo = nodeMap[snap.id]
                val cc = nodeInfo?.childCount ?: -1
                val vis = nodeInfo?.isVisibleToUser ?: false
                val sens = runCatching { nodeInfo?.isAccessibilityDataSensitive }.getOrNull()
                val rawLabel = (snap.text.ifBlank { snap.contentDescription }).trim()
                    .replace(Regex("\\s+"), " ")
                    .take(36)
                val vid = snap.viewIdResourceName.substringAfterLast('/').take(24)
                val cls = snap.className.substringAfterLast('.').take(20)
                AccessibilityCacheAutomationBus.appendDiagnostic(
                    "N[${snap.id}->p${snap.parentId} cls=$cls cc=$cc clk=${snap.isClickable} en=${snap.isEnabled} vis=$vis sens=$sens b=${snap.boundsLeft},${snap.boundsTop},${snap.boundsRight},${snap.boundsBottom} vid=$vid txt='$rawLabel']"
                )
            }
    }

    private fun dispatchVerifiedSingleTap(centerX: Int, centerY: Int): Boolean {
        if (centerX < 0 || centerY < 0) return false
        return runCatching {
            val tapPath = Path().apply {
                moveTo(centerX.toFloat(), centerY.toFloat())
            }
            val stroke = GestureDescription.StrokeDescription(tapPath, 0L, GESTURE_TAP_DURATION_MS)
            val gesture = GestureDescription.Builder()
                .addStroke(stroke)
                .build()
            dispatchGesture(gesture, null, null)
        }.getOrDefault(false)
    }

    private fun readCurrentCacheBytes(packageName: String): Long? {
        if (!PermissionHelper.hasUsageStatsPermission(this)) return null
        val ssm = getSystemService(StorageStatsManager::class.java) ?: return null
        val user = Process.myUserHandle() ?: return null
        return runCatching {
            ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, packageName, user)
                .cacheBytes
                .coerceAtLeast(0L)
        }.getOrNull()
    }

    private fun captureTree(
        root: AccessibilityNodeInfo
    ): Pair<List<UiNodeSnapshot>, Map<Int, AccessibilityNodeInfo>> {
        val rawNodes = ArrayList<TempCapturedNode>(64)
        val nodeMap = HashMap<Int, AccessibilityNodeInfo>(64)
        val queue = ArrayDeque<Triple<AccessibilityNodeInfo, Int?, Int>>()
        queue.add(Triple(root, null, 0))
        val boundsRect = Rect()

        while (queue.isNotEmpty() && rawNodes.size < MAX_CAPTURE_NODES) {
            val (node, parentId, depth) = queue.removeFirst()
            val id = rawNodes.size
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            val viewId = node.viewIdResourceName.orEmpty()
            val cls = node.className?.toString().orEmpty()
            val isNodeClickable = node.isClickable ||
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
            node.getBoundsInScreen(boundsRect)
            rawNodes.add(
                TempCapturedNode(
                    id = id,
                    parentId = parentId,
                    text = text,
                    contentDescription = desc,
                    viewIdResourceName = viewId,
                    isClickable = isNodeClickable,
                    isEnabled = node.isEnabled,
                    boundsLeft = boundsRect.left,
                    boundsTop = boundsRect.top,
                    boundsRight = boundsRect.right,
                    boundsBottom = boundsRect.bottom,
                    className = cls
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
                val list = subtreeTextsByNode[anc.id]
                    ?: ArrayList<String>(4).also { subtreeTextsByNode[anc.id] = it }
                if (list.size < MAX_SUBTREE_TEXTS_PER_NODE && labelText.isNotEmpty()) {
                    list.add(labelText)
                }
                if (list.size < MAX_SUBTREE_TEXTS_PER_NODE && labelDesc.isNotEmpty() && labelDesc != labelText) {
                    list.add(labelDesc)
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
                subtreeTexts = subtreeTextsByNode[item.id].orEmpty(),
                boundsLeft = item.boundsLeft,
                boundsTop = item.boundsTop,
                boundsRight = item.boundsRight,
                boundsBottom = item.boundsBottom,
                className = item.className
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
        val isEnabled: Boolean,
        val boundsLeft: Int,
        val boundsTop: Int,
        val boundsRight: Int,
        val boundsBottom: Int,
        val className: String
    )

    companion object {
        private const val SETTINGS_PACKAGE = "com.android.settings"
        private const val SETTINGS_BUTTON2_VIEW_ID = "com.android.settings:id/button2"
        private const val ACTION_BAND_MIN_Y = 550
        private const val ACTION_BAND_MAX_Y = 940
        private const val MAX_CAPTURE_NODES = 600
        private const val MAX_CAPTURE_DEPTH = 32
        private const val MAX_SUBTREE_TEXTS_PER_NODE = 24
        private const val EVENT_DEBOUNCE_MS = 70L
        private const val NEXT_APP_SETTLE_MS = 300L
        private const val SHORT_POLL_MS = 350L
        private const val RETRY_POLL_MS = 450L
        private const val SCROLL_AFTER_MS = 900L
        private const val EMPTY_SETTLE_MS = 1_200L
        private const val RETRY_OPEN_STORAGE_MS = 1_500L
        private const val TREE_DUMP_AFTER_MS = 1_500L
        private const val GUIDED_MANUAL_WAIT_MS = 18_000L
        private const val MIN_VERIFY_SETTLE_MS = 600L
        private const val RETRY_CLICK_AFTER_MS = 2_000L
        private const val GESTURE_TAP_DURATION_MS = 55L
        private const val DISABLED_UI_REFRESH_GRACE_MS = 2_500L
        private const val VERIFY_MAX_WAIT_MS = 10_000L
        private const val PER_APP_TIMEOUT_MS = 24_000L
        private const val VERIFIED_EMPTY_STAT_THRESHOLD_BYTES = 64L * 1024L
        private const val SIGNIFICANT_CACHE_THRESHOLD_BYTES = 512L * 1024L
        private const val RETURN_CHECK_DELAY_MS = 450L
        private const val BACK_FALLBACK_STEP_MS = 250L
    }
}
