package de.cleandroid.pro.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.cleandroid.pro.domain.model.AppStorageInfo
import de.cleandroid.pro.domain.model.ShizukuConnectionState
import de.cleandroid.pro.shizuku.ShizukuCapabilities
import de.cleandroid.pro.ui.CleanDroidFormatters
import de.cleandroid.pro.ui.theme.AmberReview
import de.cleandroid.pro.ui.theme.CrimsonBlocked
import de.cleandroid.pro.ui.theme.EmeraldSafe
import de.cleandroid.pro.ui.theme.ObsidianCanvas
import de.cleandroid.pro.ui.theme.SkyAccent
import de.cleandroid.pro.ui.theme.SlateSurface
import de.cleandroid.pro.ui.theme.SlateSurfaceHigh
import de.cleandroid.pro.util.PermissionHelper

private const val TEN_MB_BYTES = 10L * 1024L * 1024L
private const val APPS_THIRTY_DAYS_MILLIS = 30L * 24L * 60L * 60L * 1000L
private val AppsBorderColor = Color(0xFF293347)
private val AppsMutedColor = Color(0xFF94A3B8)

private enum class AppSortOption(val label: String) {
    CACHE("Cache"),
    TOTAL("Gesamt"),
    DATA("Daten"),
    UNUSED("Lange ungenutzt"),
    NAME("Name")
}

private enum class AppFilterOption(val label: String) {
    ALL("Alle"),
    USER("Nutzer-Apps"),
    SYSTEM("System"),
    CACHE_GT_10MB("Cache > 10 MB"),
    UNUSED_30D("> 30T ungenutzt"),
    EXCLUDED("Ausgeschlossen")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppsScreen(
    apps: List<AppStorageInfo>,
    shizukuState: ShizukuConnectionState,
    shizukuCapabilities: ShizukuCapabilities = ShizukuCapabilities(),
    accessibilityActive: Boolean = false,
    onCleanSelectedApps: (Set<String>) -> Unit,
    onStartBulkTrimCaches: () -> Unit = {},
    onRefreshAppCaches: (Collection<String>) -> Unit = {},
    onExcludePackage: (packageName: String, appName: String) -> Unit,
    onRemoveExclusion: (packageName: String) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var sortOption by rememberSaveable { mutableStateOf(AppSortOption.CACHE) }
    var filterOption by rememberSaveable { mutableStateOf(AppFilterOption.ALL) }
    var selectedPackages by rememberSaveable { mutableStateOf(setOf<String>()) }
    var lastOpenedNativePkg by rememberSaveable { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val returnedPkg = lastOpenedNativePkg
                if (returnedPkg != null) {
                    lastOpenedNativePkg = null
                    onRefreshAppCaches(listOf(returnedPkg))
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val cleanablePackages = remember(apps) {
        apps.filter { it.cacheCleanable }.map { it.packageName }.toSet()
    }

    LaunchedEffect(cleanablePackages) {
        val pruned = selectedPackages.intersect(cleanablePackages)
        if (pruned != selectedPackages) {
            selectedPackages = pruned
        }
    }

    val referenceNowMillis = remember(apps) { System.currentTimeMillis() }

    val filteredAndSortedApps = remember(apps, searchQuery, sortOption, filterOption, referenceNowMillis) {
        val query = searchQuery.trim()
        val filtered = apps.filter { app ->
            val matchesQuery = query.isEmpty() ||
                app.appName.contains(query, ignoreCase = true) ||
                app.packageName.contains(query, ignoreCase = true)
            if (!matchesQuery) return@filter false

            when (filterOption) {
                AppFilterOption.ALL -> true
                AppFilterOption.USER -> !app.isSystemApp
                AppFilterOption.SYSTEM -> app.isSystemApp
                AppFilterOption.CACHE_GT_10MB -> app.cacheBytes > TEN_MB_BYTES
                AppFilterOption.UNUSED_30D -> isUnusedOver30Days(app.lastUsedMillis, referenceNowMillis)
                AppFilterOption.EXCLUDED -> app.isExcluded
            }
        }

        when (sortOption) {
            AppSortOption.CACHE -> filtered.sortedWith(
                compareByDescending<AppStorageInfo> { it.cacheBytes }
                    .thenByDescending { it.totalBytes }
                    .thenBy { it.appName.lowercase() }
            )
            AppSortOption.TOTAL -> filtered.sortedWith(
                compareByDescending<AppStorageInfo> { it.totalBytes }
                    .thenByDescending { it.cacheBytes }
                    .thenBy { it.appName.lowercase() }
            )
            AppSortOption.DATA -> filtered.sortedWith(
                compareByDescending<AppStorageInfo> { it.dataBytes }
                    .thenByDescending { it.totalBytes }
                    .thenBy { it.appName.lowercase() }
            )
            AppSortOption.UNUSED -> filtered.sortedWith(
                compareBy<AppStorageInfo> {
                    val lastUsed = it.lastUsedMillis
                    if (lastUsed == null || lastUsed <= 0L) Long.MAX_VALUE else lastUsed
                }
                    .thenByDescending { it.totalBytes }
                    .thenBy { it.appName.lowercase() }
            )
            AppSortOption.NAME -> filtered.sortedWith(
                compareBy<AppStorageInfo> { it.appName.lowercase() }
                    .thenBy { it.packageName }
            )
        }
    }

    val selectedApps = remember(apps, selectedPackages) {
        apps.filter { it.packageName in selectedPackages && it.cacheCleanable }
    }
    val selectedCacheBytes = remember(selectedApps) { selectedApps.sumOf { it.cacheBytes } }
    val filteredCleanablePackages = remember(filteredAndSortedApps) {
        filteredAndSortedApps.filter { it.cacheCleanable }.map { it.packageName }.toSet()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(ObsidianCanvas)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("App-Name oder Paketname suchen…") },
                leadingIcon = {
                    Icon(Icons.Outlined.Search, contentDescription = null)
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Suche löschen")
                        }
                    }
                }
            )

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(AppSortOption.entries) { option ->
                    FilterChip(
                        selected = sortOption == option,
                        onClick = { sortOption = option },
                        label = { Text("Sort: ${option.label}") }
                    )
                }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(AppFilterOption.entries) { option ->
                    FilterChip(
                        selected = filterOption == option,
                        onClick = { filterOption = option },
                        label = { Text(option.label) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${filteredAndSortedApps.size} von ${apps.size} Apps" + when {
                        shizukuState != ShizukuConnectionState.CONNECTED_READY -> " · Fallback aktiv"
                        shizukuCapabilities.probed && !shizukuCapabilities.cacheOnlySupported -> " · Android 15+ Hybrid-Modus"
                        else -> ""
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = AppsMutedColor
                )
                if (filteredCleanablePackages.isNotEmpty()) {
                    val allFilteredSelected = filteredCleanablePackages.all { it in selectedPackages }
                    TextButton(
                        onClick = {
                            selectedPackages = if (allFilteredSelected) {
                                selectedPackages - filteredCleanablePackages
                            } else {
                                selectedPackages + filteredCleanablePackages
                            }
                        }
                    ) {
                        Text(
                            text = if (allFilteredSelected) "Auswahl aufheben" else "Bereinigbare wählen",
                            color = SkyAccent
                        )
                    }
                }
            }
        }

        val trimSupported = shizukuState == ShizukuConnectionState.CONNECTED_READY &&
            shizukuCapabilities.probed &&
            shizukuCapabilities.trimCachesSupported

        val shizukuAutoActive = shizukuState == ShizukuConnectionState.CONNECTED_READY &&
            shizukuCapabilities.uiAutomationSupported

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "auto_cache_guidance_banner") {
                val accent = if (shizukuAutoActive || accessibilityActive) EmeraldSafe else SkyAccent
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(accent.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
                        .border(1.dp, accent.copy(alpha = 0.40f), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (shizukuAutoActive) {
                        Text(
                            text = "Shizuku Auto-Cache aktiv (ohne manuellen Klick)",
                            style = MaterialTheme.typography.labelLarge,
                            color = EmeraldSafe,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Ausgewählte Einzel-Apps werden via Shizuku automatisch bis ‚Cache leeren‘ bereinigt und überprüft; unten steht zusätzlich der systemweite Cache-Trim bereit.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCBD5E1)
                        )
                    } else if (accessibilityActive) {
                        Text(
                            text = "Auto-Cache-Assistent aktiv",
                            style = MaterialTheme.typography.labelLarge,
                            color = EmeraldSafe,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Ausgewählte Apps werden nach Dry-Run automatisch über ‚Speicher & Cache‘ → ‚Cache leeren‘ bereinigt.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCBD5E1)
                        )
                    } else {
                        Text(
                            text = "Android App-Info → automatisch weiter bis ‚Cache leeren‘",
                            style = MaterialTheme.typography.labelLarge,
                            color = SkyAccent,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Android öffnet standardmäßig nur die App-Info-Seite. Aktiviere optional den Auto-Cache-Assistenten, damit CleanDroid selbst auf ‚Speicher & Cache‘ → ‚Cache leeren‘ tippt.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCBD5E1)
                        )
                        OutlinedButton(
                            onClick = {
                                val launched = PermissionHelper.launchIntentSafely(
                                    context,
                                    PermissionHelper.createAccessibilitySettingsIntent()
                                )
                                if (!launched) {
                                    onShowMessage("Bedienungshilfe-Einstellungen konnten nicht geöffnet werden.")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Auto-Cache-Assistent aktivieren (Bedienungshilfe)")
                        }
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
                            Text("Eingeschränkte Einstellungen erlauben (⋮)", color = AmberReview)
                        }
                    }

                    if (trimSupported) {
                        OutlinedButton(
                            onClick = onStartBulkTrimCaches,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Alle App-Caches automatisch trimmen (pm trim-caches)")
                        }
                    }
                }
            }

            if (filteredAndSortedApps.isEmpty()) {
                item {
                    Text(
                        text = if (apps.isEmpty()) {
                            "Noch keine App-Daten geladen. Starte oben einen Scan."
                        } else {
                            "Keine Apps entsprechen den aktuellen Such- oder Filterkriterien."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppsMutedColor,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SlateSurface, RoundedCornerShape(12.dp))
                            .border(1.dp, AppsBorderColor, RoundedCornerShape(12.dp))
                            .padding(16.dp)
                    )
                }
            } else {
                items(filteredAndSortedApps, key = { it.packageName }) { app ->
                    val isSelected = app.packageName in selectedPackages
                    val isUnused = isUnusedOver30Days(app.lastUsedMillis, referenceNowMillis)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SlateSurface, RoundedCornerShape(12.dp))
                            .border(
                                width = 1.dp,
                                color = if (isSelected) SkyAccent.copy(alpha = 0.7f) else AppsBorderColor,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .then(
                                if (app.cacheCleanable) {
                                    Modifier.clickable {
                                        selectedPackages = if (isSelected) {
                                            selectedPackages - app.packageName
                                        } else {
                                            selectedPackages + app.packageName
                                        }
                                    }
                                } else {
                                    Modifier
                                }
                            )
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (app.cacheCleanable) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        selectedPackages = if (checked) {
                                            selectedPackages + app.packageName
                                        } else {
                                            selectedPackages - app.packageName
                                        }
                                    }
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = app.appName,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = app.packageName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AppsMutedColor,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.size(8.dp))
                            Text(
                                text = CleanDroidFormatters.formatBytes(app.totalBytes),
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        if (app.isWorkProfileOrManaged || app.isProtectedSystemPackage || app.isExcluded) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (app.isWorkProfileOrManaged) {
                                    AppStatusBadge("Arbeitsprofil geschützt", CrimsonBlocked)
                                }
                                if (app.isProtectedSystemPackage) {
                                    AppStatusBadge("Systemschutz", CrimsonBlocked)
                                }
                                if (app.isExcluded) {
                                    AppStatusBadge("Ausgeschlossen", AmberReview)
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(SlateSurfaceHigh, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Cache: ${CleanDroidFormatters.formatBytes(app.cacheBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = SkyAccent,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "Daten: ${CleanDroidFormatters.formatBytes(app.dataBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFCBD5E1),
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "Gesamt: ${CleanDroidFormatters.formatBytes(app.totalBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFE2E8F0),
                                fontFamily = FontFamily.Monospace
                            )
                        }

                        Text(
                            text = "Zuletzt genutzt: ${CleanDroidFormatters.formatLastUsed(app.lastUsedMillis)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isUnused) AmberReview else AppsMutedColor
                        )

                        if (isUnused) {
                            Text(
                                text = "Selten genutzt – über Android-Dialog direkt archivierbar (ab Android 15) oder deinstallierbar.",
                                style = MaterialTheme.typography.labelSmall,
                                color = AmberReview
                            )
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (app.cacheCleanable) {
                                TextButton(
                                    onClick = { onCleanSelectedApps(setOf(app.packageName)) }
                                ) {
                                    Text("Cache leeren", color = EmeraldSafe)
                                }
                            }
                            TextButton(
                                onClick = {
                                    lastOpenedNativePkg = app.packageName
                                    val launched = PermissionHelper.launchIntentSafely(
                                        context,
                                        PermissionHelper.createNativeAppDetailsIntent(app.packageName)
                                    )
                                    if (!launched) {
                                        lastOpenedNativePkg = null
                                        onShowMessage(
                                            "Android-App-Einstellungen für ${app.appName} konnten nicht geöffnet werden."
                                        )
                                    }
                                }
                            ) {
                                Text("Android-Dialog")
                            }
                            if (app.isExcluded) {
                                TextButton(onClick = { onRemoveExclusion(app.packageName) }) {
                                    Text("Reaktivieren", color = SkyAccent)
                                }
                            } else if (!app.isWorkProfileOrManaged) {
                                TextButton(
                                    onClick = { onExcludePackage(app.packageName, app.appName) }
                                ) {
                                    Text("Ausschließen", color = AmberReview)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (selectedApps.isNotEmpty()) {
            Surface(
                color = SlateSurface,
                tonalElevation = 6.dp,
                shadowElevation = 8.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, AppsBorderColor)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Button(
                        onClick = {
                            onCleanSelectedApps(selectedApps.map { it.packageName }.toSet())
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EmeraldSafe,
                            contentColor = Color(0xFF052E16)
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CleaningServices,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(
                            text = "${selectedApps.size} Apps (${CleanDroidFormatters.formatBytes(selectedCacheBytes)} Cache) leeren (Dry-Run)",
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppStatusBadge(label: String, color: Color) {
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun isUnusedOver30Days(lastUsedMillis: Long?, nowMillis: Long): Boolean {
    if (lastUsedMillis == null || lastUsedMillis <= 0L) return false
    return (nowMillis - lastUsedMillis) > APPS_THIRTY_DAYS_MILLIS
}
