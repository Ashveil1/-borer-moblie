package com.aistudio.atlas.data.db

import com.aistudio.atlas.domain.model.AppSettings
import com.aistudio.atlas.domain.model.MemoryItem
import com.aistudio.atlas.domain.model.MessageRecord
import com.aistudio.atlas.domain.model.ReminderItem
import com.aistudio.atlas.domain.model.Session
import com.aistudio.atlas.domain.model.SkillItem
import com.aistudio.atlas.domain.model.TaskItem
import com.aistudio.atlas.domain.repository.MemoryRepository
import com.aistudio.atlas.domain.repository.ReminderRepository
import com.aistudio.atlas.domain.repository.SessionRepository
import com.aistudio.atlas.domain.repository.SkillRepository
import com.aistudio.atlas.domain.repository.TaskRepository

class RoomSessionRepository(private val db: AtlasDatabase) : SessionRepository {
    override suspend fun allSessions(): List<Session> = db.sessionDao().all().map { it.toDomain() }

    override suspend fun newSession(title: String): Session {
        val now = System.currentTimeMillis()
        val id = db.sessionDao().insert(SessionEntity(title = title.ifBlank { "New chat" }, createdAtMs = now, updatedAtMs = now))
        return Session(id, title, now, now)
    }

    override suspend fun deleteSession(id: Long) {
        db.sessionDao().deleteMessages(id)
        db.sessionDao().delete(id)
    }

    override suspend fun restoreSession(session: Session, messages: List<MessageRecord>) {
        db.sessionDao().insert(
            SessionEntity(id = session.id, title = session.title, createdAtMs = session.createdAtMs, updatedAtMs = session.updatedAtMs)
        )
        for (message in messages) {
            db.sessionDao().insertMessage(
                MessageEntity(
                    id = message.id,
                    sessionId = message.sessionId,
                    seq = message.seq,
                    role = message.role,
                    content = message.content,
                    toolName = message.toolName,
                    toolCallId = message.toolCallId,
                    toolCallsJson = message.toolCallsJson,
                    createdAtMs = message.createdAtMs
                )
            )
        }
    }

    override suspend fun sessionMessages(sessionId: Long): List<MessageRecord> =
        db.sessionDao().messages(sessionId).map { it.toDomain() }

    override suspend fun addMessage(
        sessionId: Long,
        role: String,
        content: String,
        toolName: String?,
        toolCallId: String?,
        toolCallsJson: String?
    ): MessageRecord {
        val now = System.currentTimeMillis()
        val seq = db.sessionDao().lastSeq(sessionId) + 1
        val entity = MessageEntity(
            sessionId = sessionId, seq = seq, role = role, content = content,
            toolName = toolName, toolCallId = toolCallId, toolCallsJson = toolCallsJson, createdAtMs = now
        )
        val id = db.sessionDao().insertMessage(entity)
        db.sessionDao().touch(sessionId, now)
        return entity.copy(id = id).toDomain()
    }

    override suspend fun touchSession(id: Long, atMs: Long) = db.sessionDao().touch(id, atMs)

    override suspend fun setTitle(id: Long, title: String) = db.sessionDao().setTitle(id, title.trim())

    override suspend fun lastSeq(sessionId: Long): Int = db.sessionDao().lastSeq(sessionId)
}

class RoomMemoryRepository(private val db: AtlasDatabase) : MemoryRepository {
    override suspend fun allMemory(): List<MemoryItem> = db.memoryDao().all().map { it.toDomain() }

    override suspend fun searchMemory(query: String): List<MemoryItem> {
        if (query.isBlank()) return allMemory()
        val terms = query.split(Regex("\\s+")).filter { it.isNotBlank() }.take(6)
        val seen = LinkedHashMap<Long, MemoryItem>()
        for (term in terms) {
            for (item in db.memoryDao().search(term).map { it.toDomain() }) seen[item.id] = item
        }
        return seen.values.take(50)
    }

    override suspend fun saveMemory(kind: String, content: String): MemoryItem {
        val clean = content.trim()
        val existing = db.memoryDao().byContent(clean)
        val now = System.currentTimeMillis()
        return if (existing != null) {
            val updated = existing.copy(kind = kind.ifBlank { existing.kind }, updatedAtMs = now)
            db.memoryDao().update(updated)
            updated.toDomain()
        } else {
            val entity = MemoryEntity(kind = kind.ifBlank { "note" }, content = clean, createdAtMs = now, updatedAtMs = now)
            val id = db.memoryDao().insert(entity)
            entity.copy(id = id).toDomain()
        }
    }

    override suspend fun deleteMemory(id: Long): Boolean = db.memoryDao().delete(id) > 0
}

class RoomTaskRepository(private val db: AtlasDatabase) : TaskRepository {
    override suspend fun allTasks(): List<TaskItem> = db.taskDao().all().map { it.toDomain() }

    override suspend fun addTask(title: String, detail: String): TaskItem {
        val now = System.currentTimeMillis()
        val order = db.taskDao().maxOrder() + 1
        val entity = TaskEntity(title = title.trim(), status = "todo", detail = detail.trim(), createdAtMs = now, updatedAtMs = now, sortOrder = order)
        val id = db.taskDao().insert(entity)
        return entity.copy(id = id).toDomain()
    }

    override suspend fun updateTask(id: Long, title: String?, status: String?, detail: String?): Boolean {
        val current = db.taskDao().byId(id) ?: return false
        val cleanStatus = status?.trim()?.lowercase()
        val updated = current.copy(
            title = title?.trim()?.ifBlank { current.title } ?: current.title,
            status = cleanStatus?.takeIf { it in setOf("todo", "doing", "done") } ?: current.status,
            detail = detail ?: current.detail,
            updatedAtMs = System.currentTimeMillis()
        )
        db.taskDao().update(updated)
        return true
    }

    override suspend fun deleteTask(id: Long): Boolean = db.taskDao().delete(id) > 0
}

class RoomSkillRepository(private val db: AtlasDatabase) : SkillRepository {
    override suspend fun allSkills(): List<SkillItem> = db.skillDao().all().map { it.toDomain() }

    override suspend fun skillByName(name: String): SkillItem? = db.skillDao().byName(name.trim())?.toDomain()

    override suspend fun saveSkill(name: String, description: String, instructions: String): SkillItem {
        val now = System.currentTimeMillis()
        val existing = db.skillDao().byName(name.trim())
        val entity = SkillEntity(
            id = existing?.id ?: 0,
            name = name.trim(),
            description = description.trim(),
            instructions = instructions.trim(),
            createdAtMs = existing?.createdAtMs ?: now,
            updatedAtMs = now
        )
        val id = db.skillDao().insert(entity)
        return entity.copy(id = if (id == -1L) entity.id else id).toDomain()
    }

    override suspend fun deleteSkill(id: Long): Boolean = db.skillDao().delete(id) > 0
}

class RoomReminderRepository(private val db: AtlasDatabase) : ReminderRepository {
    override suspend fun allReminders(): List<ReminderItem> = db.reminderDao().all().map { it.toDomain() }
    override suspend fun addReminder(title: String, triggerAtMs: Long): ReminderItem {
        val entity = ReminderEntity(title = title.trim(), triggerAtMs = triggerAtMs, createdAtMs = System.currentTimeMillis())
        val id = db.reminderDao().insert(entity)
        return entity.copy(id = id).toDomain()
    }
    override suspend fun deleteReminder(id: Long): Boolean = db.reminderDao().delete(id) > 0
}