package de.cleandroid.pro.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.cleandroid.pro.data.local.CleaningHistoryEntity
import de.cleandroid.pro.data.local.StorageSnapshotEntity
import de.cleandroid.pro.domain.model.AppGrowthInfo
import de.cleandroid.pro.ui.CleanDroidFormatters
import de.cleandroid.pro.ui.theme.AmberReview
import de.cleandroid.pro.ui.theme.CrimsonBlocked
import de.cleandroid.pro.ui.theme.EmeraldSafe
import de.cleandroid.pro.ui.theme.SkyAccent
import de.cleandroid.pro.ui.theme.SlateSurface
import de.cleandroid.pro.ui.theme.SlateSurfaceHigh
import java.util.Locale

private val HistoryCardBorder = Color(0xFF293347)
private val HistoryMutedText = Color(0xFF94A3B8)
private val HistoryBodyText = Color(0xFFCBD5E1)
private const val GB_BYTES_DOUBLE = 1024.0 * 1024.0 * 1024.0

@Composable
fun HistoryScreen(
    history: List<CleaningHistoryEntity>,
    totalFreedBytes: Long,
    totalRuns: Int,
    storageSnapshots: List<StorageSnapshotEntity>,
    topGrowingApps: List<AppGrowthInfo>,
    onClearHistory: () -> Unit
) {
    var clearDialogVisible by remember { mutableStateOf(false) }
    val sortedSnapshots = remember(storageSnapshots) {
        storageSnapshots.sortedBy { it.timestampMillis }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Gesamtkarte
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurface, RoundedCornerShape(14.dp))
                    .border(1.dp, HistoryCardBorder, RoundedCornerShape(14.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Real freigegebener Speicher (Gesamt)",
                            color = HistoryMutedText,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = CleanDroidFormatters.formatBytes(totalFreedBytes),
                            style = MaterialTheme.typography.headlineMedium,
                            color = EmeraldSafe,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (totalRuns == 1) "1 Bereinigungslauf" else "$totalRuns Bereinigungsläufe",
                            style = MaterialTheme.typography.bodySmall,
                            color = HistoryBodyText
                        )
                    }
                    OutlinedButton(
                        onClick = { clearDialogVisible = true },
                        enabled = history.isNotEmpty() || totalRuns > 0
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = null,
                            tint = if (history.isNotEmpty() || totalRuns > 0) CrimsonBlocked else HistoryMutedText,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Historie leeren",
                            color = if (history.isNotEmpty() || totalRuns > 0) CrimsonBlocked else HistoryMutedText
                        )
                    }
                }
            }
        }

        // 2. Speicher-Trend-Chart
        item {
            StorageTrendChartCard(sortedSnapshots = sortedSnapshots)
        }

        // 3. Am stärksten gewachsene Apps (7 Tage)
        item {
            TopGrowingAppsCard(topGrowingApps = topGrowingApps)
        }

        // 4. Bereinigungshistorie Header
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.History,
                        contentDescription = null,
                        tint = SkyAccent,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Bereinigungshistorie",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = "${history.size} Einträge",
                    style = MaterialTheme.typography.bodySmall,
                    color = HistoryMutedText
                )
            }
        }

        if (history.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SlateSurface, RoundedCornerShape(12.dp))
                        .border(1.dp, HistoryCardBorder, RoundedCornerShape(12.dp))
                        .padding(16.dp)
                ) {
                    Text(
                        text = "Noch keine Bereinigungen protokolliert. Nach jeder abgeschlossenen Bereinigung erscheint hier der Verlauf mit real freigegebenem Speicher.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HistoryMutedText
                    )
                }
            }
        } else {
            itemsIndexed(
                items = history,
                key = { index, entry -> if (entry.id != 0L) entry.id else "history_$index" }
            ) { _, item ->
                HistoryEntryCard(item = item)
            }
        }
    }

    if (clearDialogVisible) {
        AlertDialog(
            onDismissRequest = { clearDialogVisible = false },
            containerColor = SlateSurface,
            title = { Text("Historie leeren?", fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    text = "Alle protokollierten Bereinigungsläufe werden unwiderruflich entfernt. Speicher-Snapshots und Ausschlussregeln bleiben erhalten.",
                    style = MaterialTheme.typography.bodySmall,
                    color = HistoryBodyText
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        clearDialogVisible = false
                        onClearHistory()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CrimsonBlocked,
                        contentColor = Color.White
                    )
                ) {
                    Text("Leeren", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { clearDialogVisible = false }) {
                    Text("Abbrechen", color = HistoryMutedText)
                }
            }
        )
    }
}

@Composable
private fun StorageTrendChartCard(sortedSnapshots: List<StorageSnapshotEntity>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurface, RoundedCornerShape(14.dp))
            .border(1.dp, HistoryCardBorder, RoundedCornerShape(14.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ShowChart,
                    contentDescription = null,
                    tint = SkyAccent,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Speicher-Trend (Belegter Speicher)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (sortedSnapshots.isNotEmpty()) {
                val latest = sortedSnapshots.last()
                Text(
                    text = CleanDroidFormatters.formatGb(latest.usedBytes),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = SkyAccent,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (sortedSnapshots.size < 2) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurfaceHigh, RoundedCornerShape(10.dp))
                    .padding(14.dp)
            ) {
                val hint = if (sortedSnapshots.size == 1) {
                    val only = sortedSnapshots.first()
                    "1 Snapshot vorhanden (${CleanDroidFormatters.formatGb(only.usedBytes)} belegt am ${CleanDroidFormatters.formatDateTime(only.timestampMillis)}). Ab 2 Snapshots wird hier die Verlaufskurve angezeigt."
                } else {
                    "Noch keine Speicher-Snapshots vorhanden. Nach mindestens 2 Scans oder geplanten Bereinigungen erscheint hier der Speicherverlauf."
                }
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = HistoryMutedText
                )
            }
            return@Column
        }

        val usedValues = sortedSnapshots.map { it.usedBytes.coerceAtLeast(0L) }
        val minUsed = usedValues.min()
        val maxUsed = usedValues.max()
        val rawSpan = (maxUsed - minUsed).coerceAtLeast(0L)
        val padding = if (rawSpan == 0L) {
            maxOf(256L * 1024L * 1024L, (maxUsed * 0.02).toLong())
        } else {
            (rawSpan * 0.15).toLong().coerceAtLeast(1L)
        }
        val axisMin = (minUsed - padding).coerceAtLeast(0L)
        val axisMax = (maxUsed + padding).coerceAtLeast(axisMin + 1L)
        val axisSpan = (axisMax - axisMin).toDouble().coerceAtLeast(1.0)
        val useFineGb = CleanDroidFormatters.formatGb(axisMin) == CleanDroidFormatters.formatGb(axisMax)

        val deltaSinceFirst = sortedSnapshots.last().usedBytes - sortedSnapshots.first().usedBytes

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(164.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .width(66.dp)
                    .fillMaxHeight()
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    text = formatAxisGbLabel(axisMax, useFineGb),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = HistoryMutedText
                )
                Text(
                    text = formatAxisGbLabel(axisMin + (axisMax - axisMin) / 2L, useFineGb),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = HistoryMutedText.copy(alpha = 0.7f)
                )
                Text(
                    text = formatAxisGbLabel(axisMin, useFineGb),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = HistoryMutedText
                )
            }

            Spacer(Modifier.width(10.dp))

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(10.dp))
                    .background(SlateSurfaceHigh)
                    .padding(horizontal = 8.dp, vertical = 10.dp)
            ) {
                val count = usedValues.size
                val chartWidth = size.width
                val chartHeight = size.height

                // Horizontal reference grid lines
                listOf(0f, 0.5f, 1f).forEach { fraction ->
                    val y = chartHeight * fraction
                    drawLine(
                        color = HistoryCardBorder,
                        start = Offset(0f, y),
                        end = Offset(chartWidth, y),
                        strokeWidth = 1.dp.toPx()
                    )
                }

                val points = usedValues.mapIndexed { index, used ->
                    val x = if (count <= 1) chartWidth / 2f else (index.toFloat() / (count - 1).toFloat()) * chartWidth
                    val normalizedY = ((used - axisMin).toDouble() / axisSpan).toFloat().coerceIn(0f, 1f)
                    val y = chartHeight * (1f - normalizedY)
                    Offset(x, y)
                }

                val linePath = Path().apply {
                    points.forEachIndexed { index, pt ->
                        if (index == 0) moveTo(pt.x, pt.y) else lineTo(pt.x, pt.y)
                    }
                }

                val fillPath = Path().apply {
                    addPath(linePath)
                    lineTo(points.last().x, chartHeight)
                    lineTo(points.first().x, chartHeight)
                    close()
                }

                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            SkyAccent.copy(alpha = 0.34f),
                            SkyAccent.copy(alpha = 0.02f)
                        ),
                        startY = 0f,
                        endY = chartHeight
                    )
                )

                drawPath(
                    path = linePath,
                    color = SkyAccent,
                    style = Stroke(
                        width = 2.5.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )

                points.forEachIndexed { index, pt ->
                    val isLast = index == points.lastIndex
                    drawCircle(
                        color = SlateSurfaceHigh,
                        radius = if (isLast) 5.5.dp.toPx() else 3.5.dp.toPx(),
                        center = pt
                    )
                    drawCircle(
                        color = if (isLast) EmeraldSafe else SkyAccent,
                        radius = if (isLast) 3.8.dp.toPx() else 2.4.dp.toPx(),
                        center = pt
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = CleanDroidFormatters.formatDateTime(sortedSnapshots.first().timestampMillis),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = HistoryMutedText
            )
            Text(
                text = CleanDroidFormatters.formatDateTime(sortedSnapshots.last().timestampMillis),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = HistoryMutedText
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${sortedSnapshots.size} Snapshots · Min ${CleanDroidFormatters.formatGb(minUsed)} · Max ${CleanDroidFormatters.formatGb(maxUsed)}",
                style = MaterialTheme.typography.bodySmall,
                color = HistoryMutedText
            )
            val (deltaText, deltaColor) = when {
                deltaSinceFirst < 0L -> "-${CleanDroidFormatters.formatBytes(-deltaSinceFirst)}" to EmeraldSafe
                deltaSinceFirst > 0L -> "+${CleanDroidFormatters.formatBytes(deltaSinceFirst)}" to AmberReview
                else -> "±0 B" to HistoryMutedText
            }
            Text(
                text = deltaText,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = deltaColor
            )
        }
    }
}

@Composable
private fun TopGrowingAppsCard(topGrowingApps: List<AppGrowthInfo>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurface, RoundedCornerShape(14.dp))
            .border(1.dp, HistoryCardBorder, RoundedCornerShape(14.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.TrendingUp,
                contentDescription = null,
                tint = AmberReview,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = "Am stärksten gewachsene Apps (7 Tage)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (topGrowingApps.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SlateSurfaceHigh, RoundedCornerShape(10.dp))
                    .padding(12.dp)
            ) {
                Text(
                    text = "Noch kein messbares App-Wachstum über 7 Tage erfasst. Sobald mindestens zwei Scans über die Zeit vorliegen, werden Zuwächse hier gelistet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = HistoryMutedText
                )
            }
        } else {
            topGrowingApps.forEachIndexed { index, app ->
                if (index > 0) {
                    HorizontalDivider(color = HistoryCardBorder)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = app.appName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${app.packageName} · Aktuell: ${CleanDroidFormatters.formatBytes(app.currentBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = HistoryMutedText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(AmberReview.copy(alpha = 0.16f))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "+${CleanDroidFormatters.formatBytes(app.deltaBytes)}",
                            color = AmberReview,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryEntryCard(item: CleaningHistoryEntity) {
    val (triggerLabel, triggerColor) = mapTriggerBadge(item.triggerSource)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SlateSurface, RoundedCornerShape(12.dp))
            .border(1.dp, HistoryCardBorder, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = CleanDroidFormatters.formatDateTime(item.timestampMillis),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = HistoryBodyText
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(triggerColor.copy(alpha = 0.16f))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = triggerLabel,
                        color = triggerColor,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Text(
                text = CleanDroidFormatters.formatBytes(item.measuredFreedBytes),
                color = EmeraldSafe,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.bodyMedium
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (item.itemsCleanedCount == 1) "1 Element bereinigt" else "${item.itemsCleanedCount} Elemente bereinigt",
                style = MaterialTheme.typography.labelSmall,
                color = HistoryMutedText
            )
            if (item.shizukuUsed) {
                Text(
                    text = "Shizuku aktiv",
                    style = MaterialTheme.typography.labelSmall,
                    color = SkyAccent
                )
            }
        }

        Text(
            text = item.summary,
            style = MaterialTheme.typography.bodySmall,
            color = HistoryBodyText
        )
    }
}

private fun mapTriggerBadge(triggerSource: String): Pair<String, Color> = when (triggerSource) {
    "MANUAL_ONE_CLICK" -> "One-Click" to EmeraldSafe
    "SELECTIVE_APP" -> "App-Auswahl" to SkyAccent
    "WORK_MANAGER" -> "Zeitplan" to SkyAccent
    "MANUAL_REVIEW" -> "Manuell" to AmberReview
    "TRIM_CACHES" -> "Cache-Trim" to SkyAccent
    else -> triggerSource to HistoryMutedText
}

private fun formatAxisGbLabel(bytes: Long, finePrecision: Boolean): String {
    val safe = bytes.coerceAtLeast(0L)
    return if (finePrecision) {
        String.format(Locale.GERMANY, "%.2f GB", safe / GB_BYTES_DOUBLE)
    } else {
        CleanDroidFormatters.formatGb(safe)
    }
}
