package de.cleandroid.pro.accessibility

import java.util.Locale
import kotlin.math.abs

data class UiNodeSnapshot(
    val id: Int,
    val text: String,
    val contentDescription: String,
    val viewIdResourceName: String,
    val isClickable: Boolean,
    val isEnabled: Boolean,
    val parentId: Int?,
    val subtreeTexts: List<String> = emptyList(),
    val boundsLeft: Int = 0,
    val boundsTop: Int = 0,
    val boundsRight: Int = 0,
    val boundsBottom: Int = 0,
    val className: String = ""
) {
    val hasBounds: Boolean get() = boundsRight > boundsLeft && boundsBottom > boundsTop
    val centerX: Int get() = (boundsLeft + boundsRight) / 2
    val centerY: Int get() = (boundsTop + boundsBottom) / 2
    val width: Int get() = (boundsRight - boundsLeft).coerceAtLeast(0)
}

enum class SettingsScreenType {
    APP_INFO,
    STORAGE_CACHE,
    UNKNOWN
}

sealed class ClearCacheMatch {
    data class Clickable(val targetNodeId: Int) : ClearCacheMatch()
    data object DisabledAlreadyEmpty : ClearCacheMatch()
    data object NotFound : ClearCacheMatch()
}

/**
 * Pure, strictly guarded UI matcher for Android App Info & Storage/Cache Settings screens.
 *
 * Security invariants:
 * - Only matches exact allowlisted labels for "Speicher & Cache" and "Cache leeren".
 * - Rejects any target node (or clickable container subtree) containing destructive labels
 *   such as "Speicherinhalt löschen", "Clear storage", "Clear data", "Deinstallieren", etc.
 */
object CacheClearAccessibilityMatcher {

    private val PREFERRED_STORAGE_ROW_LABELS = setOf(
        "speicher & cache",
        "speicher und cache",
        "storage & cache",
        "storage and cache"
    )

    private val FALLBACK_STORAGE_ROW_LABELS = setOf(
        "speicher",
        "storage"
    )

    private val CLEAR_CACHE_LABELS = setOf(
        "cache leeren",
        "clear cache",
        "cache löschen"
    )

    private val STORAGE_ROW_FORBIDDEN_SUBSTRINGS = listOf(
        "löschen",
        "delete",
        "clear",
        "entfernen",
        "verwalten",
        "manage",
        "deinstall",
        "uninstall",
        "deaktiv",
        "disable",
        "beenden",
        "force",
        "archiv",
        "archive",
        "inhalt",
        "datennutzung",
        "data usage"
    )

    private val CLEAR_CACHE_FORBIDDEN_SUBSTRINGS = listOf(
        "speicherinhalt",
        "speicherplatz",
        "daten",
        "storage",
        "data",
        "verwalten",
        "manage",
        "deinstall",
        "uninstall",
        "deaktiv",
        "disable",
        "beenden",
        "force",
        "archiv",
        "archive"
    )

    private val COMPUTING_SUBSTRINGS = listOf(
        "wird berechnet",
        "berechnet",
        "computing",
        "calculating"
    )

    private val CACHE_ROW_LABELS = setOf(
        "cache"
    )

    private val METRIC_OTHER_HEADERS = listOf(
        "app-größe",
        "app größe",
        "app size",
        "nutzerdaten",
        "benutzerdaten",
        "user data",
        "insgesamt",
        "total",
        "media-auswahl"
    )

    private val STORAGE_METRICS_MARKERS = listOf(
        "belegter speicherplatz",
        "app-größe",
        "app größe",
        "nutzerdaten",
        "benutzerdaten",
        "storage used",
        "app size",
        "user data"
    )

    private val ZERO_BYTES_REGEX =
        Regex("^0([.,]0+)?\\s*(b|byte|bytes|kb|kib|mb|mib|gb|gib)$")

    private val NON_ZERO_BYTES_REGEX =
        Regex("^([1-9]\\d*([.,]\\d+)?|0[.,]0*[1-9]\\d*)\\s*(b|byte|bytes|kb|kib|mb|mib|gb|gib)$")

    fun normalizeLabel(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    private fun splitNormalizedLines(raw: String): List<String> =
        raw.split('\n', '\r')
            .map { normalizeLabel(it) }
            .filter { it.isNotEmpty() }

    fun isComputingStorage(nodes: List<UiNodeSnapshot>): Boolean {
        return nodes.any { node ->
            val normText = normalizeLabel(node.text)
            val normDesc = normalizeLabel(node.contentDescription)
            COMPUTING_SUBSTRINGS.any { token ->
                normText.contains(token) || normDesc.contains(token)
            }
        }
    }

    fun findClearCacheButton(nodes: List<UiNodeSnapshot>): ClearCacheMatch {
        if (nodes.isEmpty()) return ClearCacheMatch.NotFound
        val nodesById = nodes.associateBy { it.id }
        val childrenByParent = nodes.filter { it.parentId != null }.groupBy { it.parentId!! }

        val candidateLabels = nodes.filter { node ->
            matchesClearCacheLabel(node) &&
                !containsForbidden(node, CLEAR_CACHE_FORBIDDEN_SUBSTRINGS, includeSubtree = false)
        }
        if (candidateLabels.isEmpty()) return ClearCacheMatch.NotFound

        // Strategy 1: matched label itself or a safe clickable ancestor (standard Button / Row).
        for (node in candidateLabels) {
            val clickableTarget = findNearestClickable(node, nodesById, maxHops = 4) ?: continue
            if (containsForbidden(clickableTarget, CLEAR_CACHE_FORBIDDEN_SUBSTRINGS, includeSubtree = true)) {
                continue
            }
            return if (node.isEnabled && clickableTarget.isEnabled) {
                ClearCacheMatch.Clickable(clickableTarget.id)
            } else {
                ClearCacheMatch.DisabledAlreadyEmpty
            }
        }

        // Strategy 2: Material 3 Expressive dedicated container (self hop 0, or parent hop 1..2) holding 1 sibling/child clickable pill.
        for (node in candidateLabels) {
            var container: UiNodeSnapshot? = node
            var hop = 0
            while (container != null && hop <= 2) {
                if (!containsForbidden(container, CLEAR_CACHE_FORBIDDEN_SUBSTRINGS, includeSubtree = true)) {
                    val descendants = collectDescendants(container.id, childrenByParent)
                        .filter { it.id != node.id }
                    val safeClickablePills = descendants.filter { desc ->
                        desc.isClickable &&
                            !containsForbidden(desc, CLEAR_CACHE_FORBIDDEN_SUBSTRINGS, includeSubtree = true)
                    }
                    if (safeClickablePills.size == 1) {
                        val pill = safeClickablePills.single()
                        return if (node.isEnabled && pill.isEnabled) {
                            ClearCacheMatch.Clickable(pill.id)
                        } else {
                            ClearCacheMatch.DisabledAlreadyEmpty
                        }
                    }
                }
                container = container.parentId?.let { nodesById[it] }
                hop++
            }
        }

        // Strategy 3: Flat ConstraintLayout spatial match — clickable icon pill directly above "Cache leeren".
        val forbiddenNodesWithBounds = nodes.filter {
            it.hasBounds && containsForbidden(it, CLEAR_CACHE_FORBIDDEN_SUBSTRINGS, includeSubtree = false)
        }
        for (node in candidateLabels) {
            if (!node.hasBounds) continue
            val verticalBandForbidden = forbiddenNodesWithBounds.filter { fNode ->
                abs(fNode.centerY - node.centerY) <= 350
            }
            val maxAlignDelta = maxOf(node.width / 2 + 80, 180)
            fun isSpatiallyAlignedPill(pill: UiNodeSnapshot): Boolean =
                pill.id != node.id &&
                    pill.hasBounds &&
                    !containsForbidden(pill, CLEAR_CACHE_FORBIDDEN_SUBSTRINGS, includeSubtree = true) &&
                    (
                        (normalizeLabel(pill.text).isEmpty() && normalizeLabel(pill.contentDescription).isEmpty()) ||
                            matchesClearCacheLabel(pill)
                        ) &&
                    abs(pill.centerX - node.centerX) <= maxAlignDelta &&
                    pill.boundsTop < node.boundsTop &&
                    pill.boundsBottom <= node.boundsBottom &&
                    (node.boundsTop - pill.boundsBottom) <= 320 &&
                    verticalBandForbidden.all { fNode ->
                        abs(pill.centerX - fNode.centerX) >= 150 &&
                            abs(pill.centerX - node.centerX) + 100 < abs(pill.centerX - fNode.centerX)
                    }

            val spatialMatches = nodes.filter { pill -> pill.isClickable && isSpatiallyAlignedPill(pill) }
            if (spatialMatches.size == 1) {
                val pill = spatialMatches.single()
                return if (node.isEnabled && pill.isEnabled) {
                    ClearCacheMatch.Clickable(pill.id)
                } else {
                    ClearCacheMatch.DisabledAlreadyEmpty
                }
            }
            if (spatialMatches.isEmpty() && nodes.any { pill -> !pill.isEnabled && isSpatiallyAlignedPill(pill) }) {
                return ClearCacheMatch.DisabledAlreadyEmpty
            }
        }

        // Fallback: disabled Compose button or non-clickable disabled sibling pill in a safe container.
        for (node in candidateLabels) {
            if (!node.isEnabled &&
                !containsForbidden(node, CLEAR_CACHE_FORBIDDEN_SUBSTRINGS, includeSubtree = true)
            ) {
                return ClearCacheMatch.DisabledAlreadyEmpty
            }
            val directParent = node.parentId?.let { nodesById[it] }
            if (directParent != null &&
                !containsForbidden(directParent, CLEAR_CACHE_FORBIDDEN_SUBSTRINGS, includeSubtree = true)
            ) {
                val siblings = childrenByParent[directParent.id].orEmpty().filter { it.id != node.id }
                if (siblings.isNotEmpty() && siblings.all { !it.isClickable } && siblings.any { !it.isEnabled }) {
                    return ClearCacheMatch.DisabledAlreadyEmpty
                }
            }
        }

        return ClearCacheMatch.NotFound
    }

    fun parseDisplayedZeroBytes(raw: String): Boolean? {
        val norm = normalizeLabel(raw)
        if (norm.isEmpty()) return null
        return when {
            ZERO_BYTES_REGEX.matches(norm) -> true
            NON_ZERO_BYTES_REGEX.matches(norm) -> false
            else -> null
        }
    }

    /**
     * Reads the displayed "Cache" row byte value on the Settings Storage screen:
     * returns `true` for 0 B / 0 KB / 0,00 B, `false` for non-zero (e.g. 233 MB), or `null` if computing/absent.
     */
    fun readDisplayedCacheZero(nodes: List<UiNodeSnapshot>): Boolean? {
        if (nodes.isEmpty()) return null
        val nodesById = nodes.associateBy { it.id }
        val childrenByParent = nodes.filter { it.parentId != null }.groupBy { it.parentId!! }

        // 1. Compose-merged node: e.g. "Cache\n233 MB" or "Cache\n0 B"
        for (node in nodes) {
            val textLines = splitNormalizedLines(node.text)
            val descLines = splitNormalizedLines(node.contentDescription)
            val lines = when {
                textLines.firstOrNull() in CACHE_ROW_LABELS -> textLines
                descLines.firstOrNull() in CACHE_ROW_LABELS -> descLines
                else -> emptyList()
            }
            if (lines.size >= 2 &&
                lines.none { line -> METRIC_OTHER_HEADERS.any { header -> line.contains(header) } }
            ) {
                for (valueLine in lines.drop(1)) {
                    parseDisplayedZeroBytes(valueLine)?.let { return it }
                }
            }
        }

        // 2. Separate TextView("Cache") + sibling TextView("233 MB" / "0 B") in a row container
        for (node in nodes) {
            val isExactCacheLabel = normalizeLabel(node.text) in CACHE_ROW_LABELS ||
                normalizeLabel(node.contentDescription) in CACHE_ROW_LABELS
            if (!isExactCacheLabel) continue

            val parent = node.parentId?.let { nodesById[it] } ?: continue
            val siblings = childrenByParent[parent.id].orEmpty().filter { it.id != node.id }
            val candidateTexts = buildList {
                siblings.forEach { sib ->
                    if (sib.text.isNotBlank()) add(sib.text)
                    if (sib.contentDescription.isNotBlank()) add(sib.contentDescription)
                }
                addAll(parent.subtreeTexts)
            }

            val hasOtherRowHeader = candidateTexts.any { rawText ->
                val norm = normalizeLabel(rawText)
                METRIC_OTHER_HEADERS.any { header -> norm.contains(header) }
            }
            if (hasOtherRowHeader) continue

            for (rawValue in candidateTexts) {
                parseDisplayedZeroBytes(rawValue)?.let { return it }
            }
        }

        return null
    }

    private fun collectDescendants(
        rootId: Int,
        childrenByParent: Map<Int, List<UiNodeSnapshot>>
    ): List<UiNodeSnapshot> {
        val result = ArrayList<UiNodeSnapshot>()
        val queue = ArrayDeque<UiNodeSnapshot>()
        childrenByParent[rootId].orEmpty().forEach { queue.add(it) }
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            result.add(current)
            childrenByParent[current.id].orEmpty().forEach { queue.add(it) }
        }
        return result
    }

    fun findStorageAndCacheRow(nodes: List<UiNodeSnapshot>): Int? {
        if (nodes.isEmpty()) return null
        // Never attempt clicking a "Speicher & Cache" title/header while already on the Storage screen.
        if (findClearCacheButton(nodes) !is ClearCacheMatch.NotFound) return null

        val nodesById = nodes.associateBy { it.id }
        return findStorageRowForLabelSet(nodes, nodesById, PREFERRED_STORAGE_ROW_LABELS, allowPrefix = true)
            ?: findStorageRowForLabelSet(nodes, nodesById, FALLBACK_STORAGE_ROW_LABELS, allowPrefix = false)
    }

    fun classifyScreen(nodes: List<UiNodeSnapshot>): SettingsScreenType = when {
        findClearCacheButton(nodes) !is ClearCacheMatch.NotFound -> SettingsScreenType.STORAGE_CACHE
        findStorageAndCacheRow(nodes) != null -> SettingsScreenType.APP_INFO
        else -> SettingsScreenType.UNKNOWN
    }

    fun isStorageMetricsScreen(nodes: List<UiNodeSnapshot>): Boolean {
        if (nodes.isEmpty()) return false
        val matchedMarkers = HashSet<String>(4)
        for (node in nodes) {
            val combined = "${normalizeLabel(node.text)}\n${normalizeLabel(node.contentDescription)}"
            for (marker in STORAGE_METRICS_MARKERS) {
                if (combined.contains(marker)) {
                    matchedMarkers.add(marker)
                    if (matchedMarkers.size >= 2) return true
                }
            }
        }
        return false
    }

    fun isSafeClearCacheText(text: String, contentDescription: String = ""): Boolean {
        val normText = normalizeLabel(text)
        val normDesc = normalizeLabel(contentDescription)
        if (CLEAR_CACHE_FORBIDDEN_SUBSTRINGS.any { normText.contains(it) || normDesc.contains(it) }) {
            return false
        }
        if (normText in CLEAR_CACHE_LABELS || normDesc in CLEAR_CACHE_LABELS) {
            return true
        }
        return splitNormalizedLines(text).any { it in CLEAR_CACHE_LABELS } ||
            splitNormalizedLines(contentDescription).any { it in CLEAR_CACHE_LABELS }
    }

    private fun findStorageRowForLabelSet(
        nodes: List<UiNodeSnapshot>,
        nodesById: Map<Int, UiNodeSnapshot>,
        labels: Set<String>,
        allowPrefix: Boolean
    ): Int? {
        for (node in nodes) {
            if (!matchesStorageRowLabel(node, labels, allowPrefix)) continue
            if (containsForbidden(node, STORAGE_ROW_FORBIDDEN_SUBSTRINGS, includeSubtree = false)) {
                continue
            }

            val clickableTarget = findNearestClickable(node, nodesById, maxHops = 4) ?: continue
            if (!clickableTarget.isEnabled) continue
            if (containsForbidden(clickableTarget, STORAGE_ROW_FORBIDDEN_SUBSTRINGS, includeSubtree = true)) {
                continue
            }

            return clickableTarget.id
        }
        return null
    }

    private fun matchesClearCacheLabel(node: UiNodeSnapshot): Boolean {
        val fullText = normalizeLabel(node.text)
        val fullDesc = normalizeLabel(node.contentDescription)
        if ((fullText.isNotEmpty() && fullText in CLEAR_CACHE_LABELS) ||
            (fullDesc.isNotEmpty() && fullDesc in CLEAR_CACHE_LABELS)
        ) {
            return true
        }
        return splitNormalizedLines(node.text).any { it in CLEAR_CACHE_LABELS } ||
            splitNormalizedLines(node.contentDescription).any { it in CLEAR_CACHE_LABELS }
    }

    private fun matchesStorageRowLabel(
        node: UiNodeSnapshot,
        labels: Set<String>,
        allowPrefix: Boolean
    ): Boolean {
        val candidates = buildList {
            val fullText = normalizeLabel(node.text)
            val fullDesc = normalizeLabel(node.contentDescription)
            if (fullText.isNotEmpty()) add(fullText)
            if (fullDesc.isNotEmpty() && fullDesc != fullText) add(fullDesc)
            addAll(splitNormalizedLines(node.text))
            addAll(splitNormalizedLines(node.contentDescription))
        }
        for (candidate in candidates) {
            if (candidate in labels) return true
            if (allowPrefix) {
                for (label in labels) {
                    if (candidate.startsWith("$label ") ||
                        candidate.startsWith("$label,") ||
                        candidate.startsWith("$label:") ||
                        candidate.startsWith("$label·")
                    ) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun findNearestClickable(
        start: UiNodeSnapshot,
        nodesById: Map<Int, UiNodeSnapshot>,
        maxHops: Int
    ): UiNodeSnapshot? {
        var current: UiNodeSnapshot? = start
        var hops = 0
        while (current != null && hops <= maxHops) {
            if (current.isClickable) return current
            current = current.parentId?.let { nodesById[it] }
            hops++
        }
        return null
    }

    private fun containsForbidden(
        node: UiNodeSnapshot,
        forbiddenSubstrings: List<String>,
        includeSubtree: Boolean
    ): Boolean {
        val ownText = normalizeLabel(node.text)
        val ownDesc = normalizeLabel(node.contentDescription)
        if (forbiddenSubstrings.any { ownText.contains(it) || ownDesc.contains(it) }) {
            return true
        }
        if (includeSubtree) {
            for (rawSub in node.subtreeTexts) {
                val sub = normalizeLabel(rawSub)
                if (forbiddenSubstrings.any { sub.contains(it) }) {
                    return true
                }
            }
        }
        return false
    }
}
