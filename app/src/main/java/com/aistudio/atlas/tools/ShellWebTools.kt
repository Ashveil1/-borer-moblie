package com.aistudio.atlas.tools

import com.aistudio.atlas.domain.model.ToolDef
import com.aistudio.atlas.domain.model.ToolResult
import com.aistudio.atlas.domain.tools.AtlasTool
import com.aistudio.atlas.domain.tools.Schemas
import com.aistudio.atlas.domain.tools.ToolContext
import com.aistudio.atlas.domain.tools.intOrNull
import com.aistudio.atlas.domain.tools.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class ShellExecTool : AtlasTool {
    override val def = ToolDef(
        "shell_exec",
        "Run a shell command inside the rooted chroot-distro environment (default distro from Settings) with the workspace as the working directory.",
        Schemas.obj(buildJsonObject {
            put("command", Schemas.str("Shell command to run, e.g. python3 --version or ls -la"))
            put("workdir", Schemas.str("Subdirectory of the workspace to run in (default workspace root)"))
            put("timeoutSec", Schemas.int("Timeout in seconds (default 120, max 1800)"))
            put("stdin", Schemas.str("Optional text piped to the command's stdin"))
        }, listOf("command"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val command = args.str("command").trim()
        if (command.isEmpty()) return ToolResult.err("error: shell_exec needs a command")
        val stdin = args.str("stdin").takeIf { it.isNotEmpty() }
        val result = ctx.shell.exec(
            command = command,
            workSubdir = args.str("workdir"),
            timeoutSec = args.intOrNull("timeoutSec") ?: 120,
            stdin = stdin
        )
        val body = buildString {
            appendLine("exit=${result.exitCode} shell=${result.mode}")
            appendLine("command=${result.command}")
            append(result.output.ifBlank { "(no output)" })
        }.trim()
        return if (result.exitCode == 0) ToolResult.ok(body) else ToolResult.err(body)
    }
}

class ShellStatusTool : AtlasTool {
    override val def = ToolDef(
        "shell_status",
        "Diagnose the root shell: su identity, chroot-distro binary, installed distros, and a test command inside the configured distro.",
        Schemas.obj(buildJsonObject {})
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult =
        ToolResult.ok(ctx.shell.status())
}

class WebSearchTool : AtlasTool {
    override val def = ToolDef(
        "web_search",
        "Search the web. Uses the user's TinyFish API key when configured, then falls back to DuckDuckGo. Cite the returned titles/URLs in your answer.",
        Schemas.obj(buildJsonObject {
            put("query", Schemas.str("Search query"))
            put("limit", Schemas.int("Number of results (default 8, max 20)"))
        }, listOf("query"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val query = args.str("query").trim()
        if (query.isEmpty()) return ToolResult.err("error: web_search needs a query")
        val text = ctx.search.search(query, args.intOrNull("limit") ?: 8)
        return if (text.startsWith("error:")) ToolResult.err(text) else ToolResult.ok(text)
    }
}

class WebFetchTool : AtlasTool {
    override val def = ToolDef(
        "web_fetch",
        "Read one web page as clean text (via Jina reader first, then direct fetch).",
        Schemas.obj(buildJsonObject {
            put("url", Schemas.str("http(s) URL to read"))
        }, listOf("url"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val url = args.str("url").trim()
        if (url.isEmpty()) return ToolResult.err("error: web_fetch needs a url")
        val text = ctx.search.fetch(url)
        return if (text.startsWith("error:")) ToolResult.err(text) else ToolResult.ok(text)
    }
}

class HttpRequestTool : AtlasTool {
    override val def = ToolDef(
        "http_request",
        "Make one HTTP request (GET/POST/PUT/PATCH/DELETE/HEAD) with optional headers and text body. Use for APIs the user wants called.",
        Schemas.obj(buildJsonObject {
            put("method", Schemas.str("HTTP method (default GET)"))
            put("url", Schemas.str("http(s) URL"))
            put("headers", buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("object")); put("description", kotlinx.serialization.json.JsonPrimitive("Header name/value pairs")) })
            put("body", Schemas.str("Optional request body text"))
        }, listOf("url"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val url = args.str("url").trim()
        if (url.isEmpty()) return ToolResult.err("error: http_request needs a url")
        val headersObj = args["headers"] as? JsonObject
        val headers = headersObj?.mapNotNull { (k, v) ->
            val text = (v as? kotlinx.serialization.json.JsonPrimitive)?.content ?: v.toString()
            if (k.isBlank()) null else k to text
        }?.toMap().orEmpty()
        val body = if (args["body"] is kotlinx.serialization.json.JsonPrimitive) args.str("body") else null
        val text = ctx.search.http(
            method = args.str("method", "GET"),
            url = url,
            headers = headers,
            body = body?.takeIf { it.isNotEmpty() }
        )
        return if (text.startsWith("error:")) ToolResult.err(text) else ToolResult.ok(text)
    }
}

class DelegateTaskTool : AtlasTool {
    override val def = ToolDef(
        "delegate_task",
        "Hand one self-contained sub-task to a fresh sub-agent with its own context. It returns only the final result, so include every detail it needs in the prompt.",
        Schemas.obj(buildJsonObject {
            put("prompt", Schemas.str("Complete task description for the sub-agent, including paths, expectations, and output format"))
        }, listOf("prompt"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val prompt = args.str("prompt").trim()
        if (prompt.isEmpty()) return ToolResult.err("error: delegate_task needs a prompt")
        val result = ctx.delegate(prompt)
        return if (result.startsWith("error:")) ToolResult.err(result)
        else ToolResult.ok("Sub-agent result:\n$result")
    }
}