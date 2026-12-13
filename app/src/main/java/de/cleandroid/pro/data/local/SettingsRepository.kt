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
    val onboardingCompleted: Boolean = false
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val SCHEDULE_FREQ = stringPreferencesKey("schedule_frequency")
        val NOTIFICATIONS = booleanPreferencesKey("notifications_enabled")
        val EXCLUDE_WORK_PROFILE = booleanPreferencesKey("exclude_work_profile")
        val LARGE_FILE_MB = longPreferencesKey("large_file_mb")
        val OLD_APK_DAYS = longPreferencesKey("old_apk_days")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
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
            onboardingCompleted = prefs[Keys.ONBOARDING_DONE] ?: false
        )
    }

    suspend fun currentSettings(): CleanDroidSettings = settingsFlow.first()

    suspend fun setScheduleFrequency(frequency: ScheduleFrequency) {
        context.cleanDroidDataStore.edit { it[Keys.SCHEDULE_FREQ] = frequency.name }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        context.cleanDroidDataStore.edit { it[Keys.NOTIFICATIONS] = enabled }
    }

    suspend fun setLargeFileThresholdMb(mb: Long) {
        context.cleanDroidDataStore.edit { it[Keys.LARGE_FILE_MB] = mb.coerceIn(25L, 2048L) }
    }

    suspend fun setOnboardingCompleted(done: Boolean) {
        context.cleanDroidDataStore.edit { it[Keys.ONBOARDING_DONE] = done }
    }
}
