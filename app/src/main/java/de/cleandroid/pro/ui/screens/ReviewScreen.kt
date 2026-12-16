package de.cleandroid.pro.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.cleandroid.pro.data.local.QuarantineItemEntity
import de.cleandroid.pro.domain.model.FolderSizeInfo
import de.cleandroid.pro.domain.model.FullScanResult
import de.cleandroid.pro.domain.model.ScanCategory
import de.cleandroid.pro.domain.model.ScannedFileItem
import de.cleandroid.pro.ui.CleanDroidFormatters
import de.cleandroid.pro.ui.theme.AmberReview
import de.cleandroid.pro.ui.theme.CrimsonBlocked
import de.cleandroid.pro.ui.theme.EmeraldSafe
import de.cleandroid.pro.ui.theme.ObsidianCanvas
import de.cleandroid.pro.ui.theme.SkyAccent
import de.cleandroid.pro.ui.theme.SlateSurface
import de.cleandroid.pro.ui.theme.SlateSurfaceHigh
import de.cleandroid.pro.util.PermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

enum class ReviewSegment(val label: String) {
    DUPLICATES("Duplikate"),
    LARGE_FILES("Große Dateien"),
    ORPHANED_EMPTY("Ordner"),
    MESSENGER("Messenger"),
    QUARANTINE("Papierkorb")
}

private enum class LargeFileFilter(val label: String) {
    ALL("Alle"),
    VIDEOS("Videos"),
    ARCHIVES("Archive"),
    DOWNLOADS("Downloads"),
    APKS("APKs"),
    DOCUMENTS_OTHER("Dokumente/Sonstige")
}

private enum class FolderFilter(val label: String) {
    ALL("Alle"),
    ORPHANED("Verwaiste Ordner"),
    EMPTY("Leere Ordner")
}

private data class ActiveDuplicateGroup(
    val sha256: String,
    val fileSizeBytes: Long,
    val files: List<ScannedFileItem>
)

private data class ActiveMessengerGroup(
    val key: String,
    val appLabel: String,
    val bucketLabel: String,
    val totalBytes: Long,
    val files: List<ScannedFileItem>
)

private data class DirectoryPreviewEntry(
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long
)

private sealed interface DirectoryPreviewState {
    data object Loading : DirectoryPreviewState
    data class Loaded(
        val entries: List<DirectoryPreviewEntry>,
        val hasMore: Boolean,
        val totalCount: Int
    ) : DirectoryPreviewState

    data class Error(val message: String) : DirectoryPreviewState
}

private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "dng")
private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v", "ts", "flv")
private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "opus", "ogg", "wav", "flac", "amr")
private val ARCHIVE_EXTENSIONS = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso", "zst")
private val APK_EXTENSIONS = setOf("apk", "apkm", "xapk", "apks")
private val CARD_BORDER_COLOR = Color(0xFF293347)
private const val THUMBNAIL_MAX_PX = 160
private const val DAY_MILLIS = 24L * 60L * 60L * 1000L

@Composable
fun ReviewScreen(
    scanResult: FullScanResult?,
    quarantineItems: List<QuarantineItemEntity>,
    trashModeEnabled: Boolean,
    initialSegment: ReviewSegment = ReviewSegment.DUPLICATES,
    onPrepareManualClean: (List<ScannedFileItem>) -> Unit,
    onExcludePath: (path: String, label: String) -> Unit,
    onRestoreQuarantine: (QuarantineItemEntity) -> Unit,
    onPurgeQuarantine: (QuarantineItemEntity) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current

    var activeSegment by remember { mutableStateOf(initialSegment) }
    LaunchedEffect(initialSegment) {
        activeSegment = initialSegment
    }

    val activeDuplicateGroups = remember(scanResult) {
        scanResult?.duplicateGroups.orEmpty()
            .mapNotNull { group ->
                val activeFiles = group.files.filter { !it.isExcluded }
                if (activeFiles.size >= 2) {
                    ActiveDuplicateGroup(
                        sha256 = group.sha256,
                        fileSizeBytes = group.fileSizeBytes,
                        files = activeFiles
                    )
                } else {
                    null
                }
            }
    }

    val largeAndReviewFiles = remember(scanResult) {
        scanResult?.files.orEmpty()
            .filter { item ->
                !item.isDirectory &&
                    !item.isExcluded &&
                    (item.category == ScanCategory.LARGE_FILE || item.category == ScanCategory.UNKNOWN_REVIEW)
            }
    }

    val folderReviewItems = remember(scanResult) {
        scanResult?.files.orEmpty()
            .filter { item ->
                !item.isExcluded &&
                    (item.category == ScanCategory.ORPHANED_DIR || item.category == ScanCategory.EMPTY_DIR)
            }
    }

    val activeMessengerGroups = remember(scanResult) {
        scanResult?.messengerGroups.orEmpty()
            .mapNotNull { group ->
                val activeFiles = group.files.filter { !it.isExcluded }
                if (activeFiles.isNotEmpty()) {
                    ActiveMessengerGroup(
                        key = "${group.appLabel}::${group.bucketLabel}",
                        appLabel = group.appLabel,
                        bucketLabel = group.bucketLabel,
                        totalBytes = activeFiles.sumOf { it.sizeBytes },
                        files = activeFiles
                    )
                } else {
                    null
                }
            }
    }

    var selectedDuplicatePaths by remember { mutableStateOf(emptySet<String>()) }
    var selectedLargeFilePaths by remember { mutableStateOf(emptySet<String>()) }
    var selectedFolderPaths by remember { mutableStateOf(emptySet<String>()) }
    var selectedMessengerPaths by remember { mutableStateOf(emptySet<String>()) }

    var activeLargeFilter by remember { mutableStateOf(LargeFileFilter.ALL) }
    var activeFolderFilter by remember { mutableStateOf(FolderFilter.ALL) }
    var hotspotsExpanded by remember { mutableStateOf(true) }
    var showAllHotspots by remember { mutableStateOf(false) }
    var collapsedMessengerKeys by remember { mutableStateOf(emptySet<String>()) }
    var excludedTopFolderPaths by remember(scanResult?.timestampMillis) { mutableStateOf(emptySet<String>()) }

    var previewFolder by remember { mutableStateOf<ScannedFileItem?>(null) }
    var pendingPurgeItem by remember { mutableStateOf<QuarantineItemEntity?>(null) }

    LaunchedEffect(
        activeDuplicateGroups,
        largeAndReviewFiles,
        folderReviewItems,
        activeMessengerGroups
    ) {
        selectedDuplicatePaths = reconcileDuplicateSelection(
            currentSelection = selectedDuplicatePaths,
            groups = activeDuplicateGroups
        )
        val validLargePaths = largeAndReviewFiles.mapTo(HashSet()) { it.path }
        selectedLargeFilePaths = selectedLargeFilePaths.filterTo(HashSet()) { it in validLargePaths }

        val validFolderPaths = folderReviewItems.mapTo(HashSet()) { it.path }
        selectedFolderPaths = selectedFolderPaths.filterTo(HashSet()) { it in validFolderPaths }

        val validMessengerPaths = activeMessengerGroups
            .asSequence()
            .flatMap { it.files.asSequence() }
            .mapTo(HashSet()) { it.path }
        selectedMessengerPaths = selectedMessengerPaths.filterTo(HashSet()) { it in validMessengerPaths }
    }

    val openFile: (ScannedFileItem) -> Unit = { item ->
        val intent = PermissionHelper.createOpenFileIntent(context, File(item.path))
        val launched = intent != null && PermissionHelper.launchIntentSafely(context, intent)
        if (!launched) {
            onShowMessage("Datei konnte nicht geöffnet werden: ${item.name}")
        }
    }

    val segmentCounts = remember(
        activeDuplicateGroups,
        largeAndReviewFiles,
        folderReviewItems,
        activeMessengerGroups,
        quarantineItems
    ) {
        mapOf(
            ReviewSegment.DUPLICATES to activeDuplicateGroups.size,
            ReviewSegment.LARGE_FILES to largeAndReviewFiles.size,
            ReviewSegment.ORPHANED_EMPTY to folderReviewItems.size,
            ReviewSegment.MESSENGER to activeMessengerGroups.sumOf { it.files.size },
            ReviewSegment.QUARANTINE to quarantineItems.size
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianCanvas)
    ) {
        ReviewSegmentBar(
            activeSegment = activeSegment,
            counts = segmentCounts,
            onSelectSegment = { activeSegment = it }
        )
        HorizontalDivider(color = CARD_BORDER_COLOR)

        when (activeSegment) {
            ReviewSegment.DUPLICATES -> {
                val selectedItems = remember(activeDuplicateGroups, selectedDuplicatePaths) {
                    activeDuplicateGroups
                        .asSequence()
                        .flatMap { it.files.asSequence() }
                        .filter { it.path in selectedDuplicatePaths }
                        .distinctBy { it.path }
                        .toList()
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    DuplicatesSegmentContent(
                        hasScanResult = scanResult != null,
                        groups = activeDuplicateGroups,
                        selectedPaths = selectedDuplicatePaths,
                        onKeepOldest = {
                            selectedDuplicatePaths = selectAllExceptPerGroup(activeDuplicateGroups) { files ->
                                files.minWithOrNull(compareBy<ScannedFileItem> { it.lastModifiedMillis }.thenBy { it.path })
                            }
                        },
                        onKeepNewest = {
                            selectedDuplicatePaths = selectAllExceptPerGroup(activeDuplicateGroups) { files ->
                                files.maxWithOrNull(compareBy<ScannedFileItem> { it.lastModifiedMillis }.thenBy { it.path })
                            }
                        },
                        onMarkDownloadsCopies = {
                            val nextSelection = selectDownloadsCopiesSafely(activeDuplicateGroups)
                            selectedDuplicatePaths = nextSelection
                            if (nextSelection.isEmpty() && activeDuplicateGroups.isNotEmpty()) {
                                onShowMessage("Keine Duplikatkopien im Downloads-Ordner gefunden.")
                            }
                        },
                        onClearSelection = { selectedDuplicatePaths = emptySet() },
                        onToggleFile = { group, item, shouldSelect ->
                            selectedDuplicatePaths = toggleDuplicateFileSafely(
                                currentSelection = selectedDuplicatePaths,
                                group = group,
                                item = item,
                                shouldSelect = shouldSelect
                            )
                        },
                        onOpenFile = openFile,
                        onExcludeFile = { item ->
                            selectedDuplicatePaths = selectedDuplicatePaths - item.path
                            onExcludePath(item.path, item.name)
                        }
                    )
                }
                StickyDryRunActionBar(
                    selectedCount = selectedItems.size,
                    totalBytes = selectedItems.sumOf { it.sizeBytes },
                    emptyHint = "Kopien auswählen (mind. 1 Original pro Gruppe bleibt geschützt)",
                    buttonLabel = buildFileDeleteButtonLabel(
                        count = selectedItems.size,
                        totalBytes = selectedItems.sumOf { it.sizeBytes }
                    ),
                    trashModeEnabled = trashModeEnabled,
                    onClick = { onPrepareManualClean(selectedItems) }
                )
            }

            ReviewSegment.LARGE_FILES -> {
                val filteredFiles = remember(largeAndReviewFiles, activeLargeFilter) {
                    largeAndReviewFiles.filter { matchesLargeFileFilter(it, activeLargeFilter) }
                }
                val selectedItems = remember(largeAndReviewFiles, selectedLargeFilePaths) {
                    largeAndReviewFiles.filter { it.path in selectedLargeFilePaths }
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    LargeFilesSegmentContent(
                        hasScanResult = scanResult != null,
                        topFolders = scanResult?.topFolders.orEmpty(),
                        excludedTopFolderPaths = excludedTopFolderPaths,
                        hotspotsExpanded = hotspotsExpanded,
                        showAllHotspots = showAllHotspots,
                        onToggleHotspotsExpanded = { hotspotsExpanded = !hotspotsExpanded },
                        onToggleShowAllHotspots = { showAllHotspots = !showAllHotspots },
                        onExcludeFolder = { folder ->
                            excludedTopFolderPaths = excludedTopFolderPaths + folder.path
                            onExcludePath(folder.path, folder.displayName)
                        },
                        activeFilter = activeLargeFilter,
                        allItems = largeAndReviewFiles,
                        filteredItems = filteredFiles,
                        selectedPaths = selectedLargeFilePaths,
                        onSelectFilter = { activeLargeFilter = it },
                        onSelectAllVisible = {
                            selectedLargeFilePaths = selectedLargeFilePaths + filteredFiles.map { it.path }
                        },
                        onClearSelection = { selectedLargeFilePaths = emptySet() },
                        onToggleFile = { item, checked ->
                            selectedLargeFilePaths = if (checked) {
                                selectedLargeFilePaths + item.path
                            } else {
                                selectedLargeFilePaths - item.path
                            }
                        },
                        onOpenFile = openFile,
                        onExcludeFile = { item ->
                            selectedLargeFilePaths = selectedLargeFilePaths - item.path
                            onExcludePath(item.path, item.name)
                        }
                    )
                }
                StickyDryRunActionBar(
                    selectedCount = selectedItems.size,
                    totalBytes = selectedItems.sumOf { it.sizeBytes },
                    emptyHint = "Dateien zur manuellen Prüfung auswählen",
                    buttonLabel = buildFileDeleteButtonLabel(
                        count = selectedItems.size,
                        totalBytes = selectedItems.sumOf { it.sizeBytes }
                    ),
                    trashModeEnabled = trashModeEnabled,
                    onClick = { onPrepareManualClean(selectedItems) }
                )
            }

            ReviewSegment.ORPHANED_EMPTY -> {
                val filteredFolders = remember(folderReviewItems, activeFolderFilter) {
                    when (activeFolderFilter) {
                        FolderFilter.ALL -> folderReviewItems
                        FolderFilter.ORPHANED -> folderReviewItems.filter { it.category == ScanCategory.ORPHANED_DIR }
                        FolderFilter.EMPTY -> folderReviewItems.filter { it.category == ScanCategory.EMPTY_DIR }
                    }
                }
                val selectedFolders = remember(folderReviewItems, selectedFolderPaths) {
                    folderReviewItems.filter { it.path in selectedFolderPaths }
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    FoldersSegmentContent(
                        hasScanResult = scanResult != null,
                        allFolders = folderReviewItems,
                        filteredFolders = filteredFolders,
                        activeFilter = activeFolderFilter,
                        selectedPaths = selectedFolderPaths,
                        onSelectFilter = { activeFolderFilter = it },
                        onSelectAllVisible = {
                            selectedFolderPaths = selectedFolderPaths + filteredFolders.map { it.path }
                        },
                        onClearSelection = { selectedFolderPaths = emptySet() },
                        onToggleFolder = { item, checked ->
                            selectedFolderPaths = if (checked) {
                                selectedFolderPaths + item.path
                            } else {
                                selectedFolderPaths - item.path
                            }
                        },
                        onPreviewContents = { previewFolder = it },
                        onExcludeFolder = { item ->
                            selectedFolderPaths = selectedFolderPaths - item.path
                            onExcludePath(item.path, item.name)
                        }
                    )
                }
                StickyDryRunActionBar(
                    selectedCount = selectedFolders.size,
                    totalBytes = selectedFolders.sumOf { it.sizeBytes },
                    emptyHint = "Verwaiste oder leere Ordner auswählen",
                    buttonLabel = "Ausgewählte Ordner entfernen (Dry-Run)",
                    trashModeEnabled = false,
                    summaryPrefix = if (selectedFolders.isNotEmpty()) {
                        "${selectedFolders.size} Ordner (${CleanDroidFormatters.formatBytes(selectedFolders.sumOf { it.sizeBytes })})"
                    } else {
                        null
                    },
                    onClick = { onPrepareManualClean(selectedFolders) }
                )
            }

            ReviewSegment.MESSENGER -> {
                val selectedItems = remember(activeMessengerGroups, selectedMessengerPaths) {
                    activeMessengerGroups
                        .asSequence()
                        .flatMap { it.files.asSequence() }
                        .filter { it.path in selectedMessengerPaths }
                        .distinctBy { it.path }
                        .toList()
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    MessengerSegmentContent(
                        hasScanResult = scanResult != null,
                        groups = activeMessengerGroups,
                        collapsedGroupKeys = collapsedMessengerKeys,
                        selectedPaths = selectedMessengerPaths,
                        onToggleGroupExpanded = { key ->
                            collapsedMessengerKeys = if (key in collapsedMessengerKeys) {
                                collapsedMessengerKeys - key
                            } else {
                                collapsedMessengerKeys + key
                            }
                        },
                        onToggleGroupSelection = { group, selectAll ->
                            val groupPaths = group.files.map { it.path }
                            selectedMessengerPaths = if (selectAll) {
                                selectedMessengerPaths + groupPaths
                            } else {
                                selectedMessengerPaths - groupPaths.toSet()
                            }
                        },
                        onClearSelection = { selectedMessengerPaths = emptySet() },
                        onToggleFile = { item, checked ->
                            selectedMessengerPaths = if (checked) {
                                selectedMessengerPaths + item.path
                            } else {
                                selectedMessengerPaths - item.path
                            }
                        },
                        onOpenFile = openFile,
                        onExcludeFile = { item ->
                            selectedMessengerPaths = selectedMessengerPaths - item.path
                            onExcludePath(item.path, item.name)
                        }
                    )
                }
                StickyDryRunActionBar(
                    selectedCount = selectedItems.size,
                    totalBytes = selectedItems.sumOf { it.sizeBytes },
                    emptyHint = "Messenger-Medien manuell auswählen",
                    buttonLabel = buildFileDeleteButtonLabel(
                        count = selectedItems.size,
                        totalBytes = selectedItems.sumOf { it.sizeBytes }
                    ),
                    trashModeEnabled = trashModeEnabled,
                    onClick = { onPrepareManualClean(selectedItems) }
                )
            }

            ReviewSegment.QUARANTINE -> {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    QuarantineSegmentContent(
                        items = quarantineItems,
                        trashModeEnabled = trashModeEnabled,
                        onRestore = onRestoreQuarantine,
                        onRequestPurge = { pendingPurgeItem = it }
                    )
                }
            }
        }
    }

    previewFolder?.let { folder ->
        DirectoryContentsDialog(
            folder = folder,
            onDismiss = { previewFolder = null }
        )
    }

    pendingPurgeItem?.let { item ->
        PurgeConfirmationDialog(
            item = item,
            onDismiss = { pendingPurgeItem = null },
            onConfirm = {
                pendingPurgeItem = null
                onPurgeQuarantine(item)
            }
        )
    }
}

@Composable
private fun ReviewSegmentBar(
    activeSegment: ReviewSegment,
    counts: Map<ReviewSegment, Int>,
    onSelectSegment: (ReviewSegment) -> Unit
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurface)
            .padding(vertical = 10.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(ReviewSegment.entries, key = { it.name }) { segment ->
            val count = counts[segment] ?: 0
            val selected = segment == activeSegment
            val labelText = if (count > 0) "${segment.label} ($count)" else segment.label
            FilterChip(
                selected = selected,
                onClick = { onSelectSegment(segment) },
                label = {
                    Text(
                        text = labelText,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = SlateSurfaceHigh,
                    labelColor = Color(0xFFCBD5E1),
                    selectedContainerColor = SkyAccent.copy(alpha = 0.22f),
                    selectedLabelColor = SkyAccent
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selected,
                    borderColor = CARD_BORDER_COLOR,
                    selectedBorderColor = SkyAccent
                )
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DuplicatesSegmentContent(
    hasScanResult: Boolean,
    groups: List<ActiveDuplicateGroup>,
    selectedPaths: Set<String>,
    onKeepOldest: () -> Unit,
    onKeepNewest: () -> Unit,
    onMarkDownloadsCopies: () -> Unit,
    onClearSelection: () -> Unit,
    onToggleFile: (ActiveDuplicateGroup, ScannedFileItem, Boolean) -> Unit,
    onOpenFile: (ScannedFileItem) -> Unit,
    onExcludeFile: (ScannedFileItem) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!hasScanResult) {
            item {
                EmptyReviewStateCard(
                    title = "Noch keine Scan-Daten",
                    subtitle = "Starte oben einen Scan, um identische Dateien über SHA-256 zu finden."
                )
            }
            return@LazyColumn
        }

        if (groups.isEmpty()) {
            item {
                EmptyReviewStateCard(
                    title = "Keine Duplikate gefunden",
                    subtitle = "Es wurden keine aktiven Duplikatgruppen mit mindestens zwei identischen Dateien erkannt."
                )
            }
            return@LazyColumn
        }

        item(key = "duplicate_smart_actions") {
            val totalPotentialBytes = groups.sumOf { it.fileSizeBytes * (it.files.size - 1) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurface, RoundedCornerShape(14.dp))
                    .border(1.dp, CARD_BORDER_COLOR, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${groups.size} Duplikatgruppen",
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Potenzial: ${CleanDroidFormatters.formatBytes(totalPotentialBytes)}",
                        color = EmeraldSafe,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = "Sicherheitsregel: Mindestens eine Datei pro Gruppe bleibt immer abgewählt.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmberReview
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onKeepOldest,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Älteste behalten")
                    }
                    OutlinedButton(
                        onClick = onKeepNewest,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Neueste behalten")
                    }
                    OutlinedButton(
                        onClick = onMarkDownloadsCopies,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text("Kopien in Downloads markieren")
                    }
                    TextButton(
                        onClick = onClearSelection,
                        enabled = selectedPaths.isNotEmpty()
                    ) {
                        Text("Auswahl leeren", color = if (selectedPaths.isNotEmpty()) SkyAccent else Color(0xFF64748B))
                    }
                }
            }
        }

        items(groups, key = { it.sha256 }) { group ->
            DuplicateGroupCard(
                group = group,
                selectedPaths = selectedPaths,
                onToggleFile = { item, checked -> onToggleFile(group, item, checked) },
                onOpenFile = onOpenFile,
                onExcludeFile = onExcludeFile
            )
        }
    }
}

@Composable
private fun DuplicateGroupCard(
    group: ActiveDuplicateGroup,
    selectedPaths: Set<String>,
    onToggleFile: (ScannedFileItem, Boolean) -> Unit,
    onOpenFile: (ScannedFileItem) -> Unit,
    onExcludeFile: (ScannedFileItem) -> Unit
) {
    val selectedInGroup = group.files.count { it.path in selectedPaths }
    val unselectedCount = group.files.size - selectedInGroup
    val savingsBytes = group.fileSizeBytes * (group.files.size - 1)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurface, RoundedCornerShape(14.dp))
            .border(1.dp, CARD_BORDER_COLOR, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${group.files.size} identische Dateien · je ${CleanDroidFormatters.formatBytes(group.fileSizeBytes)}",
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "SHA-256: ${group.sha256.take(16)}…",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF94A3B8),
                    fontFamily = FontFamily.Monospace
                )
            }
            Text(
                text = "−${CleanDroidFormatters.formatBytes(savingsBytes)}",
                color = EmeraldSafe,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodySmall
            )
        }

        HorizontalDivider(color = CARD_BORDER_COLOR)

        group.files.forEachIndexed { index, item ->
            val isSelected = item.path in selectedPaths
            val isProtectedLastOriginal = !isSelected && unselectedCount <= 1
            val checkboxEnabled = isSelected || unselectedCount > 1

            SelectableReviewFileRow(
                item = item,
                checked = isSelected,
                checkboxEnabled = checkboxEnabled,
                protectedHint = if (isProtectedLastOriginal) "Mind. 1 Original geschützt" else null,
                categoryBadge = null,
                onCheckedChange = { onToggleFile(item, it) },
                onOpen = { onOpenFile(item) },
                onExclude = { onExcludeFile(item) }
            )
            if (index < group.files.lastIndex) {
                HorizontalDivider(color = CARD_BORDER_COLOR.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
private fun LargeFilesSegmentContent(
    hasScanResult: Boolean,
    topFolders: List<FolderSizeInfo>,
    excludedTopFolderPaths: Set<String>,
    hotspotsExpanded: Boolean,
    showAllHotspots: Boolean,
    onToggleHotspotsExpanded: () -> Unit,
    onToggleShowAllHotspots: () -> Unit,
    onExcludeFolder: (FolderSizeInfo) -> Unit,
    activeFilter: LargeFileFilter,
    allItems: List<ScannedFileItem>,
    filteredItems: List<ScannedFileItem>,
    selectedPaths: Set<String>,
    onSelectFilter: (LargeFileFilter) -> Unit,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onToggleFile: (ScannedFileItem, Boolean) -> Unit,
    onOpenFile: (ScannedFileItem) -> Unit,
    onExcludeFile: (ScannedFileItem) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!hasScanResult) {
            item {
                EmptyReviewStateCard(
                    title = "Noch keine Scan-Daten",
                    subtitle = "Starte oben einen Scan, um Speicher-Hotspots und große Dateien zu analysieren."
                )
            }
            return@LazyColumn
        }

        item(key = "top_folders_card") {
            TopFoldersHotspotCard(
                topFolders = topFolders,
                excludedFolderPaths = excludedTopFolderPaths,
                expanded = hotspotsExpanded,
                showAll = showAllHotspots,
                onToggleExpanded = onToggleHotspotsExpanded,
                onToggleShowAll = onToggleShowAllHotspots,
                onExcludeFolder = onExcludeFolder
            )
        }

        item(key = "large_file_filters") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(LargeFileFilter.entries, key = { it.name }) { filter ->
                        val count = allItems.count { matchesLargeFileFilter(it, filter) }
                        val selected = filter == activeFilter
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectFilter(filter) },
                            label = { Text("${filter.label} ($count)") },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = SlateSurface,
                                labelColor = Color(0xFFCBD5E1),
                                selectedContainerColor = SkyAccent.copy(alpha = 0.22f),
                                selectedLabelColor = SkyAccent
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = CARD_BORDER_COLOR,
                                selectedBorderColor = SkyAccent
                            )
                        )
                    }
                }
                if (filteredItems.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${filteredItems.size} Prüffunde",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = onSelectAllVisible) {
                                Text("Alle auswählen", color = SkyAccent)
                            }
                            if (selectedPaths.isNotEmpty()) {
                                TextButton(onClick = onClearSelection) {
                                    Text("Auswahl leeren", color = Color(0xFF94A3B8))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (filteredItems.isEmpty()) {
            item(key = "large_files_empty") {
                EmptyReviewStateCard(
                    title = "Keine Treffer im Filter „${activeFilter.label}“",
                    subtitle = "Wähle einen anderen Filter oder schließe weniger Pfade aus."
                )
            }
        } else {
            items(filteredItems, key = { it.path }) { item ->
                val checked = item.path in selectedPaths
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SlateSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, CARD_BORDER_COLOR, RoundedCornerShape(14.dp))
                ) {
                    Box(modifier = Modifier.padding(14.dp)) {
                        SelectableReviewFileRow(
                            item = item,
                            checked = checked,
                            checkboxEnabled = true,
                            protectedHint = null,
                            categoryBadge = if (item.category == ScanCategory.LARGE_FILE) {
                                "Große Datei"
                            } else {
                                "Prüffund"
                            },
                            onCheckedChange = { onToggleFile(item, it) },
                            onOpen = { onOpenFile(item) },
                            onExclude = { onExcludeFile(item) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TopFoldersHotspotCard(
    topFolders: List<FolderSizeInfo>,
    excludedFolderPaths: Set<String>,
    expanded: Boolean,
    showAll: Boolean,
    onToggleExpanded: () -> Unit,
    onToggleShowAll: () -> Unit,
    onExcludeFolder: (FolderSizeInfo) -> Unit
) {
    val maxBytes = topFolders.maxOfOrNull { it.sizeBytes }?.coerceAtLeast(1L) ?: 1L
    val visibleFolders = if (showAll) topFolders else topFolders.take(5)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurface, RoundedCornerShape(14.dp))
            .border(1.dp, CARD_BORDER_COLOR, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpanded),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Speicher-Hotspots (Top-Ordner)",
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (topFolders.isEmpty()) {
                        "Keine Ordnerstatistiken vorhanden"
                    } else {
                        "Top ${topFolders.size} Verzeichnisse nach Speicherbedarf"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF94A3B8)
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = if (expanded) "Einklappen" else "Ausklappen",
                tint = SkyAccent
            )
        }

        if (expanded && topFolders.isNotEmpty()) {
            HorizontalDivider(color = CARD_BORDER_COLOR)
            visibleFolders.forEachIndexed { index, folder ->
                val fraction = (folder.sizeBytes.toFloat() / maxBytes.toFloat()).coerceIn(0.03f, 1f)
                val isExcluded = folder.path in excludedFolderPaths
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = folder.displayName,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = CleanDroidFormatters.formatBytes(folder.sizeBytes),
                            fontFamily = FontFamily.Monospace,
                            color = SkyAccent,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = if (index == 0) AmberReview else SkyAccent,
                        trackColor = SlateSurfaceHigh
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${folder.fileCount} ${if (folder.fileCount == 1) "Datei" else "Dateien"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFCBD5E1)
                            )
                            Text(
                                text = folder.path,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF94A3B8),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(
                            onClick = { onExcludeFolder(folder) },
                            enabled = !isExcluded
                        ) {
                            Text(
                                text = if (isExcluded) "Ausgeschlossen" else "Ordner ausschließen",
                                color = if (isExcluded) Color(0xFF64748B) else AmberReview
                            )
                        }
                    }
                }
                if (index < visibleFolders.lastIndex) {
                    HorizontalDivider(color = CARD_BORDER_COLOR.copy(alpha = 0.6f))
                }
            }
            if (topFolders.size > 5) {
                TextButton(
                    onClick = onToggleShowAll,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(
                        text = if (showAll) "Weniger anzeigen" else "Alle ${topFolders.size} Ordner anzeigen",
                        color = SkyAccent
                    )
                }
            }
        }
    }
}

@Composable
private fun FoldersSegmentContent(
    hasScanResult: Boolean,
    allFolders: List<ScannedFileItem>,
    filteredFolders: List<ScannedFileItem>,
    activeFilter: FolderFilter,
    selectedPaths: Set<String>,
    onSelectFilter: (FolderFilter) -> Unit,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onToggleFolder: (ScannedFileItem, Boolean) -> Unit,
    onPreviewContents: (ScannedFileItem) -> Unit,
    onExcludeFolder: (ScannedFileItem) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!hasScanResult) {
            item {
                EmptyReviewStateCard(
                    title = "Noch keine Scan-Daten",
                    subtitle = "Starte oben einen Scan, um verwaiste App-Ordner und leere Verzeichnisse anzuzeigen."
                )
            }
            return@LazyColumn
        }

        item(key = "folder_filters") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(FolderFilter.entries, key = { it.name }) { filter ->
                        val count = when (filter) {
                            FolderFilter.ALL -> allFolders.size
                            FolderFilter.ORPHANED -> allFolders.count { it.category == ScanCategory.ORPHANED_DIR }
                            FolderFilter.EMPTY -> allFolders.count { it.category == ScanCategory.EMPTY_DIR }
                        }
                        val selected = filter == activeFilter
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectFilter(filter) },
                            label = { Text("${filter.label} ($count)") },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = SlateSurface,
                                labelColor = Color(0xFFCBD5E1),
                                selectedContainerColor = SkyAccent.copy(alpha = 0.22f),
                                selectedLabelColor = SkyAccent
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = CARD_BORDER_COLOR,
                                selectedBorderColor = SkyAccent
                            )
                        )
                    }
                }
                if (filteredFolders.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${filteredFolders.size} Ordner zur Prüfung",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = onSelectAllVisible) {
                                Text("Alle auswählen", color = SkyAccent)
                            }
                            if (selectedPaths.isNotEmpty()) {
                                TextButton(onClick = onClearSelection) {
                                    Text("Auswahl leeren", color = Color(0xFF94A3B8))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (filteredFolders.isEmpty()) {
            item(key = "folders_empty") {
                EmptyReviewStateCard(
                    title = "Keine verwaisten oder leeren Ordner",
                    subtitle = "In dieser Ansicht wurden keine zu prüfenden Verzeichnisse gefunden."
                )
            }
        } else {
            items(filteredFolders, key = { it.path }) { folder ->
                val isSelected = folder.path in selectedPaths
                val isOrphaned = folder.category == ScanCategory.ORPHANED_DIR
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SlateSurface, RoundedCornerShape(14.dp))
                        .border(1.dp, CARD_BORDER_COLOR, RoundedCornerShape(14.dp))
                        .clickable { onToggleFolder(folder, !isSelected) }
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = { onToggleFolder(folder, it) }
                        )
                        Icon(
                            imageVector = if (isOrphaned) Icons.Outlined.FolderOpen else Icons.Outlined.Folder,
                            contentDescription = null,
                            tint = if (isOrphaned) AmberReview else SkyAccent,
                            modifier = Modifier.size(28.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = folder.name,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (isOrphaned) "Verwaister Ordner (Android/media)" else "Leerer Ordner",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isOrphaned) AmberReview else SkyAccent
                            )
                        }
                        Text(
                            text = CleanDroidFormatters.formatBytes(folder.sizeBytes),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = folder.path,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF94A3B8),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${folder.reason} · Stand: ${CleanDroidFormatters.formatDateTime(folder.lastModifiedMillis)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFCBD5E1)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = { onPreviewContents(folder) }) {
                            Icon(
                                Icons.Outlined.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = SkyAccent
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Inhalt ansehen", color = SkyAccent)
                        }
                        TextButton(onClick = { onExcludeFolder(folder) }) {
                            Icon(
                                Icons.Outlined.Block,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = AmberReview
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Ausschließen", color = AmberReview)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessengerSegmentContent(
    hasScanResult: Boolean,
    groups: List<ActiveMessengerGroup>,
    collapsedGroupKeys: Set<String>,
    selectedPaths: Set<String>,
    onToggleGroupExpanded: (String) -> Unit,
    onToggleGroupSelection: (ActiveMessengerGroup, Boolean) -> Unit,
    onClearSelection: () -> Unit,
    onToggleFile: (ScannedFileItem, Boolean) -> Unit,
    onOpenFile: (ScannedFileItem) -> Unit,
    onExcludeFile: (ScannedFileItem) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "messenger_manual_notice") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AmberReview.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                    .border(1.dp, AmberReview.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = AmberReview,
                    modifier = Modifier.size(20.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Rein manuelle Prüfung – wird nie automatisch bereinigt.",
                        color = AmberReview,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Messenger-Medien (WhatsApp, Telegram, Signal) werden weder bei One-Click noch im Zeitplan berührt.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFE2E8F0)
                    )
                }
            }
        }

        if (!hasScanResult) {
            item {
                EmptyReviewStateCard(
                    title = "Noch keine Scan-Daten",
                    subtitle = "Starte oben einen Scan, um Medien von WhatsApp, Telegram und Signal zu gruppieren."
                )
            }
            return@LazyColumn
        }

        if (groups.isEmpty()) {
            item {
                EmptyReviewStateCard(
                    title = "Keine Messenger-Medien gefunden",
                    subtitle = "Es wurden keine WhatsApp-, Telegram- oder Signal-Mediendateien gefunden."
                )
            }
            return@LazyColumn
        }

        if (selectedPaths.isNotEmpty()) {
            item(key = "messenger_clear_selection") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onClearSelection) {
                        Text("Auswahl leeren (${selectedPaths.size})", color = SkyAccent)
                    }
                }
            }
        }

        groups.forEach { group ->
            val expanded = group.key !in collapsedGroupKeys
            val allInGroupSelected = group.files.all { it.path in selectedPaths }
            val selectedInGroupCount = group.files.count { it.path in selectedPaths }

            item(key = "messenger_header_${group.key}") {
                MessengerGroupHeaderCard(
                    group = group,
                    expanded = expanded,
                    selectedInGroupCount = selectedInGroupCount,
                    allSelected = allInGroupSelected,
                    onToggleExpand = { onToggleGroupExpanded(group.key) },
                    onToggleSelectGroup = { onToggleGroupSelection(group, !allInGroupSelected) }
                )
            }

            if (expanded) {
                items(group.files, key = { "${group.key}::${it.path}" }) { item ->
                    val checked = item.path in selectedPaths
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = SlateSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, CARD_BORDER_COLOR, RoundedCornerShape(12.dp))
                    ) {
                        Box(modifier = Modifier.padding(12.dp)) {
                            SelectableReviewFileRow(
                                item = item,
                                checked = checked,
                                checkboxEnabled = true,
                                protectedHint = null,
                                categoryBadge = null,
                                onCheckedChange = { onToggleFile(item, it) },
                                onOpen = { onOpenFile(item) },
                                onExclude = { onExcludeFile(item) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessengerGroupHeaderCard(
    group: ActiveMessengerGroup,
    expanded: Boolean,
    selectedInGroupCount: Int,
    allSelected: Boolean,
    onToggleExpand: () -> Unit,
    onToggleSelectGroup: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurfaceHigh, RoundedCornerShape(14.dp))
            .border(1.dp, CARD_BORDER_COLOR, RoundedCornerShape(14.dp))
            .clickable(onClick = onToggleExpand)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Chat,
                    contentDescription = null,
                    tint = SkyAccent
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${group.appLabel} · ${group.bucketLabel}",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${group.files.size} ${if (group.files.size == 1) "Datei" else "Dateien"}" +
                            if (selectedInGroupCount > 0) " · $selectedInGroupCount ausgewählt" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF94A3B8)
                    )
                }
            }
            Text(
                text = CleanDroidFormatters.formatBytes(group.totalBytes),
                fontFamily = FontFamily.Monospace,
                color = SkyAccent,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = if (expanded) "Gruppe einklappen" else "Gruppe ausklappen",
                tint = Color(0xFFCBD5E1)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(onClick = onToggleSelectGroup) {
                Text(
                    text = if (allSelected) "Gruppe abwählen" else "Alle in Gruppe auswählen",
                    color = SkyAccent
                )
            }
        }
    }
}

@Composable
private fun QuarantineSegmentContent(
    items: List<QuarantineItemEntity>,
    trashModeEnabled: Boolean,
    onRestore: (QuarantineItemEntity) -> Unit,
    onRequestPurge: (QuarantineItemEntity) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "quarantine_status_banner") {
            val statusColor = if (trashModeEnabled) EmeraldSafe else AmberReview
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurface, RoundedCornerShape(14.dp))
                    .border(1.dp, CARD_BORDER_COLOR, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = if (trashModeEnabled) {
                        "Papierkorb- / Quarantänemodus aktiv"
                    } else {
                        "Papierkorbmodus derzeit deaktiviert"
                    },
                    color = statusColor,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (trashModeEnabled) {
                        "Manuell entfernte Dateien werden nach Möglichkeit in den System-Papierkorb oder in die lokale Quarantäne verschoben und bleiben bis zum Ablaufdatum wiederherstellbar."
                    } else {
                        "Neue manuelle Löschungen erfolgen direkt. Bereits gesicherte Quarantäne-Einträge lassen sich weiterhin wiederherstellen oder endgültig löschen."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFCBD5E1)
                )
            }
        }

        if (items.isEmpty()) {
            item(key = "quarantine_empty") {
                EmptyReviewStateCard(
                    title = "Papierkorb / Quarantäne ist leer",
                    subtitle = "Aktuell befinden sich keine manuell entfernten Dateien in der lokalen Quarantäne."
                )
            }
        } else {
            items(items, key = { it.id }) { item ->
                QuarantineItemCard(
                    item = item,
                    onRestore = { onRestore(item) },
                    onRequestPurge = { onRequestPurge(item) }
                )
            }
        }
    }
}

@Composable
private fun QuarantineItemCard(
    item: QuarantineItemEntity,
    onRestore: () -> Unit,
    onRequestPurge: () -> Unit
) {
    val nowMillis = System.currentTimeMillis()
    val remainingMillis = item.expiresAtMillis - nowMillis
    val remainingLabel = CleanDroidFormatters.formatDaysRemaining(item.expiresAtMillis, nowMillis)
    val expiryColor = when {
        remainingMillis <= 0L -> CrimsonBlocked
        remainingMillis < 2L * DAY_MILLIS -> AmberReview
        else -> SkyAccent
    }
    val categoryLabel = remember(item.category) {
        ScanCategory.entries.firstOrNull { it.name == item.category }?.displayName ?: item.category
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurface, RoundedCornerShape(14.dp))
            .border(1.dp, CARD_BORDER_COLOR, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FileThumbnail(
                path = item.quarantinePath,
                name = item.displayName,
                category = ScanCategory.entries.firstOrNull { it.name == item.category } ?: ScanCategory.UNKNOWN_REVIEW
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = item.displayName,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = categoryLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = SkyAccent
                    )
                    Text(
                        text = "·",
                        color = Color(0xFF64748B),
                        style = MaterialTheme.typography.labelSmall
                    )
                    Text(
                        text = remainingLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = expiryColor,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = "${CleanDroidFormatters.formatBytes(item.sizeBytes)} · Quarantäne: ${CleanDroidFormatters.formatDateTime(item.quarantinedAtMillis)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFCBD5E1),
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Text(
            text = "Originalpfad: ${item.originalPath}",
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFF94A3B8),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = onRestore) {
                Icon(
                    imageVector = Icons.Outlined.RestoreFromTrash,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = EmeraldSafe
                )
                Spacer(Modifier.width(6.dp))
                Text("Wiederherstellen", color = EmeraldSafe)
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onRequestPurge,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CrimsonBlocked.copy(alpha = 0.2f),
                    contentColor = CrimsonBlocked
                )
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteForever,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("Endgültig löschen")
            }
        }
    }
}

@Composable
private fun SelectableReviewFileRow(
    item: ScannedFileItem,
    checked: Boolean,
    checkboxEnabled: Boolean,
    protectedHint: String?,
    categoryBadge: String?,
    onCheckedChange: (Boolean) -> Unit,
    onOpen: () -> Unit,
    onExclude: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (checkboxEnabled) {
                    Modifier.clickable { onCheckedChange(!checked) }
                } else {
                    Modifier
                }
            ),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = checkboxEnabled
            )
            FileThumbnail(
                path = item.path,
                name = item.name,
                category = item.category
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = item.name,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (protectedHint != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = AmberReview,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = protectedHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberReview,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else if (categoryBadge != null) {
                    Text(
                        text = categoryBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = AmberReview
                    )
                }
                Text(
                    text = "${CleanDroidFormatters.formatBytes(item.sizeBytes)} · ${CleanDroidFormatters.formatDateTime(item.lastModifiedMillis)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = SkyAccent,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
        Text(
            text = item.path,
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFF94A3B8),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onOpen) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = SkyAccent
                )
                Spacer(Modifier.width(4.dp))
                Text("Öffnen", color = SkyAccent)
            }
            TextButton(onClick = onExclude) {
                Icon(
                    imageVector = Icons.Outlined.Block,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = AmberReview
                )
                Spacer(Modifier.width(4.dp))
                Text("Ausschließen", color = AmberReview)
            }
        }
    }
}

@Composable
private fun FileThumbnail(
    path: String,
    name: String,
    category: ScanCategory
) {
    val extension = remember(name) { name.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT) }
    val isMediaPreviewSupported = extension in IMAGE_EXTENSIONS || extension in VIDEO_EXTENSIONS

    var thumbnail by remember(path, extension) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(path, extension, isMediaPreviewSupported) {
        thumbnail = if (isMediaPreviewSupported) {
            loadFileThumbnailBitmap(path, extension)
        } else {
            null
        }
    }

    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(SlateSurfaceHigh)
            .border(1.dp, CARD_BORDER_COLOR, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center
    ) {
        val loaded = thumbnail
        if (loaded != null) {
            Image(
                bitmap = loaded,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = resolveFallbackFileIcon(extension, category),
                contentDescription = null,
                tint = Color(0xFF94A3B8),
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

private suspend fun loadFileThumbnailBitmap(path: String, extension: String): ImageBitmap? =
    withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val file = File(path)
        if (!file.exists() || !file.isFile || !file.canRead()) {
            return@withContext null
        }
        when (extension) {
            in VIDEO_EXTENSIONS -> runCatching {
                ThumbnailUtils.createVideoThumbnail(
                    file,
                    Size(THUMBNAIL_MAX_PX, THUMBNAIL_MAX_PX),
                    null
                )?.asImageBitmap()
            }.getOrNull()

            in IMAGE_EXTENSIONS -> runCatching {
                val boundsOptions = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                BitmapFactory.decodeFile(file.absolutePath, boundsOptions)
                val outWidth = boundsOptions.outWidth
                val outHeight = boundsOptions.outHeight
                if (outWidth <= 0 || outHeight <= 0) {
                    return@runCatching null
                }
                var sampleSize = 1
                while ((outWidth / sampleSize) > THUMBNAIL_MAX_PX * 2 ||
                    (outHeight / sampleSize) > THUMBNAIL_MAX_PX * 2
                ) {
                    sampleSize *= 2
                }
                val decodeOptions = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeFile(file.absolutePath, decodeOptions)?.asImageBitmap()
            }.getOrNull()

            else -> null
        }
    }

@Composable
private fun StickyDryRunActionBar(
    selectedCount: Int,
    totalBytes: Long,
    emptyHint: String,
    buttonLabel: String,
    trashModeEnabled: Boolean,
    summaryPrefix: String? = null,
    onClick: () -> Unit
) {
    Surface(
        color = SlateSurface,
        tonalElevation = 4.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = CARD_BORDER_COLOR)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = summaryPrefix ?: if (selectedCount > 0) {
                            "$selectedCount ausgewählt · ${CleanDroidFormatters.formatBytes(totalBytes)}"
                        } else {
                            emptyHint
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selectedCount > 0) Color(0xFFF1F5F9) else Color(0xFF94A3B8),
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (selectedCount > 0 && trashModeEnabled) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Papierkorb aktiv",
                            style = MaterialTheme.typography.labelSmall,
                            color = EmeraldSafe
                        )
                    }
                }
                Button(
                    onClick = onClick,
                    enabled = selectedCount > 0,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AmberReview,
                        contentColor = Color(0xFF1F1300),
                        disabledContainerColor = SlateSurfaceHigh,
                        disabledContentColor = Color(0xFF64748B)
                    )
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = buttonLabel,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyReviewStateCard(
    title: String,
    subtitle: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurface, RoundedCornerShape(14.dp))
            .border(1.dp, CARD_BORDER_COLOR, RoundedCornerShape(14.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(text = title, fontWeight = FontWeight.SemiBold)
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF94A3B8)
        )
    }
}

@Composable
private fun DirectoryContentsDialog(
    folder: ScannedFileItem,
    onDismiss: () -> Unit
) {
    var state by remember(folder.path) {
        mutableStateOf<DirectoryPreviewState>(DirectoryPreviewState.Loading)
    }
    LaunchedEffect(folder.path) {
        state = DirectoryPreviewState.Loading
        state = withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(folder.path)
                if (!dir.exists() || !dir.isDirectory) {
                    DirectoryPreviewState.Error("Ordner nicht gefunden oder kein gültiges Verzeichnis.")
                } else {
                    val allChildren = dir.listFiles()?.toList().orEmpty()
                    val sortedChildren = allChildren.sortedWith(
                        compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) }
                    )
                    val previewEntries = sortedChildren.take(30).map { child ->
                        DirectoryPreviewEntry(
                            name = child.name,
                            isDirectory = child.isDirectory,
                            sizeBytes = if (child.isFile) child.length().coerceAtLeast(0L) else 0L
                        )
                    }
                    DirectoryPreviewState.Loaded(
                        entries = previewEntries,
                        hasMore = allChildren.size > 30,
                        totalCount = allChildren.size
                    )
                }
            }.getOrElse { error ->
                DirectoryPreviewState.Error(error.message ?: "Ordnerinhalt konnte nicht gelesen werden.")
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateSurface,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(folder.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = folder.path,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF94A3B8),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            when (val current = state) {
                DirectoryPreviewState.Loading -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), color = SkyAccent)
                        Text("Ordnerinhalt wird geladen…", style = MaterialTheme.typography.bodySmall)
                    }
                }

                is DirectoryPreviewState.Error -> {
                    Text(
                        text = current.message,
                        color = CrimsonBlocked,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                is DirectoryPreviewState.Loaded -> {
                    if (current.entries.isEmpty()) {
                        Text(
                            text = "Dieser Ordner ist aktuell leer.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8)
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = if (current.hasMore) {
                                    "Erste 30 von ${current.totalCount} Einträgen:"
                                } else {
                                    "${current.totalCount} ${if (current.totalCount == 1) "Eintrag" else "Einträge"}:"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = SkyAccent
                            )
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 320.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(current.entries) { entry ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(SlateSurfaceHigh, RoundedCornerShape(8.dp))
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = if (entry.isDirectory) {
                                                    Icons.Outlined.Folder
                                                } else {
                                                    Icons.AutoMirrored.Outlined.InsertDriveFile
                                                },
                                                contentDescription = null,
                                                tint = if (entry.isDirectory) AmberReview else SkyAccent,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                text = entry.name,
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = if (entry.isDirectory) {
                                                "Ordner"
                                            } else {
                                                CleanDroidFormatters.formatBytes(entry.sizeBytes)
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = Color(0xFFCBD5E1)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Schließen", color = SkyAccent)
            }
        }
    )
}

@Composable
private fun PurgeConfirmationDialog(
    item: QuarantineItemEntity,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateSurface,
        title = {
            Text("Endgültig löschen?", fontWeight = FontWeight.SemiBold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "„${item.displayName}“ (${CleanDroidFormatters.formatBytes(item.sizeBytes)}) wird unwiderruflich aus der Quarantäne entfernt.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFE2E8F0)
                )
                Text(
                    text = "Eine Wiederherstellung an den Originalpfad ist danach nicht mehr möglich.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CrimsonBlocked
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CrimsonBlocked,
                    contentColor = Color.White
                )
            ) {
                Text("Endgültig löschen")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Abbrechen", color = SkyAccent)
            }
        }
    )
}

private fun buildFileDeleteButtonLabel(count: Int, totalBytes: Long): String {
    val unit = if (count == 1) "Datei" else "Dateien"
    return "$count $unit (${CleanDroidFormatters.formatBytes(totalBytes)}) entfernen (Dry-Run)"
}

private fun resolveFallbackFileIcon(extension: String, category: ScanCategory): ImageVector {
    return when {
        category == ScanCategory.ORPHANED_DIR || category == ScanCategory.EMPTY_DIR -> Icons.Outlined.Folder
        extension in IMAGE_EXTENSIONS -> Icons.Outlined.Image
        extension in VIDEO_EXTENSIONS -> Icons.Outlined.VideoFile
        extension in AUDIO_EXTENSIONS -> Icons.Outlined.AudioFile
        extension in ARCHIVE_EXTENSIONS -> Icons.Outlined.FolderZip
        extension in APK_EXTENSIONS -> Icons.Outlined.Android
        extension == "pdf" || extension == "txt" || extension == "doc" || extension == "docx" ->
            Icons.Outlined.Description
        else -> Icons.AutoMirrored.Outlined.InsertDriveFile
    }
}

private fun isInDownloadsPath(path: String): Boolean {
    val normalized = path.replace('\\', '/').lowercase(Locale.ROOT)
    return normalized.contains("/download/") || normalized.contains("/downloads/")
}

private fun matchesLargeFileFilter(item: ScannedFileItem, filter: LargeFileFilter): Boolean {
    val extension = item.name.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)
    return when (filter) {
        LargeFileFilter.ALL -> true
        LargeFileFilter.VIDEOS -> extension in VIDEO_EXTENSIONS
        LargeFileFilter.ARCHIVES -> extension in ARCHIVE_EXTENSIONS
        LargeFileFilter.DOWNLOADS -> isInDownloadsPath(item.path)
        LargeFileFilter.APKS -> extension in APK_EXTENSIONS
        LargeFileFilter.DOCUMENTS_OTHER ->
            extension !in VIDEO_EXTENSIONS &&
                extension !in ARCHIVE_EXTENSIONS &&
                extension !in APK_EXTENSIONS
    }
}

private fun selectAllExceptPerGroup(
    groups: List<ActiveDuplicateGroup>,
    pickProtected: (List<ScannedFileItem>) -> ScannedFileItem?
): Set<String> {
    val selected = LinkedHashSet<String>()
    for (group in groups) {
        if (group.files.size < 2) continue
        val protected = pickProtected(group.files) ?: group.files.first()
        for (file in group.files) {
            if (file.path != protected.path) {
                selected.add(file.path)
            }
        }
    }
    return selected
}

private fun selectDownloadsCopiesSafely(groups: List<ActiveDuplicateGroup>): Set<String> {
    val selected = LinkedHashSet<String>()
    for (group in groups) {
        if (group.files.size < 2) continue
        val downloadFiles = group.files.filter { isInDownloadsPath(it.path) }
        if (downloadFiles.isEmpty()) continue
        if (downloadFiles.size < group.files.size) {
            downloadFiles.forEach { selected.add(it.path) }
        } else {
            // If all active copies reside in Downloads, always protect the oldest copy.
            val protected = group.files.minWithOrNull(
                compareBy<ScannedFileItem> { it.lastModifiedMillis }.thenBy { it.path }
            ) ?: group.files.first()
            downloadFiles
                .filter { it.path != protected.path }
                .forEach { selected.add(it.path) }
        }
    }
    return selected
}

private fun toggleDuplicateFileSafely(
    currentSelection: Set<String>,
    group: ActiveDuplicateGroup,
    item: ScannedFileItem,
    shouldSelect: Boolean
): Set<String> {
    if (!shouldSelect) {
        return currentSelection - item.path
    }
    val selectedInGroup = group.files.count { it.path in currentSelection }
    val unselectedCount = group.files.size - selectedInGroup
    // Hard UI lock: never allow selecting the last remaining unselected file in any group.
    if (item.path !in currentSelection && unselectedCount <= 1) {
        return currentSelection
    }
    return currentSelection + item.path
}

private fun reconcileDuplicateSelection(
    currentSelection: Set<String>,
    groups: List<ActiveDuplicateGroup>
): Set<String> {
    if (currentSelection.isEmpty() || groups.isEmpty()) {
        return emptySet()
    }
    val validPaths = groups
        .asSequence()
        .flatMap { it.files.asSequence() }
        .mapTo(HashSet()) { it.path }
    val pruned = currentSelection.filterTo(LinkedHashSet()) { it in validPaths }
    for (group in groups) {
        val allActiveSelected = group.files.all { it.path in pruned }
        if (allActiveSelected && group.files.isNotEmpty()) {
            val protected = group.files.minWithOrNull(
                compareBy<ScannedFileItem> { it.lastModifiedMillis }.thenBy { it.path }
            ) ?: group.files.first()
            pruned.remove(protected.path)
        }
    }
    return pruned
}
