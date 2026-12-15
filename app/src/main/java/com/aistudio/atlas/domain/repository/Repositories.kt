package com.aistudio.atlas.domain.repository

import com.aistudio.atlas.domain.model.AppSettings
import com.aistudio.atlas.domain.model.MemoryItem
import com.aistudio.atlas.domain.model.MessageRecord
import com.aistudio.atlas.domain.model.ReminderItem
import com.aistudio.atlas.domain.model.Session
import com.aistudio.atlas.domain.model.SkillItem
import com.aistudio.atlas.domain.model.TaskItem

interface SessionRepository {
    suspend fun allSessions(): List<Session>
    suspend fun newSession(title: String): Session
    suspend fun deleteSession(id: Long)
    suspend fun restoreSession(session: Session, messages: List<MessageRecord>)
    suspend fun sessionMessages(sessionId: Long): List<MessageRecord>
    suspend fun addMessage(
        sessionId: Long,
        role: String,
        content: String,
        toolName: String? = null,
        toolCallId: String? = null,
        toolCallsJson: String? = null
    ): MessageRecord
    suspend fun touchSession(id: Long, atMs: Long)
    suspend fun setTitle(id: Long, title: String)
    suspend fun lastSeq(sessionId: Long): Int
}

interface MemoryRepository {
    suspend fun allMemory(): List<MemoryItem>
    suspend fun searchMemory(query: String): List<MemoryItem>
    suspend fun saveMemory(kind: String, content: String): MemoryItem
    suspend fun deleteMemory(id: Long): Boolean
}

interface TaskRepository {
    suspend fun allTasks(): List<TaskItem>
    suspend fun addTask(title: String, detail: String = ""): TaskItem
    suspend fun updateTask(id: Long, title: String? = null, status: String? = null, detail: String? = null): Boolean
    suspend fun deleteTask(id: Long): Boolean
}

interface SkillRepository {
    suspend fun allSkills(): List<SkillItem>
    suspend fun skillByName(name: String): SkillItem?
    suspend fun saveSkill(name: String, description: String, instructions: String): SkillItem
    suspend fun deleteSkill(id: Long): Boolean
}

interface ReminderRepository {
    suspend fun allReminders(): List<ReminderItem>
    suspend fun addReminder(title: String, triggerAtMs: Long): ReminderItem
    suspend fun deleteReminder(id: Long): Boolean
}

interface SettingsRepository {
    fun load(): AppSettings
    fun save(settings: AppSettings)
}