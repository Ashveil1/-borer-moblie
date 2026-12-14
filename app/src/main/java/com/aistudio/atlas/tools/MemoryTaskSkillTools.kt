package com.aistudio.atlas.tools

import com.aistudio.atlas.domain.model.ToolDef
import com.aistudio.atlas.domain.model.ToolResult
import com.aistudio.atlas.domain.tools.AtlasTool
import com.aistudio.atlas.domain.tools.Schemas
import com.aistudio.atlas.domain.tools.ToolContext
import com.aistudio.atlas.domain.tools.longOrNull
import com.aistudio.atlas.domain.tools.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

private fun fmtDate(ms: Long): String = dateFmt.format(Date(ms))

class MemorySaveTool : AtlasTool {
    override val def = ToolDef(
        "memory_save",
        "Save a durable fact about the user, their preferences, people, projects, or instructions for future sessions.",
        Schemas.obj(buildJsonObject {
            put("kind", Schemas.str("fact, preference, person, project, or note (default note)"))
            put("content", Schemas.str("The fact to remember, written self-contained"))
        }, listOf("content"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val content = args.str("content").trim()
        if (content.isEmpty()) return ToolResult.err("error: memory_save needs content")
        val saved = ctx.memory.saveMemory(args.str("kind", "note"), content)
        return ToolResult.ok("Remembered (#${saved.id}, ${saved.kind}): ${saved.content}")
    }
}

class MemorySearchTool : AtlasTool {
    override val def = ToolDef(
        "memory_search",
        "Search saved memories by keyword before answering questions about the user or past work.",
        Schemas.obj(buildJsonObject { put("query", Schemas.str("Keywords to search")) }, listOf("query"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val items = ctx.memory.searchMemory(args.str("query"))
        return ToolResult.ok(
            if (items.isEmpty()) "No memories match."
            else items.joinToString("\n") { "#${it.id} [${it.kind}] ${it.content} (${fmtDate(it.updatedAtMs)})" }
        )
    }
}

class MemoryListTool : AtlasTool {
    override val def = ToolDef(
        "memory_list",
        "List saved memories, most recently updated first (max 50).",
        Schemas.obj(buildJsonObject {})
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val items = ctx.memory.allMemory().take(50)
        return ToolResult.ok(
            if (items.isEmpty()) "No memories saved yet."
            else items.joinToString("\n") { "#${it.id} [${it.kind}] ${it.content} (${fmtDate(it.updatedAtMs)})" }
        )
    }
}

class MemoryDeleteTool : AtlasTool {
    override val def = ToolDef(
        "memory_delete",
        "Delete one saved memory by its id from memory_list/memory_search.",
        Schemas.obj(buildJsonObject { put("id", Schemas.int("Memory id")) }, listOf("id"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val id = args.longOrNull("id") ?: return ToolResult.err("error: memory_delete needs a numeric id")
        return if (ctx.memory.deleteMemory(id)) ToolResult.ok("Memory #$id deleted.")
        else ToolResult.err("error: memory #$id not found")
    }
}

class TaskAddTool : AtlasTool {
    override val def = ToolDef(
        "task_add",
        "Add a task/todo for the user or for tracking multi-step work.",
        Schemas.obj(buildJsonObject {
            put("title", Schemas.str("Task title"))
            put("detail", Schemas.str("Optional detail, deadline, or notes"))
        }, listOf("title"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val title = args.str("title").trim()
        if (title.isEmpty()) return ToolResult.err("error: task_add needs a title")
        val task = ctx.tasks.addTask(title, args.str("detail"))
        return ToolResult.ok("Task #${task.id} added: ${task.title}")
    }
}

class TaskListTool : AtlasTool {
    override val def = ToolDef(
        "task_list",
        "List tasks with their status (todo, doing, done).",
        Schemas.obj(buildJsonObject {})
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val tasks = ctx.tasks.allTasks()
        return ToolResult.ok(
            if (tasks.isEmpty()) "No tasks."
            else tasks.joinToString("\n") { "#${it.id} [${it.status}] ${it.title}${if (it.detail.isNotBlank()) " - ${it.detail}" else ""}" }
        )
    }
}

class TaskUpdateTool : AtlasTool {
    override val def = ToolDef(
        "task_update",
        "Update a task's title, detail, or status (todo/doing/done) by id.",
        Schemas.obj(buildJsonObject {
            put("id", Schemas.int("Task id"))
            put("title", Schemas.str("New title (optional)"))
            put("status", Schemas.str("todo, doing, or done (optional)"))
            put("detail", Schemas.str("New detail (optional)"))
        }, listOf("id"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val id = args.longOrNull("id") ?: return ToolResult.err("error: task_update needs a numeric id")
        val status = args.str("status").trim().takeIf { it.isNotEmpty() }
        val ok = ctx.tasks.updateTask(
            id = id,
            title = args.str("title").trim().takeIf { it.isNotEmpty() },
            status = status,
            detail = if (args.containsKey("detail")) args.str("detail") else null
        )
        return if (ok) ToolResult.ok("Task #$id updated.") else ToolResult.err("error: task #$id not found")
    }
}

class TaskDeleteTool : AtlasTool {
    override val def = ToolDef(
        "task_delete",
        "Delete a task by id.",
        Schemas.obj(buildJsonObject { put("id", Schemas.int("Task id")) }, listOf("id"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val id = args.longOrNull("id") ?: return ToolResult.err("error: task_delete needs a numeric id")
        return if (ctx.tasks.deleteTask(id)) ToolResult.ok("Task #$id deleted.") else ToolResult.err("error: task #$id not found")
    }
}

class SkillSaveTool : AtlasTool {
    override val def = ToolDef(
        "skill_save",
        "Save a reusable workflow: step-by-step instructions the agent should follow next time a similar task appears. Give it a short kebab-case name.",
        Schemas.obj(buildJsonObject {
            put("name", Schemas.str("Skill name, e.g. morning-briefing"))
            put("description", Schemas.str("One line saying when to use this skill"))
            put("instructions", Schemas.str("Full step-by-step instructions, commands, and pitfalls"))
        }, listOf("name", "instructions"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val name = args.str("name").trim()
        val instructions = args.str("instructions").trim()
        if (name.isEmpty()) return ToolResult.err("error: skill_save needs a name")
        if (instructions.isEmpty()) return ToolResult.err("error: skill_save needs instructions")
        val saved = ctx.skills.saveSkill(name, args.str("description"), instructions)
        return ToolResult.ok("Skill '${saved.name}' saved (#${saved.id}). It will be listed for future sessions; call skill_get to load its instructions.")
    }
}

class SkillListTool : AtlasTool {
    override val def = ToolDef(
        "skill_list",
        "List saved skills (name and description only).",
        Schemas.obj(buildJsonObject {})
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val skills = ctx.skills.allSkills()
        return ToolResult.ok(
            if (skills.isEmpty()) "No skills saved yet."
            else skills.joinToString("\n") { "- ${it.name}: ${it.description.ifBlank { "(no description)" }}" }
        )
    }
}

class SkillGetTool : AtlasTool {
    override val def = ToolDef(
        "skill_get",
        "Load the full instructions of one saved skill by name before following it.",
        Schemas.obj(buildJsonObject { put("name", Schemas.str("Skill name")) }, listOf("name"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val skill = ctx.skills.skillByName(args.str("name"))
            ?: return ToolResult.err("error: skill '${args.str("name")}' not found; call skill_list first")
        return ToolResult.ok("Skill '${skill.name}'\n${skill.description}\n---\n${skill.instructions}")
    }
}

class SkillDeleteTool : AtlasTool {
    override val def = ToolDef(
        "skill_delete",
        "Delete a saved skill by id from skill_list output (ids are shown by skill_save). Use skill_list to confirm names first.",
        Schemas.obj(buildJsonObject { put("id", Schemas.int("Skill id")) }, listOf("id"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val id = args.longOrNull("id") ?: return ToolResult.err("error: skill_delete needs a numeric id")
        return if (ctx.skills.deleteSkill(id)) ToolResult.ok("Skill #$id deleted.") else ToolResult.err("error: skill #$id not found")
    }
}