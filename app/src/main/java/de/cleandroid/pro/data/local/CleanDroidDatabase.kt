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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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

@Entity(tableName = "storage_snapshots")
data class StorageSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestampMillis: Long,
    val totalBytes: Long,
    val usedBytes: Long,
    val availableBytes: Long,
    val safeReclaimableBytes: Long
)

@Entity(tableName = "app_size_snapshots")
data class AppSizeSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val snapshotTimestampMillis: Long,
    val packageName: String,
    val appName: String,
    val totalBytes: Long,
    val cacheBytes: Long
)

@Entity(tableName = "quarantine_items")
data class QuarantineItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val originalPath: String,
    val quarantinePath: String,
    val displayName: String,
    val sizeBytes: Long,
    val category: String,
    val quarantinedAtMillis: Long,
    val expiresAtMillis: Long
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

@Dao
interface StorageSnapshotDao {
    @Query("SELECT * FROM storage_snapshots ORDER BY timestampMillis DESC LIMIT :limit")
    fun observeRecentSnapshots(limit: Int = 30): Flow<List<StorageSnapshotEntity>>

    @Query("SELECT * FROM storage_snapshots ORDER BY timestampMillis DESC LIMIT 1")
    suspend fun getLatestSnapshot(): StorageSnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSnapshot(snapshot: StorageSnapshotEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAppSnapshots(items: List<AppSizeSnapshotEntity>)

    @Query("SELECT * FROM app_size_snapshots WHERE snapshotTimestampMillis >= :sinceMillis ORDER BY snapshotTimestampMillis ASC")
    fun observeAppSnapshotsSince(sinceMillis: Long): Flow<List<AppSizeSnapshotEntity>>

    @Query("SELECT * FROM app_size_snapshots WHERE snapshotTimestampMillis >= :sinceMillis ORDER BY snapshotTimestampMillis ASC")
    suspend fun getAppSnapshotsSince(sinceMillis: Long): List<AppSizeSnapshotEntity>

    @Query("DELETE FROM storage_snapshots WHERE timestampMillis < :cutoffMillis")
    suspend fun pruneStorageSnapshotsOlderThan(cutoffMillis: Long)

    @Query("DELETE FROM app_size_snapshots WHERE snapshotTimestampMillis < :cutoffMillis")
    suspend fun pruneAppSnapshotsOlderThan(cutoffMillis: Long)
}

@Dao
interface QuarantineDao {
    @Query("SELECT * FROM quarantine_items ORDER BY quarantinedAtMillis DESC")
    fun observeAll(): Flow<List<QuarantineItemEntity>>

    @Query("SELECT * FROM quarantine_items ORDER BY quarantinedAtMillis DESC")
    suspend fun getAllSnapshot(): List<QuarantineItemEntity>

    @Query("SELECT * FROM quarantine_items WHERE expiresAtMillis <= :nowMillis ORDER BY expiresAtMillis ASC")
    suspend fun getExpired(nowMillis: Long): List<QuarantineItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: QuarantineItemEntity): Long

    @Query("DELETE FROM quarantine_items WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Database(
    entities = [
        CleaningHistoryEntity::class,
        ExclusionRuleEntity::class,
        StorageSnapshotEntity::class,
        AppSizeSnapshotEntity::class,
        QuarantineItemEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class CleanDroidDatabase : RoomDatabase() {
    abstract fun historyDao(): CleaningHistoryDao
    abstract fun exclusionDao(): ExclusionRuleDao
    abstract fun snapshotDao(): StorageSnapshotDao
    abstract fun quarantineDao(): QuarantineDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `storage_snapshots` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `timestampMillis` INTEGER NOT NULL,
                        `totalBytes` INTEGER NOT NULL,
                        `usedBytes` INTEGER NOT NULL,
                        `availableBytes` INTEGER NOT NULL,
                        `safeReclaimableBytes` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `app_size_snapshots` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `snapshotTimestampMillis` INTEGER NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `appName` TEXT NOT NULL,
                        `totalBytes` INTEGER NOT NULL,
                        `cacheBytes` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `quarantine_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `originalPath` TEXT NOT NULL,
                        `quarantinePath` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `category` TEXT NOT NULL,
                        `quarantinedAtMillis` INTEGER NOT NULL,
                        `expiresAtMillis` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var INSTANCE: CleanDroidDatabase? = null

        fun getInstance(context: Context): CleanDroidDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CleanDroidDatabase::class.java,
                    "cleandroid_pro_offline.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
