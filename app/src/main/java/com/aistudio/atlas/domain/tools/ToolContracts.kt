package com.aistudio.atlas.domain.tools

import com.aistudio.atlas.domain.model.AppSettings
import com.aistudio.atlas.domain.model.ToolDef
import com.aistudio.atlas.domain.model.ToolResult
import com.aistudio.atlas.domain.repository.MemoryRepository
import com.aistudio.atlas.domain.repository.ReminderRepository
import com.aistudio.atlas.domain.repository.SessionRepository
import com.aistudio.atlas.domain.repository.SkillRepository
import com.aistudio.atlas.domain.repository.TaskRepository
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

data class ShellResult(
    val exitCode: Int,
    val output: String,
    val mode: String,
    val command: String = ""
)

interface ShellRunner {
    suspend fun exec(command: String, workSubdir: String = "", timeoutSec: Int = 120, stdin: String? = null): ShellResult
    suspend fun execAndroid(command: String, timeoutSec: Int = 30): ShellResult
    suspend fun status(): String
}

interface SearchService {
    suspend fun search(query: String, limit: Int = 8): String
    suspend fun fetch(url: String): String
    suspend fun http(method: String, url: String, headers: Map<String, String>, body: String?): String
}

interface DeviceApi {
    suspend fun execute(name: String, args: JsonObject): ToolResult
    fun scheduleReminder(id: Long, title: String, triggerAtMs: Long)
    fun cancelReminder(id: Long)
}

class ToolContext(
    val workspace: File,
    val sessions: SessionRepository,
    val memory: MemoryRepository,
    val tasks: TaskRepository,
    val skills: SkillRepository,
    val reminders: ReminderRepository,
    val settings: () -> AppSettings,
    val shell: ShellRunner,
    val search: SearchService,
    val device: DeviceApi,
    val registry: ToolRegistry? = null,
    val isSubagent: Boolean = false,
    val delegate: suspend (prompt: String) -> String = { "error: delegate_task is not available in this scope" }
)

interface AtlasTool {
    val def: ToolDef
    suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult
}

class ToolRegistry(initial: List<AtlasTool> = emptyList()) {
    private val tools = LinkedHashMap<String, AtlasTool>()

    init {
        initial.forEach { tools[it.def.name] = it }
    }

    fun defs(): List<ToolDef> = tools.values.map { it.def }

    fun names(): List<String> = tools.keys.toList()

    fun find(name: String): AtlasTool? = tools[name]

    fun register(tool: AtlasTool) {
        tools[tool.def.name] = tool
    }

    fun unregister(name: String): Boolean = tools.remove(name) != null

    fun clearDynamic(prefix: String = "custom_") {
        tools.keys.filter { it.startsWith(prefix) }.toList().forEach { tools.remove(it) }
    }

    suspend fun execute(ctx: ToolContext, name: String, argumentsJson: String): ToolResult {
        val tool = tools[name] ?: return ToolResult.err(
            "error: unknown tool '$name'. Available tools: ${tools.keys.sorted().joinToString(", ")}"
        )
        val args = parseArgs(argumentsJson)
        return try {
            tool.execute(ctx, args)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.err("error: tool '$name' failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
    }

    private fun parseArgs(raw: String): JsonObject {
        val text = raw.trim()
        if (text.isEmpty() || text == "null") return JsonObject(emptyMap())
        return try {
            Json.parseToJsonElement(text) as? JsonObject ?: JsonObject(emptyMap())
        } catch (_: Exception) {
            JsonObject(emptyMap())
        }
    }
}

object Schemas {
    fun obj(properties: JsonObject, required: List<String> = emptyList()): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("object"))
        put("properties", properties)
        put("required", kotlinx.serialization.json.buildJsonArray {
            required.forEach { add(JsonPrimitive(it)) }
        })
        put("additionalProperties", JsonPrimitive(false))
    }

    fun str(description: String) = buildJsonObject {
        put("type", JsonPrimitive("string"))
        put("description", JsonPrimitive(description))
    }

    fun int(description: String) = buildJsonObject {
        put("type", JsonPrimitive("integer"))
        put("description", JsonPrimitive(description))
    }

    fun bool(description: String) = buildJsonObject {
        put("type", JsonPrimitive("boolean"))
        put("description", JsonPrimitive(description))
    }

    fun strArray(description: String) = buildJsonObject {
        put("type", JsonPrimitive("array"))
        put("description", JsonPrimitive(description))
        put("items", buildJsonObject { put("type", JsonPrimitive("string")) })
    }
}

fun JsonObject.str(name: String, default: String = ""): String =
    (this[name] as? JsonPrimitive)?.content?.takeIf { it != "null" } ?: default

fun JsonObject.longOrNull(name: String): Long? {
    val raw = (this[name] as? JsonPrimitive)?.content ?: return null
    return raw.toLongOrNull()
}

fun JsonObject.intOrNull(name: String): Int? {
    val raw = (this[name] as? JsonPrimitive)?.content ?: return null
    return raw.toIntOrNull() ?: raw.toDoubleOrNull()?.toInt()
}

fun JsonObject.bool(name: String, default: Boolean = false): Boolean {
    val raw = (this[name] as? JsonPrimitive)?.content ?: return default
    return when (raw.lowercase()) {
        "true" -> true
        "false" -> false
        else -> default
    }
}

fun JsonObject.strList(name: String): List<String> {
    val array = this[name] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
    return array.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { s -> s.isNotBlank() } }
}

fun JsonObject.requiredStr(name: String): String = str(name).trim()