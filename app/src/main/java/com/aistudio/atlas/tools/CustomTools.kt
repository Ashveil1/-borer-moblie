package com.aistudio.atlas.tools

import com.aistudio.atlas.domain.model.ToolDef
import com.aistudio.atlas.domain.model.ToolResult
import com.aistudio.atlas.domain.tools.AtlasTool
import com.aistudio.atlas.domain.tools.Schemas
import com.aistudio.atlas.domain.tools.ToolContext
import com.aistudio.atlas.domain.tools.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File

@Serializable
data class CustomToolMeta(
    val name: String,
    val description: String,
    val parametersJson: String,
    val command: String,
    val scriptName: String
)

object CustomToolStore {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val nameRegex = Regex("^[a-z][a-z0-9_]{1,63}$")
    private val scriptNameRegex = Regex("^[A-Za-z0-9._-]+$")

    fun root(workspace: File): File = File(workspace, ".atlas-tools")

    fun isValidName(name: String): Boolean = nameRegex.matches(name.trim())

    fun isValidScriptName(name: String): Boolean {
        val clean = name.trim()
        return clean.isNotEmpty() && !clean.startsWith(".") && "/" !in clean && "\\" !in clean && scriptNameRegex.matches(clean)
    }

    fun toolDir(workspace: File, name: String): File = File(root(workspace), name.trim())

    fun save(workspace: File, meta: CustomToolMeta, script: String) {
        val dir = toolDir(workspace, meta.name)
        dir.mkdirs()
        File(dir, meta.scriptName).writeText(script, Charsets.UTF_8)
        File(dir, "tool.json").writeText(json.encodeToString(meta))
    }

    fun delete(workspace: File, name: String): Boolean {
        val dir = toolDir(workspace, name)
        if (!dir.isDirectory) return false
        return dir.deleteRecursively()
    }

    fun exists(workspace: File, name: String): Boolean = File(toolDir(workspace, name), "tool.json").isFile

    fun loadAll(workspace: File): Pair<List<CustomToolMeta>, List<String>> {
        val rootDir = root(workspace)
        if (!rootDir.isDirectory) return emptyList<CustomToolMeta>() to emptyList()
        val metas = mutableListOf<CustomToolMeta>()
        val invalid = mutableListOf<String>()
        rootDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { dir ->
            val metaFile = File(dir, "tool.json")
            val meta = try {
                if (!metaFile.isFile) null else json.decodeFromString<CustomToolMeta>(metaFile.readText())
            } catch (_: Exception) {
                null
            }
            if (meta == null || !isValidName(meta.name) || !isValidScriptName(meta.scriptName)) {
                invalid += dir.name
            } else {
                metas += meta
            }
        }
        return metas to invalid
    }

    suspend fun run(ctx: ToolContext, meta: CustomToolMeta, argsJson: String): ToolResult {
        val result = withContext(Dispatchers.IO) {
            ctx.shell.exec(
                command = meta.command,
                workSubdir = ".atlas-tools/" + meta.name,
                timeoutSec = 120,
                stdin = argsJson
            )
        }
        val body = buildString {
            appendLine("custom tool '${meta.name}' exit=${result.exitCode} shell=${result.mode}")
            appendLine("command=${meta.command}")
            append(result.output.ifBlank { "(no output)" })
        }.trim()
        return if (result.exitCode == 0) ToolResult.ok(body) else ToolResult.err(body)
    }
}

class DynamicCustomTool(private val meta: CustomToolMeta) : AtlasTool {
    override val def: ToolDef = ToolDef(
        name = meta.name,
        description = meta.description + " [dynamic tool: runs '" + meta.command + "' in the distro, args JSON on stdin, result JSON/text on stdout]",
        parameters = try {
            CustomToolJson.parseParameters(meta.parametersJson)
        } catch (_: Exception) {
            Schemas.obj(buildJsonObject {})
        }
    )

    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult =
        CustomToolStore.run(ctx, meta, args.toString())
}

object CustomToolJson {
    private val json = Json { ignoreUnknownKeys = true }
    fun parseParameters(raw: String): JsonObject {
        val text = raw.trim()
        if (text.isEmpty()) return JsonObject(emptyMap())
        return json.parseToJsonElement(text).jsonObject
    }
}

class CustomToolCreateTool : AtlasTool {
    override val def = ToolDef(
        "custom_tool_create",
        "Create a reusable dynamic tool: write a script (python3/sh/etc.) plus the command that runs it. Future sessions can call it directly by name. Args are passed as JSON on stdin; print the result to stdout.",
        Schemas.obj(buildJsonObject {
            put("name", Schemas.str("Tool name, lowercase snake_case, e.g. weather_summary"))
            put("description", Schemas.str("What the tool does and when to use it"))
            put("parameters", Schemas.str("JSON Schema object as a string for the tool arguments"))
            put("command", Schemas.str("Command run inside the tool folder, e.g. python3 main.py"))
            put("script", Schemas.str("Full script file content"))
            put("scriptName", Schemas.str("Script file name, default main.py"))
        }, listOf("name", "description", "command", "script"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val name = args.str("name").trim()
        val description = args.str("description").trim()
        val command = args.str("command").trim()
        val script = args.str("script")
        val scriptName = args.str("scriptName", "main.py").trim().ifBlank { "main.py" }
        val parametersJson = args.str("parameters").trim().ifBlank { """{"type":"object","properties":{}}""" }
        if (!CustomToolStore.isValidName(name)) {
            return@withContext ToolResult.err("error: tool name must match [a-z][a-z0-9_]* (2-64 chars), got '$name'")
        }
        if (description.isEmpty()) return@withContext ToolResult.err("error: custom_tool_create needs a description")
        if (command.isEmpty()) return@withContext ToolResult.err("error: custom_tool_create needs a command")
        if (script.isBlank()) return@withContext ToolResult.err("error: custom_tool_create needs a non-blank script")
        if (!CustomToolStore.isValidScriptName(scriptName)) {
            return@withContext ToolResult.err("error: scriptName must be a plain file name like main.py")
        }
        try {
            CustomToolJson.parseParameters(parametersJson)
        } catch (_: Exception) {
            return@withContext ToolResult.err("error: parameters must be a valid JSON Schema object string")
        }
        val registry = ctx.registry ?: return@withContext ToolResult.err("error: tool registry is not available in this context")
        val alreadyCustom = CustomToolStore.exists(ctx.workspace, name)
        if (registry.find(name) != null && !alreadyCustom) {
            return@withContext ToolResult.err("error: name '$name' is already a built-in tool; pick another name")
        }
        val meta = CustomToolMeta(name, description, parametersJson, command, scriptName)
        CustomToolStore.save(ctx.workspace, meta, script)
        registry.register(DynamicCustomTool(meta))
        ToolResult.ok("Created dynamic tool '$name'. Call it directly as $name(args) from now on. It runs '$command' inside the distro with the args JSON on stdin.")
    }
}

class CustomToolListTool : AtlasTool {
    override val def = ToolDef(
        "custom_tool_list",
        "List dynamic tools created with custom_tool_create (persisted across sessions).",
        Schemas.obj(buildJsonObject {})
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val (metas, invalid) = CustomToolStore.loadAll(ctx.workspace)
        val body = buildString {
            if (metas.isEmpty()) appendLine("No dynamic tools created yet.")
            else {
                appendLine("Dynamic tools (${metas.size}):")
                metas.forEach { appendLine("- ${it.name}: ${it.description} (runs: ${it.command})") }
            }
            if (invalid.isNotEmpty()) appendLine("Invalid tool folders (missing/corrupt tool.json): ${invalid.joinToString(", ")}")
        }
        ToolResult.ok(body.trim())
    }
}

class CustomToolDeleteTool : AtlasTool {
    override val def = ToolDef(
        "custom_tool_delete",
        "Delete a dynamic tool created with custom_tool_create.",
        Schemas.obj(buildJsonObject { put("name", Schemas.str("Dynamic tool name")) }, listOf("name"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = withContext(Dispatchers.IO) {
        val name = args.str("name").trim()
        if (!CustomToolStore.isValidName(name)) return@withContext ToolResult.err("error: invalid tool name '$name'")
        val deleted = CustomToolStore.delete(ctx.workspace, name)
        if (!deleted) return@withContext ToolResult.err("error: dynamic tool '$name' not found")
        ctx.registry?.unregister(name)
        ToolResult.ok("Dynamic tool '$name' deleted.")
    }
}