package de.cleandroid.pro.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "cleaning_history")
data class CleaningHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestampMillis: Long,
    val triggerSource: String, // "MANUAL_ONE_CLICK", "SELECTIVE_APP", "WORK_MANAGER"
    val measuredFreedBytes: Long,
    val estimatedFreedBytes: Long,
    val itemsCleanedCount: Int,
    val shizukuUsed: Boolean,
    val dryRunVerified: Boolean,
    val summary: String
)

@Entity(tableName = "exclusion_rules")
data class ExclusionRuleEntity(
    @PrimaryKey val targetValue: String,
    val ruleType: String, // "PACKAGE" or "PATH"
    val displayLabel: String,
    val addedAtMillis: Long
)

@Dao
interface CleaningHistoryDao {
    @Query("SELECT * FROM cleaning_history ORDER BY timestampMillis DESC")
    fun observeAllHistory(): Flow<List<CleaningHistoryEntity>>

    @Query("SELECT COALESCE(SUM(measuredFreedBytes), 0) FROM cleaning_history")
    fun observeTotalFreedBytes(): Flow<Long>

    @Query("SELECT COUNT(*) FROM cleaning_history")
    fun observeTotalRuns(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: CleaningHistoryEntity): Long

    @Query("DELETE FROM cleaning_history")
    suspend fun clearHistory()
}

@Dao
interface ExclusionRuleDao {
    @Query("SELECT * FROM exclusion_rules ORDER BY addedAtMillis DESC")
    fun observeAllRules(): Flow<List<ExclusionRuleEntity>>

    @Query("SELECT * FROM exclusion_rules")
    suspend fun getAllRulesSnapshot(): List<ExclusionRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: ExclusionRuleEntity)

    @Query("DELETE FROM exclusion_rules WHERE targetValue = :targetValue")
    suspend fun deleteByTarget(targetValue: String)
}

@Database(
    entities = [CleaningHistoryEntity::class, ExclusionRuleEntity::class],
    version = 1,
    exportSchema = true
)
abstract class CleanDroidDatabase : RoomDatabase() {
    abstract fun historyDao(): CleaningHistoryDao
    abstract fun exclusionDao(): ExclusionRuleDao

    companion object {
        @Volatile
        private var INSTANCE: CleanDroidDatabase? = null

        fun getInstance(context: Context): CleanDroidDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CleanDroidDatabase::class.java,
                    "cleandroid_pro_offline.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
