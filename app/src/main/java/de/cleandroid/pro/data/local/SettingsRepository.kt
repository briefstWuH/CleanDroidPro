package de.cleandroid.pro.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import de.cleandroid.pro.domain.model.ScheduleFrequency
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.cleanDroidDataStore: DataStore<Preferences> by preferencesDataStore(name = "cleandroid_prefs")

data class CleanDroidSettings(
    val scheduleFrequency: ScheduleFrequency = ScheduleFrequency.OFF,
    val notificationsEnabled: Boolean = true,
    val excludeWorkProfileByDefault: Boolean = true,
    val largeFileThresholdMb: Long = 100L,
    val oldApkDaysThreshold: Long = 14L,
    val onboardingCompleted: Boolean = false,
    val scheduleRequireCharging: Boolean = false,
    val scheduleCleanAppCaches: Boolean = true,
    val scheduleCleanTempFiles: Boolean = true,
    val scheduleCleanOldApks: Boolean = true,
    val scheduleCleanIncompleteDownloads: Boolean = true,
    val tempFileMinAgeHours: Long = 24L,
    val trashModeEnabled: Boolean = true,
    val quarantineRetentionDays: Long = 7L
) {
    /** Returns a copy with all numeric threshold fields clamped to supported bounds. */
    fun clamped(): CleanDroidSettings = copy(
        largeFileThresholdMb = largeFileThresholdMb.coerceIn(MIN_LARGE_FILE_MB, MAX_LARGE_FILE_MB),
        oldApkDaysThreshold = oldApkDaysThreshold.coerceIn(MIN_OLD_APK_DAYS, MAX_OLD_APK_DAYS),
        tempFileMinAgeHours = tempFileMinAgeHours.coerceIn(MIN_TEMP_AGE_HOURS, MAX_TEMP_AGE_HOURS),
        quarantineRetentionDays = quarantineRetentionDays.coerceIn(MIN_QUARANTINE_DAYS, MAX_QUARANTINE_DAYS)
    )

    companion object {
        const val MIN_LARGE_FILE_MB = 25L
        const val MAX_LARGE_FILE_MB = 2048L
        const val MIN_OLD_APK_DAYS = 1L
        const val MAX_OLD_APK_DAYS = 365L
        const val MIN_TEMP_AGE_HOURS = 1L
        const val MAX_TEMP_AGE_HOURS = 168L
        const val MIN_QUARANTINE_DAYS = 1L
        const val MAX_QUARANTINE_DAYS = 30L
    }
}

class SettingsRepository(private val context: Context) {

    private object Keys {
        val SCHEDULE_FREQ = stringPreferencesKey("schedule_frequency")
        val NOTIFICATIONS = booleanPreferencesKey("notifications_enabled")
        val EXCLUDE_WORK_PROFILE = booleanPreferencesKey("exclude_work_profile")
        val LARGE_FILE_MB = longPreferencesKey("large_file_mb")
        val OLD_APK_DAYS = longPreferencesKey("old_apk_days")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val SCHEDULE_REQUIRE_CHARGING = booleanPreferencesKey("schedule_require_charging")
        val SCHEDULE_CLEAN_CACHES = booleanPreferencesKey("schedule_clean_app_caches")
        val SCHEDULE_CLEAN_TEMP = booleanPreferencesKey("schedule_clean_temp_files")
        val SCHEDULE_CLEAN_OLD_APKS = booleanPreferencesKey("schedule_clean_old_apks")
        val SCHEDULE_CLEAN_INCOMPLETE_DOWNLOADS = booleanPreferencesKey("schedule_clean_incomplete_downloads")
        val TEMP_FILE_MIN_AGE_HOURS = longPreferencesKey("temp_file_min_age_hours")
        val TRASH_MODE_ENABLED = booleanPreferencesKey("trash_mode_enabled")
        val QUARANTINE_RETENTION_DAYS = longPreferencesKey("quarantine_retention_days")
    }

    val settingsFlow: Flow<CleanDroidSettings> = context.cleanDroidDataStore.data.map { prefs ->
        CleanDroidSettings(
            scheduleFrequency = prefs[Keys.SCHEDULE_FREQ]
                ?.let { runCatching { ScheduleFrequency.valueOf(it) }.getOrNull() }
                ?: ScheduleFrequency.OFF,
            notificationsEnabled = prefs[Keys.NOTIFICATIONS] ?: true,
            excludeWorkProfileByDefault = prefs[Keys.EXCLUDE_WORK_PROFILE] ?: true,
            largeFileThresholdMb = prefs[Keys.LARGE_FILE_MB] ?: 100L,
            oldApkDaysThreshold = prefs[Keys.OLD_APK_DAYS] ?: 14L,
            onboardingCompleted = prefs[Keys.ONBOARDING_DONE] ?: false,
            scheduleRequireCharging = prefs[Keys.SCHEDULE_REQUIRE_CHARGING] ?: false,
            scheduleCleanAppCaches = prefs[Keys.SCHEDULE_CLEAN_CACHES] ?: true,
            scheduleCleanTempFiles = prefs[Keys.SCHEDULE_CLEAN_TEMP] ?: true,
            scheduleCleanOldApks = prefs[Keys.SCHEDULE_CLEAN_OLD_APKS] ?: true,
            scheduleCleanIncompleteDownloads = prefs[Keys.SCHEDULE_CLEAN_INCOMPLETE_DOWNLOADS] ?: true,
            tempFileMinAgeHours = prefs[Keys.TEMP_FILE_MIN_AGE_HOURS] ?: 24L,
            trashModeEnabled = prefs[Keys.TRASH_MODE_ENABLED] ?: true,
            quarantineRetentionDays = prefs[Keys.QUARANTINE_RETENTION_DAYS] ?: 7L
        ).clamped()
    }

    suspend fun currentSettings(): CleanDroidSettings = settingsFlow.first()

    suspend fun setScheduleFrequency(frequency: ScheduleFrequency) {
        context.cleanDroidDataStore.edit { it[Keys.SCHEDULE_FREQ] = frequency.name }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        context.cleanDroidDataStore.edit { it[Keys.NOTIFICATIONS] = enabled }
    }

    suspend fun setLargeFileThresholdMb(mb: Long) {
        context.cleanDroidDataStore.edit {
            it[Keys.LARGE_FILE_MB] = mb.coerceIn(
                CleanDroidSettings.MIN_LARGE_FILE_MB,
                CleanDroidSettings.MAX_LARGE_FILE_MB
            )
        }
    }

    suspend fun setOnboardingCompleted(done: Boolean) {
        context.cleanDroidDataStore.edit { it[Keys.ONBOARDING_DONE] = done }
    }

    suspend fun setOldApkDaysThreshold(days: Long) {
        context.cleanDroidDataStore.edit {
            it[Keys.OLD_APK_DAYS] = days.coerceIn(
                CleanDroidSettings.MIN_OLD_APK_DAYS,
                CleanDroidSettings.MAX_OLD_APK_DAYS
            )
        }
    }

    suspend fun setTempFileMinAgeHours(hours: Long) {
        context.cleanDroidDataStore.edit {
            it[Keys.TEMP_FILE_MIN_AGE_HOURS] = hours.coerceIn(
                CleanDroidSettings.MIN_TEMP_AGE_HOURS,
                CleanDroidSettings.MAX_TEMP_AGE_HOURS
            )
        }
    }

    suspend fun setExcludeWorkProfile(enabled: Boolean) {
        context.cleanDroidDataStore.edit { it[Keys.EXCLUDE_WORK_PROFILE] = enabled }
    }

    suspend fun setScheduleRequireCharging(enabled: Boolean) {
        context.cleanDroidDataStore.edit { it[Keys.SCHEDULE_REQUIRE_CHARGING] = enabled }
    }

    suspend fun setScheduleCategories(
        caches: Boolean,
        temp: Boolean,
        oldApks: Boolean,
        incompleteDownloads: Boolean
    ) {
        context.cleanDroidDataStore.edit { prefs ->
            prefs[Keys.SCHEDULE_CLEAN_CACHES] = caches
            prefs[Keys.SCHEDULE_CLEAN_TEMP] = temp
            prefs[Keys.SCHEDULE_CLEAN_OLD_APKS] = oldApks
            prefs[Keys.SCHEDULE_CLEAN_INCOMPLETE_DOWNLOADS] = incompleteDownloads
        }
    }

    suspend fun setTrashModeEnabled(enabled: Boolean) {
        context.cleanDroidDataStore.edit { it[Keys.TRASH_MODE_ENABLED] = enabled }
    }

    suspend fun setQuarantineRetentionDays(days: Long) {
        context.cleanDroidDataStore.edit {
            it[Keys.QUARANTINE_RETENTION_DAYS] = days.coerceIn(
                CleanDroidSettings.MIN_QUARANTINE_DAYS,
                CleanDroidSettings.MAX_QUARANTINE_DAYS
            )
        }
    }

    suspend fun applyAll(settings: CleanDroidSettings) {
        val safe = settings.clamped()
        context.cleanDroidDataStore.edit { prefs ->
            prefs[Keys.SCHEDULE_FREQ] = safe.scheduleFrequency.name
            prefs[Keys.NOTIFICATIONS] = safe.notificationsEnabled
            prefs[Keys.EXCLUDE_WORK_PROFILE] = safe.excludeWorkProfileByDefault
            prefs[Keys.LARGE_FILE_MB] = safe.largeFileThresholdMb
            prefs[Keys.OLD_APK_DAYS] = safe.oldApkDaysThreshold
            prefs[Keys.ONBOARDING_DONE] = safe.onboardingCompleted
            prefs[Keys.SCHEDULE_REQUIRE_CHARGING] = safe.scheduleRequireCharging
            prefs[Keys.SCHEDULE_CLEAN_CACHES] = safe.scheduleCleanAppCaches
            prefs[Keys.SCHEDULE_CLEAN_TEMP] = safe.scheduleCleanTempFiles
            prefs[Keys.SCHEDULE_CLEAN_OLD_APKS] = safe.scheduleCleanOldApks
            prefs[Keys.SCHEDULE_CLEAN_INCOMPLETE_DOWNLOADS] = safe.scheduleCleanIncompleteDownloads
            prefs[Keys.TEMP_FILE_MIN_AGE_HOURS] = safe.tempFileMinAgeHours
            prefs[Keys.TRASH_MODE_ENABLED] = safe.trashModeEnabled
            prefs[Keys.QUARANTINE_RETENTION_DAYS] = safe.quarantineRetentionDays
        }
    }
}
