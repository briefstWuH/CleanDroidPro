package de.cleandroid.pro.accessibility

import java.util.Locale

data class UiNodeSnapshot(
    val id: Int,
    val text: String,
    val contentDescription: String,
    val viewIdResourceName: String,
    val isClickable: Boolean,
    val isEnabled: Boolean,
    val parentId: Int?,
    val subtreeTexts: List<String> = emptyList()
)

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
        "daten",
        "data"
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

    fun normalizeLabel(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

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

        for (node in nodes) {
            val matchesLabel = matchesAnyLabel(node, CLEAR_CACHE_LABELS)
            if (!matchesLabel) continue
            if (containsForbidden(node, CLEAR_CACHE_FORBIDDEN_SUBSTRINGS, includeSubtree = false)) {
                continue
            }

            val clickableTarget = findNearestClickable(node, nodesById, maxHops = 3) ?: continue
            if (containsForbidden(clickableTarget, CLEAR_CACHE_FORBIDDEN_SUBSTRINGS, includeSubtree = true)) {
                continue
            }

            return if (node.isEnabled && clickableTarget.isEnabled) {
                ClearCacheMatch.Clickable(clickableTarget.id)
            } else {
                ClearCacheMatch.DisabledAlreadyEmpty
            }
        }
        return ClearCacheMatch.NotFound
    }

    fun findStorageAndCacheRow(nodes: List<UiNodeSnapshot>): Int? {
        if (nodes.isEmpty()) return null
        // Never attempt clicking a "Speicher & Cache" title/header while already on the Storage screen.
        if (findClearCacheButton(nodes) !is ClearCacheMatch.NotFound) return null

        val nodesById = nodes.associateBy { it.id }
        return findStorageRowForLabelSet(nodes, nodesById, PREFERRED_STORAGE_ROW_LABELS)
            ?: findStorageRowForLabelSet(nodes, nodesById, FALLBACK_STORAGE_ROW_LABELS)
    }

    fun classifyScreen(nodes: List<UiNodeSnapshot>): SettingsScreenType = when {
        findClearCacheButton(nodes) !is ClearCacheMatch.NotFound -> SettingsScreenType.STORAGE_CACHE
        findStorageAndCacheRow(nodes) != null -> SettingsScreenType.APP_INFO
        else -> SettingsScreenType.UNKNOWN
    }

    private fun findStorageRowForLabelSet(
        nodes: List<UiNodeSnapshot>,
        nodesById: Map<Int, UiNodeSnapshot>,
        labels: Set<String>
    ): Int? {
        for (node in nodes) {
            if (!matchesAnyLabel(node, labels)) continue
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

    private fun matchesAnyLabel(node: UiNodeSnapshot, labels: Set<String>): Boolean {
        val normText = normalizeLabel(node.text)
        val normDesc = normalizeLabel(node.contentDescription)
        return (normText.isNotEmpty() && normText in labels) ||
            (normDesc.isNotEmpty() && normDesc in labels)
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
