package com.aistudio.atlas.data.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class McpException(message: String) : Exception(message)

class McpStdioClient(
    private val commandProvider: () -> String,
    private val starter: (String) -> Process,
    private val debug: (String) -> Unit = {}
) {
    private val lock = Any()
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var lines: LinkedBlockingQueue<String>? = null
    private var initialized = false

    @Volatile
    private var nextId = 1

    suspend fun search(query: String, limit: Int): String = withContext(Dispatchers.IO) {
        callTool(
            name = "search",
            arguments = buildJsonObject {
                put("query", JsonPrimitive(query))
                put("limit", JsonPrimitive(limit.coerceIn(1, 100)))
            },
            timeoutMs = 90_000L
        )
    }

    fun close() {
        synchronized(lock) { closeLocked() }
    }

    private fun callTool(name: String, arguments: JsonObject, timeoutMs: Long): String {
        synchronized(lock) {
            ensureStartedLocked()
            val params = buildJsonObject {
                put("name", JsonPrimitive(name))
                put("arguments", arguments)
            }
            val response = requestLocked("tools/call", params, timeoutMs)
            if (toolIsError(response)) {
                val text = extractToolText(response).orEmpty()
                throw McpException("whsearch tool '$name' returned an error: ${text.take(1200).ifBlank { "(no error text)" }}")
            }
            return extractToolText(response)
                ?: throw McpException("whsearch tool '$name' response had no text content: ${response.take(1200)}")
        }
    }

    private fun ensureStartedLocked() {
        val existing = process
        if (existing != null && existing.isAlive && initialized) return
        closeLocked()
        val command = commandProvider().trim()
        if (command.isEmpty()) {
            throw McpException("whsearch command is not configured (Settings > whsearch command)")
        }
        val started = try {
            starter(command)
        } catch (e: Exception) {
            throw McpException("failed to start whsearch ('$command'): ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
        process = started
        writer = BufferedWriter(OutputStreamWriter(started.outputStream, Charsets.UTF_8))
        val queue = LinkedBlockingQueue<String>()
        lines = queue
        startReaderThreads(started, queue)
        try {
            val initParams = buildJsonObject {
                put("protocolVersion", JsonPrimitive("2025-03-26"))
                put("capabilities", JsonObject(emptyMap()))
                put("clientInfo", buildJsonObject {
                    put("name", JsonPrimitive("Atlas"))
                    put("version", JsonPrimitive("0.2.0"))
                })
            }
            requestLocked("initialize", initParams, 30_000L)
            writeLocked(buildNotification("notifications/initialized"))
            initialized = true
            debug("whsearch MCP initialized via command '$command'")
        } catch (e: Exception) {
            closeLocked()
            throw e
        }
    }

    private fun startReaderThreads(proc: Process, queue: LinkedBlockingQueue<String>) {
        Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).useLines { sequence ->
                    sequence.forEach { line -> queue.offer(line) }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; name = "atlas-mcp-stdout"; start() }
        Thread {
            try {
                BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8)).useLines { sequence ->
                    sequence.forEach { line -> if (line.isNotBlank()) debug("whsearch stderr: ${line.take(500)}") }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; name = "atlas-mcp-stderr"; start() }
    }

    private fun requestLocked(method: String, params: JsonObject, timeoutMs: Long): String {
        val id = nextId++
        writeLocked(buildRequest(id, method, params))
        return awaitResponseLocked(id, method, timeoutMs)
    }

    private fun awaitResponseLocked(id: Int, method: String, timeoutMs: Long): String {
        val queue = lines ?: throw McpException("whsearch process is not running")
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val proc = process
            if (proc == null || !proc.isAlive) {
                throw McpException("whsearch process exited while waiting for '$method' response id=$id")
            }
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs <= 0) {
                throw McpException("timed out after ${timeoutMs}ms waiting for MCP response to '$method' id=$id (check the whsearch command, its install inside the distro, and the su grant)")
            }
            val line = queue.poll(minOf(500L, remainingMs), TimeUnit.MILLISECONDS)
            if (line.isNullOrBlank()) continue
            if (matchesId(line, id)) return line
            debug("ignoring MCP message while waiting for id=$id: ${line.take(300)}")
        }
    }

    private fun writeLocked(message: JsonObject) {
        val out = writer ?: throw McpException("whsearch process is not running")
        try {
            out.write(encode(message))
            out.write("\n")
            out.flush()
        } catch (e: Exception) {
            throw McpException("failed to write to whsearch process: ${e.message ?: e::class.simpleName}")
        }
    }

    private fun closeLocked() {
        initialized = false
        try { writer?.close() } catch (_: Exception) {}
        writer = null
        lines = null
        try { process?.destroyForcibly() } catch (_: Exception) {}
        process = null
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun buildRequest(id: Int, method: String, params: JsonObject): JsonObject = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", JsonPrimitive(id))
            put("method", JsonPrimitive(method))
            put("params", params)
        }

        fun buildNotification(method: String, params: JsonObject = JsonObject(emptyMap())): JsonObject = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("method", JsonPrimitive(method))
            put("params", params)
        }

        fun encode(message: JsonObject): String = message.toString()

        fun matchesId(body: String, id: Int): Boolean {
            return try {
                val root = json.parseToJsonElement(body).jsonObject
                root["id"]?.jsonPrimitive?.content?.toIntOrNull() == id
            } catch (_: Exception) {
                false
            }
        }

        fun extractToolText(body: String): String? {
            return try {
                val result = json.parseToJsonElement(body).jsonObject["result"]?.jsonObject ?: return null
                val content = result["content"] as? JsonArray
                val texts = content?.mapNotNull { element ->
                    val block = element.jsonObject
                    if (block["type"]?.jsonPrimitive?.content == "text") {
                        block["text"]?.jsonPrimitive?.content
                    } else {
                        null
                    }
                }
                val joined = texts?.joinToString("\n")?.trim().orEmpty()
                if (joined.isNotEmpty()) joined else result["structuredContent"]?.toString()
            } catch (_: Exception) {
                null
            }
        }

        fun toolIsError(body: String): Boolean {
            return try {
                val result = json.parseToJsonElement(body).jsonObject["result"]?.jsonObject
                result?.get("isError")?.jsonPrimitive?.content == "true"
            } catch (_: Exception) {
                false
            }
        }
    }
}