package com.example.data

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

@Entity(tableName = "memory_notes")
data class MemoryNoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val content: String,
    val category: String = "Preferensi",
    val isPinned: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val usageCount: Int = 1
)

@Entity(tableName = "vault_secrets")
data class VaultSecretEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val accountHint: String,
    val cipherBase64: String,
    val ivBase64: String,
    val createdAt: Long = System.currentTimeMillis(),
    val usageCount: Int = 0,
    val lastUsedAt: Long? = null
)

@Entity(tableName = "timeline_events")
data class TimelineEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val source: String,
    val summary: String,
    val detail: String,
    val status: String = "OK",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "scheduled_tasks")
data class ScheduledTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val instruction: String,
    val intervalMinutes: Int = 30,
    val isEnabled: Boolean = true,
    val lastRunAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "agent_skills")
data class AgentSkillEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val triggerPhrase: String,
    val targetPackage: String = "",
    val stepsSummary: String,
    val toolSequenceJson: String = "[]",
    val usageCount: Int = 0,
    val successCount: Int = 0,
    val isEnabled: Boolean = true,
    val isAutoLearned: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt
)

@Dao
interface MemoryNoteDao {
    @Query("SELECT * FROM memory_notes ORDER BY isPinned DESC, updatedAt DESC, createdAt DESC")
    fun observeAll(): Flow<List<MemoryNoteEntity>>

    @Query("SELECT * FROM memory_notes ORDER BY isPinned DESC, updatedAt DESC, createdAt DESC")
    suspend fun getAll(): List<MemoryNoteEntity>

    @Query("SELECT * FROM memory_notes ORDER BY isPinned DESC, updatedAt DESC, createdAt DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 20): List<MemoryNoteEntity>

    @Query(
        """
        SELECT * FROM memory_notes
        WHERE title LIKE '%' || :query || '%'
           OR content LIKE '%' || :query || '%'
           OR category LIKE '%' || :query || '%'
        ORDER BY isPinned DESC, usageCount DESC, updatedAt DESC
        LIMIT 12
        """
    )
    suspend fun search(query: String): List<MemoryNoteEntity>

    @Query("SELECT * FROM memory_notes WHERE LOWER(TRIM(title)) = LOWER(TRIM(:title)) LIMIT 1")
    suspend fun findByTitleIgnoreCase(title: String): MemoryNoteEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(note: MemoryNoteEntity): Long

    @Query(
        """
        UPDATE memory_notes
        SET title = :title,
            content = :content,
            category = :category,
            isPinned = :isPinned,
            updatedAt = :updatedAt,
            usageCount = :usageCount
        WHERE id = :id
        """
    )
    suspend fun updateNote(
        id: Long,
        title: String,
        content: String,
        category: String,
        isPinned: Boolean,
        updatedAt: Long,
        usageCount: Int
    )

    @Query(
        """
        UPDATE memory_notes
        SET title = :title,
            content = :content,
            category = :category,
            updatedAt = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateNoteDetails(
        id: Long,
        title: String,
        content: String,
        category: String,
        updatedAt: Long
    )

    @Query("UPDATE memory_notes SET usageCount = usageCount + 1, updatedAt = :updatedAt WHERE id IN (:ids)")
    suspend fun incrementUsageByIds(ids: List<Long>, updatedAt: Long)

    @Query("UPDATE memory_notes SET isPinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("DELETE FROM memory_notes WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface VaultSecretDao {
    @Query("SELECT * FROM vault_secrets ORDER BY usageCount DESC, label ASC")
    fun observeAll(): Flow<List<VaultSecretEntity>>

    @Query("SELECT * FROM vault_secrets ORDER BY usageCount DESC, label ASC")
    suspend fun getAll(): List<VaultSecretEntity>

    @Query("SELECT * FROM vault_secrets WHERE LOWER(TRIM(label)) = LOWER(TRIM(:label)) LIMIT 1")
    suspend fun findByLabel(label: String): VaultSecretEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(secret: VaultSecretEntity): Long

    @Query("UPDATE vault_secrets SET usageCount = usageCount + 1, lastUsedAt = :usedAt WHERE id = :id")
    suspend fun markUsed(id: Long, usedAt: Long)

    @Query("DELETE FROM vault_secrets WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface TimelineEventDao {
    @Query("SELECT * FROM timeline_events ORDER BY createdAt DESC LIMIT 100")
    fun observeRecent(): Flow<List<TimelineEventEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(event: TimelineEventEntity): Long

    @Query("DELETE FROM timeline_events")
    suspend fun clearAll()
}

@Dao
interface ScheduledTaskDao {
    @Query("SELECT * FROM scheduled_tasks ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ScheduledTaskEntity>>

    @Query("SELECT * FROM scheduled_tasks ORDER BY createdAt DESC")
    suspend fun getAll(): List<ScheduledTaskEntity>

    @Query("SELECT * FROM scheduled_tasks WHERE isEnabled = 1")
    suspend fun getEnabledTasks(): List<ScheduledTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(task: ScheduledTaskEntity): Long

    @Query("UPDATE scheduled_tasks SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE scheduled_tasks SET lastRunAt = :timestamp WHERE id = :id")
    suspend fun updateLastRun(id: Long, timestamp: Long)

    @Query("DELETE FROM scheduled_tasks WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface AgentSkillDao {
    @Query("SELECT * FROM agent_skills ORDER BY isEnabled DESC, successCount DESC, updatedAt DESC")
    fun observeAll(): Flow<List<AgentSkillEntity>>

    @Query("SELECT * FROM agent_skills ORDER BY isEnabled DESC, successCount DESC, updatedAt DESC")
    suspend fun getAll(): List<AgentSkillEntity>

    @Query("SELECT * FROM agent_skills WHERE isEnabled = 1 ORDER BY successCount DESC, updatedAt DESC")
    suspend fun getEnabledSkills(): List<AgentSkillEntity>

    @Query("SELECT * FROM agent_skills WHERE LOWER(TRIM(name)) = LOWER(TRIM(:name)) LIMIT 1")
    suspend fun findByNameIgnoreCase(name: String): AgentSkillEntity?

    @Query("SELECT * FROM agent_skills WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): AgentSkillEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(skill: AgentSkillEntity): Long

    @Query(
        """
        UPDATE agent_skills
        SET name = :name,
            triggerPhrase = :triggerPhrase,
            targetPackage = :targetPackage,
            stepsSummary = :stepsSummary,
            toolSequenceJson = :toolSequenceJson,
            updatedAt = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateSkill(
        id: Long,
        name: String,
        triggerPhrase: String,
        targetPackage: String,
        stepsSummary: String,
        toolSequenceJson: String,
        updatedAt: Long
    )

    @Query("UPDATE agent_skills SET isEnabled = :enabled, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean, updatedAt: Long)

    @Query(
        """
        UPDATE agent_skills
        SET usageCount = usageCount + 1,
            successCount = successCount + CASE WHEN :succeeded THEN 1 ELSE 0 END,
            updatedAt = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun recordExecution(id: Long, succeeded: Boolean, updatedAt: Long)

    @Query("DELETE FROM agent_skills WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Database(
    entities = [
        MemoryNoteEntity::class,
        VaultSecretEntity::class,
        TimelineEventEntity::class,
        ScheduledTaskEntity::class,
        AgentSkillEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class AndeeDatabase : RoomDatabase() {
    abstract fun memoryNoteDao(): MemoryNoteDao
    abstract fun vaultSecretDao(): VaultSecretDao
    abstract fun timelineEventDao(): TimelineEventDao
    abstract fun scheduledTaskDao(): ScheduledTaskDao
    abstract fun agentSkillDao(): AgentSkillDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE memory_notes ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE memory_notes SET updatedAt = createdAt WHERE updatedAt = 0")
                db.execSQL("ALTER TABLE memory_notes ADD COLUMN usageCount INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE vault_secrets ADD COLUMN usageCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE vault_secrets ADD COLUMN lastUsedAt INTEGER")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS agent_skills (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        triggerPhrase TEXT NOT NULL,
                        targetPackage TEXT NOT NULL,
                        stepsSummary TEXT NOT NULL,
                        toolSequenceJson TEXT NOT NULL,
                        usageCount INTEGER NOT NULL DEFAULT 0,
                        successCount INTEGER NOT NULL DEFAULT 0,
                        isEnabled INTEGER NOT NULL DEFAULT 1,
                        isAutoLearned INTEGER NOT NULL DEFAULT 0,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var INSTANCE: AndeeDatabase? = null

        fun getInstance(context: Context): AndeeDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AndeeDatabase::class.java,
                    "andee_local.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
