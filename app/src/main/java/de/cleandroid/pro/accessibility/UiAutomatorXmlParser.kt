package de.cleandroid.pro.accessibility

import java.util.Locale
import kotlin.math.abs

data class RectBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val isValid: Boolean get() = right > left && bottom > top
    fun contains(x: Int, y: Int): Boolean = isValid && x in left..right && y in top..bottom
}

data class UiAutomatorTree(
    val activePackage: String,
    val nodes: List<UiNodeSnapshot>,
    val rootBounds: RectBounds?,
    val nodePackages: Map<Int, String>
)

data class UiAutomatorCacheState(
    val activePackage: String,
    val isComputing: Boolean,
    val displayedCacheZero: Boolean?,
    val clearButtonState: String
)

sealed interface UiAutomatorTapDecision {
    data class Tap(
        val x: Int,
        val y: Int,
        val label: String,
        val bounds: String
    ) : UiAutomatorTapDecision

    data object AlreadyOnStorage : UiAutomatorTapDecision
    data object AlreadyEmpty : UiAutomatorTapDecision
    data class WrongPackage(val detectedPackage: String) : UiAutomatorTapDecision
    data class SafetyRejected(val reason: String) : UiAutomatorTapDecision
    data class NotFound(val diagnostic: String) : UiAutomatorTapDecision
}

/**
 * Pure-Kotlin parser and strict safety selector for `uiautomator dump` XML trees.
 * Avoids `javax.xml.parsers` so it works identically on Android ART and JVM unit tests
 * without Apache-specific parser flags, while rejecting DOCTYPE / ENTITY payloads up front.
 */
object UiAutomatorXmlParser {

    const val SETTINGS_PACKAGE = "com.android.settings"
    private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
    private const val MAX_CAPTURE_DEPTH = 32
    private const val MAX_SUBTREE_TEXTS_PER_NODE = 24
    private const val MAX_NODES = 1_500
    private const val MAX_XML_CHARS = 2 * 1024 * 1024
    private const val MAX_SCREEN_COORD = 4_095
    private const val ACTION_BAND_MIN_Y = 550
    private const val ACTION_BAND_MAX_Y = 940

    private val BOUNDS_REGEX = Regex("""\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""")
    private val ATTR_REGEX = Regex("""([A-Za-z0-9_.:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val ENTITY_REGEX = Regex("""&(amp|lt|gt|quot|apos|#x[0-9a-fA-F]+|#\d+);""")

    private val DESTRUCTIVE_KEYWORDS = listOf(
        "speicherinhalt",
        "speicherplatz",
        "daten löschen",
        "clear storage",
        "clear data",
        "verwalten",
        "manage",
        "deinstall",
        "uninstall",
        "deaktiv",
        "disable",
        "beenden",
        "force",
        "archiv",
        "zugriff löschen"
    )

    private val SAFE_CACHE_LABELS = setOf(
        "cache leeren",
        "clear cache",
        "cache löschen"
    )

    private data class MutableParsedNode(
        val id: Int,
        val parentId: Int?,
        val packageName: String,
        val text: String,
        val contentDescription: String,
        val viewIdResourceName: String,
        val className: String,
        val isClickable: Boolean,
        val isEnabled: Boolean,
        val bounds: RectBounds?
    )

    fun parse(xml: String): UiAutomatorTree? {
        if (xml.isBlank() || xml.length > MAX_XML_CHARS) return null
        val lowerPrefix = xml.take(4096).lowercase(Locale.ROOT)
        if (lowerPrefix.contains("<!doctype") ||
            lowerPrefix.contains("<!entity") ||
            xml.contains("<!DOCTYPE", ignoreCase = true) ||
            xml.contains("<!ENTITY", ignoreCase = true)
        ) {
            return null
        }

        val parsedNodes = ArrayList<MutableParsedNode>(96)
        val openParentIds = ArrayDeque<Int>()
        val openIsNodeTag = ArrayDeque<Boolean>()

        var pos = 0
        val len = xml.length
        while (pos < len && parsedNodes.size < MAX_NODES) {
            val lt = xml.indexOf('<', pos)
            if (lt < 0) break

            if (xml.startsWith("<!--", lt)) {
                val endComment = xml.indexOf("-->", lt + 4)
                if (endComment < 0) return null
                pos = endComment + 3
                continue
            }
            if (xml.startsWith("<?", lt)) {
                val endPi = xml.indexOf("?>", lt + 2)
                if (endPi < 0) return null
                pos = endPi + 2
                continue
            }

            val gt = findTagCloseIndex(xml, lt + 1)
            if (gt < 0) return null

            val rawTag = xml.substring(lt + 1, gt).trim()
            pos = gt + 1
            if (rawTag.isEmpty()) continue

            if (rawTag.startsWith("/")) {
                val tagName = rawTag.substring(1).trim()
                if (tagName.equals("node", ignoreCase = true) && openIsNodeTag.isNotEmpty()) {
                    val wasNode = openIsNodeTag.removeLast()
                    if (wasNode && openParentIds.isNotEmpty()) {
                        openParentIds.removeLast()
                    }
                }
                continue
            }

            val selfClosing = rawTag.endsWith("/")
            val tagBody = if (selfClosing) rawTag.dropLast(1).trimEnd() else rawTag
            val spaceIdx = tagBody.indexOfFirst { it.isWhitespace() }
            val tagName = if (spaceIdx < 0) tagBody else tagBody.substring(0, spaceIdx)

            if (!tagName.equals("node", ignoreCase = true)) {
                continue
            }

            val attrPart = if (spaceIdx < 0) "" else tagBody.substring(spaceIdx + 1)
            val attrs = parseAttributes(attrPart)
            val parentId = openParentIds.lastOrNull()
            val id = parsedNodes.size
            val bounds = attrs["bounds"]?.let { parseBounds(it) }

            parsedNodes.add(
                MutableParsedNode(
                    id = id,
                    parentId = parentId,
                    packageName = attrs["package"].orEmpty().trim(),
                    text = attrs["text"].orEmpty(),
                    contentDescription = attrs["content-desc"].orEmpty(),
                    viewIdResourceName = attrs["resource-id"].orEmpty(),
                    className = attrs["class"].orEmpty(),
                    isClickable = attrs["clickable"].equals("true", ignoreCase = true),
                    isEnabled = attrs["enabled"].equals("true", ignoreCase = true),
                    bounds = bounds
                )
            )

            if (!selfClosing) {
                openParentIds.addLast(id)
                openIsNodeTag.addLast(true)
            }
        }

        if (parsedNodes.isEmpty()) return null

        val subtreeTextsByNode = Array<MutableList<String>?>(parsedNodes.size) { null }
        for (item in parsedNodes) {
            val labelText = item.text.trim()
            val labelDesc = item.contentDescription.trim()
            if (labelText.isEmpty() && labelDesc.isEmpty()) continue

            var ancId = item.parentId
            var hops = 0
            while (ancId != null && hops < MAX_CAPTURE_DEPTH) {
                val anc = parsedNodes[ancId]
                val list = subtreeTextsByNode[anc.id]
                    ?: ArrayList<String>(4).also { subtreeTextsByNode[anc.id] = it }
                if (list.size < MAX_SUBTREE_TEXTS_PER_NODE && labelText.isNotEmpty()) {
                    list.add(labelText)
                }
                if (list.size < MAX_SUBTREE_TEXTS_PER_NODE &&
                    labelDesc.isNotEmpty() &&
                    labelDesc != labelText
                ) {
                    list.add(labelDesc)
                }
                ancId = anc.parentId
                hops++
            }
        }

        val nodePackages = HashMap<Int, String>(parsedNodes.size)
        val packageCounts = LinkedHashMap<String, Int>()
        for (item in parsedNodes) {
            if (item.packageName.isNotEmpty()) {
                nodePackages[item.id] = item.packageName
                packageCounts[item.packageName] = (packageCounts[item.packageName] ?: 0) + 1
            }
        }

        val nonSystemUiCounts = packageCounts.filterKeys { it != SYSTEM_UI_PACKAGE }
        val activePackage = when {
            nonSystemUiCounts.containsKey(SETTINGS_PACKAGE) &&
                nonSystemUiCounts.getValue(SETTINGS_PACKAGE) >=
                (nonSystemUiCounts.maxByOrNull { it.value }?.value ?: 0) -> SETTINGS_PACKAGE
            nonSystemUiCounts.containsKey(SETTINGS_PACKAGE) -> {
                // Keep Settings active when only minor helper overlays appear alongside it,
                // unless another foreground app dominates the hierarchy.
                val topPkg = nonSystemUiCounts.maxByOrNull { it.value }?.key.orEmpty()
                val settingsCount = nonSystemUiCounts.getValue(SETTINGS_PACKAGE)
                val topCount = nonSystemUiCounts[topPkg] ?: 0
                if (settingsCount * 2 >= topCount) SETTINGS_PACKAGE else topPkg
            }
            nonSystemUiCounts.isNotEmpty() ->
                nonSystemUiCounts.maxByOrNull { it.value }?.key.orEmpty()
            else ->
                packageCounts.maxByOrNull { it.value }?.key.orEmpty()
        }

        val snapshots = parsedNodes.map { item ->
            UiNodeSnapshot(
                id = item.id,
                text = item.text,
                contentDescription = item.contentDescription,
                viewIdResourceName = item.viewIdResourceName,
                isClickable = item.isClickable,
                isEnabled = item.isEnabled,
                parentId = item.parentId,
                subtreeTexts = subtreeTextsByNode[item.id].orEmpty(),
                boundsLeft = item.bounds?.left ?: 0,
                boundsTop = item.bounds?.top ?: 0,
                boundsRight = item.bounds?.right ?: 0,
                boundsBottom = item.bounds?.bottom ?: 0,
                className = item.className
            )
        }

        val rootBounds = parsedNodes
            .firstOrNull { it.packageName == activePackage && it.bounds?.isValid == true }
            ?.bounds
            ?: parsedNodes.firstOrNull { it.bounds?.isValid == true }?.bounds

        return UiAutomatorTree(
            activePackage = activePackage,
            nodes = snapshots,
            rootBounds = rootBounds,
            nodePackages = nodePackages
        )
    }

    fun selectSafeStorageRowTapTarget(tree: UiAutomatorTree): UiAutomatorTapDecision {
        if (tree.activePackage != SETTINGS_PACKAGE) {
            return UiAutomatorTapDecision.WrongPackage(tree.activePackage)
        }
        if (CacheClearAccessibilityMatcher.findClearCacheButton(tree.nodes) !is ClearCacheMatch.NotFound ||
            CacheClearAccessibilityMatcher.isStorageMetricsScreen(tree.nodes)
        ) {
            return UiAutomatorTapDecision.AlreadyOnStorage
        }

        val rowId = CacheClearAccessibilityMatcher.findStorageAndCacheRow(tree.nodes)
            ?: return UiAutomatorTapDecision.NotFound(buildSanitizedBandDiagnostic(tree))
        val target = tree.nodes.firstOrNull { it.id == rowId }
            ?: return UiAutomatorTapDecision.NotFound(buildSanitizedBandDiagnostic(tree))

        val nodePkg = tree.nodePackages[target.id].orEmpty()
        if (nodePkg.isNotEmpty() && nodePkg != SETTINGS_PACKAGE) {
            return UiAutomatorTapDecision.SafetyRejected("Ziel-Knoten gehört zu '$nodePkg' statt Einstellungen")
        }
        if (!target.hasBounds || target.centerX !in 1..MAX_SCREEN_COORD || target.centerY !in 1..MAX_SCREEN_COORD) {
            return UiAutomatorTapDecision.SafetyRejected("Ungültige Bounds für Speicherzeile")
        }

        return UiAutomatorTapDecision.Tap(
            x = target.centerX,
            y = target.centerY,
            label = sanitizeShortLabel(target.text.ifBlank { target.contentDescription }.ifBlank { "Speicher & Cache" }),
            bounds = "${target.boundsLeft},${target.boundsTop},${target.boundsRight},${target.boundsBottom}"
        )
    }

    fun selectSafeClearCacheTapTarget(tree: UiAutomatorTree): UiAutomatorTapDecision {
        if (tree.activePackage != SETTINGS_PACKAGE) {
            return UiAutomatorTapDecision.WrongPackage(tree.activePackage)
        }

        return when (val match = CacheClearAccessibilityMatcher.findClearCacheButton(tree.nodes)) {
            is ClearCacheMatch.DisabledAlreadyEmpty -> UiAutomatorTapDecision.AlreadyEmpty
            is ClearCacheMatch.NotFound -> UiAutomatorTapDecision.NotFound(buildSanitizedBandDiagnostic(tree))
            is ClearCacheMatch.Clickable -> {
                val target = tree.nodes.firstOrNull { it.id == match.targetNodeId }
                    ?: return UiAutomatorTapDecision.NotFound(buildSanitizedBandDiagnostic(tree))

                val nodePkg = tree.nodePackages[target.id].orEmpty()
                if (nodePkg.isNotEmpty() && nodePkg != SETTINGS_PACKAGE) {
                    return UiAutomatorTapDecision.SafetyRejected("Ziel-Knoten gehört zu '$nodePkg' statt Einstellungen")
                }
                if (!target.isEnabled) {
                    return UiAutomatorTapDecision.AlreadyEmpty
                }
                if (!target.hasBounds ||
                    target.centerX !in 1..MAX_SCREEN_COORD ||
                    target.centerY !in 1..MAX_SCREEN_COORD
                ) {
                    return UiAutomatorTapDecision.SafetyRejected("Ungültige Bounds für Cache-leeren-Button")
                }

                val forbiddenRects = collectForbiddenActionRects(tree.nodes)
                if (forbiddenRects.any { rect -> rect.contains(target.centerX, target.centerY) }) {
                    return UiAutomatorTapDecision.SafetyRejected(
                        "Tap-Koordinaten (${target.centerX},${target.centerY}) überlappen geschützte Aktion"
                    )
                }

                UiAutomatorTapDecision.Tap(
                    x = target.centerX,
                    y = target.centerY,
                    label = sanitizeShortLabel(target.text.ifBlank { target.contentDescription }.ifBlank { "Cache leeren" }),
                    bounds = "${target.boundsLeft},${target.boundsTop},${target.boundsRight},${target.boundsBottom}"
                )
            }
        }
    }

    fun inspectCacheState(tree: UiAutomatorTree): UiAutomatorCacheState {
        val clearState = when (CacheClearAccessibilityMatcher.findClearCacheButton(tree.nodes)) {
            is ClearCacheMatch.Clickable -> "CLICKABLE"
            is ClearCacheMatch.DisabledAlreadyEmpty -> "DISABLED"
            is ClearCacheMatch.NotFound -> "NOT_FOUND"
        }
        return UiAutomatorCacheState(
            activePackage = tree.activePackage,
            isComputing = CacheClearAccessibilityMatcher.isComputingStorage(tree.nodes),
            displayedCacheZero = CacheClearAccessibilityMatcher.readDisplayedCacheZero(tree.nodes),
            clearButtonState = clearState
        )
    }

    fun buildSanitizedBandDiagnostic(tree: UiAutomatorTree): String {
        val screen = CacheClearAccessibilityMatcher.classifyScreen(tree.nodes).name
        val highlights = tree.nodes
            .asSequence()
            .filter { snap ->
                val inBand = snap.hasBounds &&
                    snap.boundsTop < ACTION_BAND_MAX_Y &&
                    snap.boundsBottom > ACTION_BAND_MIN_Y
                val normText = CacheClearAccessibilityMatcher.normalizeLabel(snap.text)
                val normDesc = CacheClearAccessibilityMatcher.normalizeLabel(snap.contentDescription)
                val relevantText = normText.contains("cache") ||
                    normText.contains("speicher") ||
                    normDesc.contains("cache") ||
                    normDesc.contains("speicher")
                inBand || relevantText
            }
            .take(8)
            .joinToString(", ") { snap ->
                val lbl = sanitizeShortLabel(snap.text.ifBlank { snap.contentDescription }).take(24)
                val cls = snap.className.substringAfterLast('.').take(14)
                "$cls(clk=${snap.isClickable},en=${snap.isEnabled},b=${snap.boundsLeft}..${snap.boundsRight}x${snap.boundsTop}..${snap.boundsBottom},'$lbl')"
            }
        val raw = "total=${tree.nodes.size},pkg=${tree.activePackage.ifBlank { "none" }},scr=$screen,nodes=[$highlights]"
        return raw.replace(';', ',').replace('|', ' ').take(600)
    }

    private fun collectForbiddenActionRects(nodes: List<UiNodeSnapshot>): List<RectBounds> {
        val nodesById = nodes.associateBy { it.id }
        val rects = ArrayList<RectBounds>()
        for (node in nodes) {
            val ownText = CacheClearAccessibilityMatcher.normalizeLabel(node.text)
            val ownDesc = CacheClearAccessibilityMatcher.normalizeLabel(node.contentDescription)
            val isDestructive = DESTRUCTIVE_KEYWORDS.any { kw ->
                ownText.contains(kw) || ownDesc.contains(kw)
            }
            if (!isDestructive) continue

            if (node.hasBounds) {
                rects.add(RectBounds(node.boundsLeft, node.boundsTop, node.boundsRight, node.boundsBottom))
            }

            var anc = node.parentId?.let { nodesById[it] }
            var hops = 1
            while (anc != null && hops <= 3) {
                if (anc.isClickable && anc.hasBounds) {
                    val ancContainsSafeClear = (anc.subtreeTexts + anc.text + anc.contentDescription).any { raw ->
                        val norm = CacheClearAccessibilityMatcher.normalizeLabel(raw)
                        SAFE_CACHE_LABELS.any { safe -> norm.contains(safe) }
                    }
                    if (!ancContainsSafeClear) {
                        rects.add(RectBounds(anc.boundsLeft, anc.boundsTop, anc.boundsRight, anc.boundsBottom))
                    }
                    break
                }
                anc = anc.parentId?.let { nodesById[it] }
                hops++
            }
        }
        return rects
    }

    private fun findTagCloseIndex(xml: String, startIndex: Int): Int {
        var i = startIndex
        var quote: Char? = null
        val len = xml.length
        while (i < len) {
            val ch = xml[i]
            if (quote != null) {
                if (ch == quote) quote = null
            } else {
                when (ch) {
                    '"', '\'' -> quote = ch
                    '>' -> return i
                }
            }
            i++
        }
        return -1
    }

    private fun parseAttributes(attrString: String): Map<String, String> {
        if (attrString.isBlank()) return emptyMap()
        val result = HashMap<String, String>(12)
        for (match in ATTR_REGEX.findAll(attrString)) {
            val key = match.groupValues[1]
            val rawValue = match.groups[2]?.value ?: match.groups[3]?.value.orEmpty()
            result[key] = decodeXmlEntities(rawValue)
        }
        return result
    }

    internal fun decodeXmlEntities(raw: String): String {
        if (!raw.contains('&')) return raw
        return ENTITY_REGEX.replace(raw) { match ->
            when (val token = match.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                else -> {
                    val codePoint = if (token.startsWith("#x", ignoreCase = true)) {
                        token.substring(2).toIntOrNull(16)
                    } else if (token.startsWith("#")) {
                        token.substring(1).toIntOrNull(10)
                    } else {
                        null
                    }
                    if (codePoint != null && codePoint in 1..0x10FFFF) {
                        String(Character.toChars(codePoint))
                    } else {
                        match.value
                    }
                }
            }
        }
    }

    private fun parseBounds(raw: String): RectBounds? {
        val m = BOUNDS_REGEX.matchEntire(raw.trim()) ?: return null
        val left = m.groupValues[1].toIntOrNull() ?: return null
        val top = m.groupValues[2].toIntOrNull() ?: return null
        val right = m.groupValues[3].toIntOrNull() ?: return null
        val bottom = m.groupValues[4].toIntOrNull() ?: return null
        val rect = RectBounds(left, top, right, bottom)
        return rect.takeIf { it.isValid }
    }

    private fun sanitizeShortLabel(raw: String): String =
        raw.trim()
            .replace(Regex("\\s+"), " ")
            .replace(';', ',')
            .replace('|', ' ')
            .take(40)
}
