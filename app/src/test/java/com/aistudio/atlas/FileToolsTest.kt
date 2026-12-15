package com.aistudio.atlas

import com.aistudio.atlas.domain.model.AppSettings
import com.aistudio.atlas.domain.model.MemoryItem
import com.aistudio.atlas.domain.model.MessageRecord
import com.aistudio.atlas.domain.model.ReminderItem
import com.aistudio.atlas.domain.model.Session
import com.aistudio.atlas.domain.model.SkillItem
import com.aistudio.atlas.domain.model.TaskItem
import com.aistudio.atlas.domain.model.ToolResult
import com.aistudio.atlas.domain.repository.MemoryRepository
import com.aistudio.atlas.domain.repository.ReminderRepository
import com.aistudio.atlas.domain.repository.SessionRepository
import com.aistudio.atlas.domain.repository.SkillRepository
import com.aistudio.atlas.domain.repository.TaskRepository
import com.aistudio.atlas.domain.tools.DeviceApi
import com.aistudio.atlas.domain.tools.SearchService
import com.aistudio.atlas.domain.tools.ShellResult
import com.aistudio.atlas.domain.tools.ShellRunner
import com.aistudio.atlas.domain.tools.ToolContext
import com.aistudio.atlas.tools.CustomToolStore
import com.aistudio.atlas.tools.FsEditTool
import com.aistudio.atlas.tools.FsReadTool
import com.aistudio.atlas.tools.FsWriteTool
import com.aistudio.atlas.tools.WorkspacePaths
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileToolsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun ctx(workspace: File): ToolContext = ToolContext(
        workspace = workspace,
        sessions = FakeSessions(),
        memory = FakeMemory(),
        tasks = FakeTasks(),
        skills = FakeSkills(),
        reminders = FakeReminders(),
        settings = { AppSettings() },
        shell = FakeShell,
        search = FakeSearch,
        device = FakeDevice
    )

    private fun args(vararg pairs: Pair<String, String>): JsonObject = buildJsonObject {
        pairs.forEach { (k, v) -> put(k, kotlinx.serialization.json.JsonPrimitive(v)) }
    }

    @Test
    fun writeReadEditRoundTrip() = runBlocking {
        val ws = tmp.newFolder("ws")
        val context = ctx(ws)
        val write = FsWriteTool().execute(context, args("path" to "notes/a.txt", "content" to "hello world\nsecond line"))
        assertTrue(write.content.contains("Wrote"))
        val read = FsReadTool().execute(context, args("path" to "notes/a.txt"))
        assertTrue(read.content.contains("hello world"))
        val edit = FsEditTool().execute(
            context,
            buildJsonObject {
                put("path", kotlinx.serialization.json.JsonPrimitive("notes/a.txt"))
                put("oldText", kotlinx.serialization.json.JsonPrimitive("world"))
                put("newText", kotlinx.serialization.json.JsonPrimitive("Atlas"))
            }
        )
        assertTrue(edit.content.contains("replaced 1"))
        val reread = FsReadTool().execute(context, args("path" to "notes/a.txt"))
        assertTrue(reread.content.contains("hello Atlas"))
    }

    @Test
    fun workspacePathEscapeIsRejected() {
        val ws = tmp.newFolder("ws2")
        var rejected = false
        try {
            WorkspacePaths.resolve(ws, "../outside.txt")
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test
    fun customToolStoreRoundTrip() {
        val ws = tmp.newFolder("ws3")
        val meta = com.aistudio.atlas.tools.CustomToolMeta(
            name = "echo_tool",
            description = "echoes stdin",
            parametersJson = """{"type":"object","properties":{}}""",
            command = "python3 main.py",
            scriptName = "main.py"
        )
        CustomToolStore.save(ws, meta, "print('hi')")
        val (metas, invalid) = CustomToolStore.loadAll(ws)
        assertEquals(1, metas.size)
        assertEquals("echo_tool", metas[0].name)
        assertEquals(0, invalid.size)
        assertTrue(CustomToolStore.isValidName("echo_tool"))
        assertTrue(!CustomToolStore.isValidName("Echo-Tool"))
    }
}

private object FakeShell : ShellRunner {
    override suspend fun exec(command: String, workSubdir: String, timeoutSec: Int, stdin: String?): ShellResult =
        ShellResult(0, "fake-output", "fake")
    override suspend fun execAndroid(command: String, timeoutSec: Int): ShellResult = ShellResult(0, "fake-android", "fake")
    override suspend fun status(): String = "fake shell"
}

private object FakeSearch : SearchService {
    override suspend fun search(query: String, limit: Int): String = "fake search: $query"
    override suspend fun fetch(url: String): String = "fake fetch: $url"
    override suspend fun http(method: String, url: String, headers: Map<String, String>, body: String?): String = "fake http"
}

private object FakeDevice : DeviceApi {
    override suspend fun execute(name: String, args: JsonObject): ToolResult = ToolResult.err("error: fake device")
    override fun scheduleReminder(id: Long, title: String, triggerAtMs: Long) = Unit
    override fun cancelReminder(id: Long) = Unit
}

private class FakeSessions : SessionRepository {
    private val sessions = mutableListOf<Session>()
    private val messages = mutableListOf<MessageRecord>()
    private var nextId = 1L
    override suspend fun allSessions() = sessions.sortedByDescending { it.updatedAtMs }
    override suspend fun newSession(title: String): Session {
        val now = System.currentTimeMillis()
        val s = Session(nextId++, title, now, now).also { sessions += it }
        return s
    }
    override suspend fun deleteSession(id: Long) { sessions.removeAll { it.id == id } }
    override suspend fun sessionMessages(sessionId: Long) = messages.filter { it.sessionId == sessionId }
    override suspend fun addMessage(sessionId: Long, role: String, content: String, toolName: String?, toolCallId: String?, toolCallsJson: String?): MessageRecord {
        val m = MessageRecord(id = nextId++, sessionId = sessionId, seq = messages.size, role = role, content = content, toolName = toolName, toolCallId = toolCallId, toolCallsJson = toolCallsJson, createdAtMs = System.currentTimeMillis())
        messages += m
        return m
    }
    override suspend fun touchSession(id: Long, atMs: Long) = Unit
    override suspend fun setTitle(id: Long, title: String) {
        val idx = sessions.indexOfFirst { it.id == id }
        if (idx >= 0) sessions[idx] = sessions[idx].copy(title = title)
    }
    override suspend fun lastSeq(sessionId: Long): Int = messages.count { it.sessionId == sessionId }
    override suspend fun restoreSession(session: Session, messages: List<MessageRecord>) {
        if (sessions.none { it.id == session.id }) sessions += session
        for (message in messages) {
            if (this.messages.none { it.id == message.id }) this.messages += message
        }
    }
}

private class FakeMemory : MemoryRepository {
    private val items = mutableListOf<MemoryItem>()
    private var nextId = 1L
    override suspend fun allMemory() = items.toList()
    override suspend fun searchMemory(query: String) = items.filter { it.content.contains(query, ignoreCase = true) }
    override suspend fun saveMemory(kind: String, content: String): MemoryItem {
        val now = System.currentTimeMillis()
        return MemoryItem(nextId++, kind, content, now, now).also { items += it }
    }
    override suspend fun deleteMemory(id: Long) = items.removeAll { it.id == id }
}

private class FakeTasks : TaskRepository {
    private val items = mutableListOf<TaskItem>()
    private var nextId = 1L
    override suspend fun allTasks() = items.toList()
    override suspend fun addTask(title: String, detail: String): TaskItem {
        val now = System.currentTimeMillis()
        return TaskItem(nextId++, title, "todo", detail, now, now, items.size).also { items += it }
    }
    override suspend fun updateTask(id: Long, title: String?, status: String?, detail: String?): Boolean {
        val idx = items.indexOfFirst { it.id == id }
        if (idx < 0) return false
        items[idx] = items[idx].copy(
            title = title ?: items[idx].title,
            status = status ?: items[idx].status,
            detail = detail ?: items[idx].detail
        )
        return true
    }
    override suspend fun deleteTask(id: Long) = items.removeAll { it.id == id }
}

private class FakeSkills : SkillRepository {
    private val items = mutableListOf<SkillItem>()
    private var nextId = 1L
    override suspend fun allSkills() = items.toList()
    override suspend fun skillByName(name: String) = items.firstOrNull { it.name == name }
    override suspend fun saveSkill(name: String, description: String, instructions: String): SkillItem {
        val now = System.currentTimeMillis()
        val existing = items.firstOrNull { it.name == name }
        if (existing != null) {
            val updated = existing.copy(description = description, instructions = instructions, updatedAtMs = now)
            items[items.indexOf(existing)] = updated
            return updated
        }
        return SkillItem(nextId++, name, description, instructions, now, now).also { items += it }
    }
    override suspend fun deleteSkill(id: Long) = items.removeAll { it.id == id }
}

private class FakeReminders : ReminderRepository {
    private val items = mutableListOf<ReminderItem>()
    private var nextId = 1L
    override suspend fun allReminders() = items.toList()
    override suspend fun addReminder(title: String, triggerAtMs: Long): ReminderItem =
        ReminderItem(nextId++, title, triggerAtMs, System.currentTimeMillis()).also { items += it }
    override suspend fun deleteReminder(id: Long) = items.removeAll { it.id == id }
}