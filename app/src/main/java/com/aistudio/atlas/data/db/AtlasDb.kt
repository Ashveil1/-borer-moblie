package com.aistudio.atlas.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import com.aistudio.atlas.domain.model.MemoryItem
import com.aistudio.atlas.domain.model.MessageRecord
import com.aistudio.atlas.domain.model.ReminderItem
import com.aistudio.atlas.domain.model.Session
import com.aistudio.atlas.domain.model.SkillItem
import com.aistudio.atlas.domain.model.TaskItem

@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Entity(
    tableName = "messages",
    indices = [Index(value = ["sessionId", "seq"])]
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val seq: Int,
    val role: String,
    val content: String,
    val toolName: String? = null,
    val toolCallId: String? = null,
    val toolCallsJson: String? = null,
    val createdAtMs: Long
)

@Entity(tableName = "memory")
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val content: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val status: String = "todo",
    val detail: String = "",
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val sortOrder: Int = 0
)

@Entity(tableName = "skills", indices = [Index(value = ["name"], unique = true)])
data class SkillEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    val instructions: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val triggerAtMs: Long,
    val createdAtMs: Long
)

fun SessionEntity.toDomain() = Session(id, title, createdAtMs, updatedAtMs)
fun MessageEntity.toDomain() = MessageRecord(id, sessionId, seq, role, content, toolName, toolCallId, toolCallsJson, createdAtMs)
fun MemoryEntity.toDomain() = MemoryItem(id, kind, content, createdAtMs, updatedAtMs)
fun TaskEntity.toDomain() = TaskItem(id, title, status, detail, createdAtMs, updatedAtMs, sortOrder)
fun SkillEntity.toDomain() = SkillItem(id, name, description, instructions, createdAtMs, updatedAtMs)
fun ReminderEntity.toDomain() = ReminderItem(id, title, triggerAtMs, createdAtMs)

@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions ORDER BY updatedAtMs DESC")
    suspend fun all(): List<SessionEntity>

    @Insert
    suspend fun insert(session: SessionEntity): Long

    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE sessions SET updatedAtMs = :atMs WHERE id = :id")
    suspend fun touch(id: Long, atMs: Long)

    @Query("UPDATE sessions SET title = :title WHERE id = :id")
    suspend fun setTitle(id: Long, title: String)

    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY seq ASC, id ASC")
    suspend fun messages(sessionId: Long): List<MessageEntity>

    @Insert
    suspend fun insertMessage(message: MessageEntity): Long

    @Query("SELECT COALESCE(MAX(seq), -1) FROM messages WHERE sessionId = :sessionId")
    suspend fun lastSeq(sessionId: Long): Int

    @Query("DELETE FROM messages WHERE sessionId = :sessionId")
    suspend fun deleteMessages(sessionId: Long)
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memory ORDER BY updatedAtMs DESC")
    suspend fun all(): List<MemoryEntity>

    @Query("SELECT * FROM memory WHERE content LIKE '%' || :query || '%' OR kind LIKE '%' || :query || '%' ORDER BY updatedAtMs DESC LIMIT 50")
    suspend fun search(query: String): List<MemoryEntity>

    @Insert
    suspend fun insert(item: MemoryEntity): Long

    @Update
    suspend fun update(item: MemoryEntity)

    @Query("SELECT * FROM memory WHERE content = :content LIMIT 1")
    suspend fun byContent(content: String): MemoryEntity?

    @Query("DELETE FROM memory WHERE id = :id")
    suspend fun delete(id: Long): Int
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks ORDER BY sortOrder ASC, id ASC")
    suspend fun all(): List<TaskEntity>

    @Insert
    suspend fun insert(task: TaskEntity): Long

    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun byId(id: Long): TaskEntity?

    @Update
    suspend fun update(task: TaskEntity)

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun delete(id: Long): Int

    @Query("SELECT COALESCE(MAX(sortOrder), 0) FROM tasks")
    suspend fun maxOrder(): Int
}

@Dao
interface SkillDao {
    @Query("SELECT * FROM skills ORDER BY name ASC")
    suspend fun all(): List<SkillEntity>

    @Query("SELECT * FROM skills WHERE name = :name LIMIT 1")
    suspend fun byName(name: String): SkillEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(skill: SkillEntity): Long

    @Query("DELETE FROM skills WHERE id = :id")
    suspend fun delete(id: Long): Int
}

@Dao
interface ReminderDao {
    @Query("SELECT * FROM reminders ORDER BY triggerAtMs ASC")
    suspend fun all(): List<ReminderEntity>

    @Insert
    suspend fun insert(reminder: ReminderEntity): Long

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun delete(id: Long): Int
}

@Database(
    entities = [
        SessionEntity::class,
        MessageEntity::class,
        MemoryEntity::class,
        TaskEntity::class,
        SkillEntity::class,
        ReminderEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AtlasDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun memoryDao(): MemoryDao
    abstract fun taskDao(): TaskDao
    abstract fun skillDao(): SkillDao
    abstract fun reminderDao(): ReminderDao
}