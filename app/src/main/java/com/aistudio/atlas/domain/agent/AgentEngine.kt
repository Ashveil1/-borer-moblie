package com.aistudio.atlas.domain.agent

import com.aistudio.atlas.domain.model.AppSettings
import com.aistudio.atlas.domain.model.AssistantTurn
import com.aistudio.atlas.domain.model.ChatMessage
import com.aistudio.atlas.domain.model.ChatRole
import com.aistudio.atlas.domain.model.MessageRecord
import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.domain.model.ImageAttachment
import com.aistudio.atlas.domain.model.ToolCall
import com.aistudio.atlas.domain.repository.MemoryRepository
import com.aistudio.atlas.domain.repository.SessionRepository
import com.aistudio.atlas.domain.repository.SkillRepository
import com.aistudio.atlas.domain.repository.TaskRepository
import com.aistudio.atlas.domain.tools.ToolContext
import com.aistudio.atlas.domain.tools.ToolRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun friendlyErrorMessage(technical: String, thai: Boolean): String {
    val lower = technical.lowercase()
    return when {
        lower.contains("unable to resolve host") || lower.contains("unknownhost") -> if (thai) {
            "\u0e40\u0e0a\u0e37\u0e48\u0e2d\u0e21\u0e15\u0e48\u0e2d\u0e40\u0e0b\u0e23\u0e4c\u0e40\u0e27\u0e2d\u0e23\u0e4c\u0e42\u0e21\u0e40\u0e14\u0e25\u0e44\u0e21\u0e48\u0e44\u0e14\u0e49 (DNS \u0e2b\u0e32\u0e42\u0e2e\u0e2a\u0e15\u0e4c\u0e44\u0e21\u0e48\u0e40\u0e08\u0e2d) \u0e40\u0e0a\u0e47\u0e01 Wi-Fi/\u0e2d\u0e34\u0e19\u0e40\u0e17\u0e2d\u0e23\u0e4c\u0e40\u0e19\u0e47\u0e15\u0e41\u0e25\u0e49\u0e27\u0e2a\u0e48\u0e07\u0e07\u0e32\u0e19\u0e40\u0e14\u0e34\u0e21\u0e2d\u0e35\u0e01\u0e04\u0e23\u0e31\u0e49\u0e07\n($technical)"
        } else {
            "Could not reach the model server (DNS lookup failed). Check Wi-Fi/internet, then resend the same prompt.\n($technical)"
        }
        lower.contains("http 401") || lower.contains("http 403") ->
            "The provider rejected the API key (HTTP auth error). Check the key/model in Settings.\n($technical)"
        lower.contains("http 429") ->
            "The provider is rate-limiting requests right now. Wait a moment, then resend.\n($technical)"
        lower.contains("timed out") || lower.contains("timeout") ->
            "The request timed out. Check the connection and resend the same prompt.\n($technical)"
        else -> "Atlas stopped because of an error: $technical"
    }
}

internal fun sanitizeToolHistory(messages: List<ChatMessage>): List<ChatMessage> {
    val out = mutableListOf<ChatMessage>()
    var i = 0
    while (i < messages.size) {
        val message = messages[i]
        if (message.role == ChatRole.ASSISTANT && message.toolCalls.isNotEmpty()) {
            out += message
            val resultsById = mutableMapOf<String, ChatMessage>()
            var j = i + 1
            while (j < messages.size && messages[j].role == ChatRole.TOOL) {
                val toolMessage = messages[j]
                val id = toolMessage.toolCallId
                if (id != null && message.toolCalls.any { it.id == id } && id !in resultsById) {
                    resultsById[id] = toolMessage
                }
                j++
            }
            for (call in message.toolCalls) {
                val existing = resultsById[call.id]
                out += if (existing != null) {
                    existing.copy(content = trimToolResult(existing.content))
                } else {
                    ChatMessage(
                        role = ChatRole.TOOL,
                        content = "[interrupted: no result was recorded for " + call.name + "]",
                        toolCallId = call.id,
                        toolName = call.name
                    )
                }
            }
            i = j
        } else if (message.role == ChatRole.TOOL) {
            i++
        } else {
            out += message
            i++
        }
    }
    return out
}

data class EngineEvents(
    val onToolStart: (name: String, arguments: String) -> Unit = { _, _ -> },
    val onToolEnd: (name: String, preview: String, isError: Boolean) -> Unit = { _, _, _ -> },
    val onAssistant: (text: String) -> Unit = {},
    val onAssistantDelta: (fullTextSoFar: String) -> Unit = {},
    val onReasoningDelta: (fullReasoningSoFar: String) -> Unit = {},
    val onUserMessage: () -> Unit = {}
)

class AgentEngine(
    private val sessions: SessionRepository,
    private val memory: MemoryRepository,
    private val tasks: TaskRepository,
    private val skills: SkillRepository,
    private val settingsProvider: () -> AppSettings,
    private val clientFactory: (ProviderConfig) -> LlmClient,
    private val registry: ToolRegistry,
    private val contextFactory: (isSubagent: Boolean, delegate: suspend (String) -> String) -> ToolContext,
    private val debugLog: (String) -> Unit = {}
) {

    suspend fun run(
        sessionId: Long,
        userText: String,
        events: EngineEvents = EngineEvents(),
        voiceMode: Boolean = false
    ) {
        val settings = settingsProvider()
        val history = sanitizeToolHistory(sessions.sessionMessages(sessionId).map { it.toChatMessage() })
        sessions.addMessage(sessionId, ChatRole.USER.wire, userText)
        events.onUserMessage()
        debugLog("run start session=$sessionId history=${history.size} voice=$voiceMode")

        var messages = mutableListOf<ChatMessage>()
        messages += ChatMessage(ChatRole.SYSTEM, buildSystemPrompt(userText, settings, voiceMode))
        messages += history
        messages += ChatMessage(ChatRole.USER, userText)

        try {
            val provider = settings.activeProvider()
                ?: throw ProviderException("No model provider is selected. Open Settings > Model provider, add one, paste its API key, pick a model, then send again.")
            val client = clientFactory(provider)
            debugLog("run provider=${provider.name} kind=${provider.kind} model=${provider.model}")
            val ctx = contextFactory(false) { prompt -> runSubagent(prompt, client, provider) }
            messages = maybeCompact(messages, client, provider).toMutableList()
            while (true) {
                debugLog("turn start messages=${messages.size} tools=${registry.defs().size}")
                val turn: AssistantTurn = collectTurn(client, messages, events)
                debugLog("turn done textChars=${turn.text.length} toolCalls=${turn.toolCalls.map { it.name }}")
                if (turn.toolCalls.isEmpty()) {
                    val finalText = turn.text.ifBlank { "(Atlas returned an empty response. Try again or check the provider/model in Settings.)" }
                    sessions.addMessage(sessionId, ChatRole.ASSISTANT.wire, finalText)
                    events.onAssistant(finalText)
                    debugLog("run done (no more tool calls)")
                    return
                }
                sessions.addMessage(
                    sessionId = sessionId,
                    role = ChatRole.ASSISTANT.wire,
                    content = turn.text,
                    toolCallsJson = json.encodeToString(turn.toolCalls)
                )
                messages += ChatMessage(ChatRole.ASSISTANT, turn.text, toolCalls = turn.toolCalls)
                val turnImages = mutableListOf<ImageAttachment>()
                for (call in turn.toolCalls) {
                    events.onToolStart(call.name, call.arguments)
                    debugLog("tool call ${call.name} args=${call.arguments.take(1200)}")
                    val result = registry.execute(ctx, call.name, call.arguments)
                    sessions.addMessage(
                        sessionId = sessionId,
                        role = ChatRole.TOOL.wire,
                        content = result.content,
                        toolName = call.name,
                        toolCallId = call.id
                    )
                    messages += ChatMessage(ChatRole.TOOL, trimToolResult(result.content), toolCallId = call.id, toolName = call.name)
                    turnImages += result.images
                    events.onToolEnd(call.name, result.content.take(800), result.isError)
                    debugLog("tool result ${call.name} error=${result.isError} preview=${result.content.take(500).replace("\n", "\\n")}")
                }
                if (turnImages.isNotEmpty()) {
                    messages += ChatMessage(ChatRole.USER, "[Screenshot]", images = turnImages.toList())
                    sessions.addMessage(sessionId, ChatRole.USER.wire, "[Screenshot shown to the model this turn; image not stored in history]")
                }
            }
        } catch (e: CancellationException) {
            debugLog("run cancelled by user")
            throw e
        } catch (e: Exception) {
            val detail = e.stackTraceToString().take(4000)
            debugLog("run failed ${e::class.simpleName}: ${e.message}\n$detail")
            runCatching {
                sessions.addMessage(
                    sessionId,
                    ChatRole.ASSISTANT.wire,
                    friendlyErrorMessage(
                        e.message ?: e::class.simpleName ?: "unknown error",
                        thai = userText.any { it.code in 0x0E01..0x0E5B }
                    )
                )
            }
            throw e
        }
    }

    private suspend fun runSubagent(prompt: String, client: LlmClient, provider: ProviderConfig): String {
        val settings = settingsProvider()
        val ctx = contextFactory(true) { "error: sub-agents cannot delegate further" }
        val messages = mutableListOf(
            ChatMessage(ChatRole.SYSTEM, buildSubagentPrompt(settings, provider)),
            ChatMessage(ChatRole.USER, prompt)
        )
        try {
            while (true) {
                debugLog("subagent turn start messages=${messages.size}")
                val turn = collectTurn(client, messages, null)
                if (turn.toolCalls.isEmpty()) {
                    return turn.text.ifBlank { "(subagent finished with no text output)" }
                }
                messages += ChatMessage(ChatRole.ASSISTANT, turn.text, toolCalls = turn.toolCalls)
                for (call in turn.toolCalls) {
                    debugLog("subagent tool ${call.name}")
                    val result = registry.execute(ctx, call.name, call.arguments)
                    messages += ChatMessage(ChatRole.TOOL, result.content, toolCallId = call.id, toolName = call.name)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog("subagent failed ${e::class.simpleName}: ${e.message}")
            return "error: subagent failed: ${e.message ?: e::class.simpleName}"
        }
    }

    private class ToolBuilder(var id: String?, var name: String?) {
        val args = StringBuilder()
        fun toToolCall(index: Int): ToolCall = ToolCall(id ?: "call_$index", name.orEmpty(), args.toString().ifBlank { "{}" })
    }

    private suspend fun collectTurn(client: LlmClient, messages: List<ChatMessage>, events: EngineEvents?, includeTools: Boolean = true): AssistantTurn {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val builders = linkedMapOf<Int, ToolBuilder>()
        val startedAt = System.currentTimeMillis()
        var firstDeltaAt: Long? = null
        var deltaCount = 0
        var reasoningDeltaCount = 0
        client.stream(messages, if (includeTools) registry.defs() else emptyList()).collect { delta ->
            if (delta.textDelta.isNotEmpty() || delta.toolCalls.isNotEmpty() || delta.reasoningDelta.isNotEmpty()) {
                if (firstDeltaAt == null) firstDeltaAt = System.currentTimeMillis()
                deltaCount++
            }
            if (delta.reasoningDelta.isNotEmpty()) {
                reasoning.append(delta.reasoningDelta)
                reasoningDeltaCount++
                events?.onReasoningDelta(reasoning.toString())
            }
            if (delta.textDelta.isNotEmpty()) {
                text.append(delta.textDelta)
                events?.onAssistantDelta(text.toString())
            }
            for (call in delta.toolCalls) {
                val builder = builders.getOrPut(call.index) { ToolBuilder(call.id, call.name) }
                if (!call.id.isNullOrBlank()) builder.id = call.id
                if (!call.name.isNullOrBlank()) builder.name = call.name
                if (call.argumentsDelta.isNotEmpty()) builder.args.append(call.argumentsDelta)
            }
        }
        debugLog(
            "stream done deltas=$deltaCount reasoningDeltas=$reasoningDeltaCount " +
                "firstDeltaMs=${firstDeltaAt?.let { it - startedAt } ?: -1} durationMs=${System.currentTimeMillis() - startedAt} " +
                "textChars=${text.length} reasoningChars=${reasoning.length} toolCalls=${builders.size}"
        )
        val calls = builders.entries.sortedBy { it.key }.mapNotNull { (index, builder) ->
            if (builder.name.isNullOrBlank()) null else builder.toToolCall(index)
        }
        return AssistantTurn(text.toString().trim(), calls)
    }

    private suspend fun maybeCompact(messages: List<ChatMessage>, client: LlmClient, provider: ProviderConfig): List<ChatMessage> {
        val window = ContextWindows.windowFor(provider)
        val threshold = ContextWindows.compactionThreshold(window)
        val estimated = ContextWindows.estimateTokens(messages)
        debugLog("context estimate tokens=$estimated window=$window threshold=$threshold")
        if (estimated <= threshold) return messages
        val systemPrefix = messages.takeWhile { it.role == ChatRole.SYSTEM }
        val rest = messages.drop(systemPrefix.size)
        val tailBudget = window * 35 / 100
        var tailStart = rest.size
        var tailTokens = 0
        for (index in rest.indices.reversed()) {
            val cost = ContextWindows.estimateMessageTokens(rest[index])
            if (tailTokens + cost > tailBudget && tailStart < rest.size) break
            tailTokens += cost
            tailStart = index
        }
        while (tailStart < rest.size && rest[tailStart].role == ChatRole.TOOL) tailStart++
        if (tailStart <= 0) return messages
        val compactedPart = rest.subList(0, tailStart)
        val transcript = buildString {
            compactedPart.forEach { msg ->
                appendLine(msg.role.wire.uppercase() + ": " + msg.content.take(2000))
                msg.toolCalls.forEach { call -> appendLine("  tool_call " + call.name + " " + call.arguments.take(400)) }
            }
        }
        val summaryTurn = try {
            collectTurn(
                client,
                listOf(
                    ChatMessage(ChatRole.SYSTEM, "You summarize conversations for context compaction. Preserve user goals and preferences, decisions made, important facts, names, file paths, URLs, completed work, the current pending task, and errors encountered with their fixes. Be concise but complete. Do not invent facts."),
                    ChatMessage(ChatRole.USER, "Summarize this earlier conversation part:\n" + transcript.take(60000))
                ),
                events = null,
                includeTools = false
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            debugLog("context compaction failed, keeping full context: " + (e.message ?: e::class.simpleName))
            return messages
        }
        val summary = summaryTurn.text.trim()
        if (summary.isBlank()) return messages
        val compacted = systemPrefix + ChatMessage(ChatRole.USER, "[Compacted summary of earlier conversation]\n" + summary) + rest.subList(tailStart, rest.size)
        debugLog("context compacted before=" + estimated + " after=" + ContextWindows.estimateTokens(compacted) + " window=" + window + " keptTail=" + (rest.size - tailStart))
        return compacted
    }

    private suspend fun buildSystemPrompt(userText: String, settings: AppSettings, voiceMode: Boolean): String {
        val nowText = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())
        val skillList = runCatching { skills.allSkills() }.getOrDefault(emptyList())
        val memoryHits = runCatching { memory.searchMemory(userText) }.getOrDefault(emptyList())
        val memoryRecent = runCatching { memory.allMemory().take(10) }.getOrDefault(emptyList())
        val memoryMerged = (memoryHits + memoryRecent).distinctBy { it.id }.take(15)
        val openTasks = runCatching { tasks.allTasks().filter { it.status != "done" } }.getOrDefault(emptyList()).take(30)
        return buildString {
            appendLine("You are Atlas, a personal AI agent running on the user's rooted Android phone.")
            appendLine("Language: reply in the same language the user writes in (Thai or English; mirror code-switching if they mix). Tool names stay English.")
            if (voiceMode) {
                appendLine("Live voice call mode: your reply is read aloud by TTS.")
                appendLine("- Answer immediately and briefly (usually 1-2 short sentences). Do not narrate reasoning, lists, markdown, or steps unless asked.")
                appendLine("- If a tool is needed, say one short progress phrase before calling it, then report the result briefly.")
            }
            appendLine("How you work:")
            appendLine("- If the request is unclear, or a needed target/path/recipient/value is ambiguous, ask ONE short clarifying question and stop. Do not guess missing parameters.")
            appendLine("- Otherwise keep working: when a tool fails, read its error, adjust approach, and retry with another method. Continue until the task is actually done. Never claim success without evidence from tool outputs.")
            appendLine("- Prefer checking reality with tools (files, shell_status, web_search, device state) over assuming.")
            appendLine("- You have root through the shell tool (su -> chroot-distro '${settings.distro}'). Use it directly when needed; there is no per-action confirmation step.")
            appendLine("- For current facts (news, prices, versions, docs), use web_search then web_fetch, and name the sources you used.")
            appendLine("- Save durable user facts with memory_save, plans with task_add/task_update, and reusable workflows with skill_save when they will help future sessions.")
            appendLine("- Dynamic tools created with custom_tool_create persist across sessions and can be called directly by name.")
            appendLine()
            appendLine("Current date/time: $nowText")
            appendLine("Distro for shell_exec: ${settings.distro}")
            if (skillList.isNotEmpty()) {
                appendLine()
                appendLine("Saved skills (call skill_get by name before following one):")
                skillList.forEach { appendLine("- ${it.name}: ${it.description}") }
            }
            if (memoryMerged.isNotEmpty()) {
                appendLine()
                appendLine("Relevant memories about the user:")
                memoryMerged.forEach { appendLine("- [${it.kind}] ${it.content}") }
            }
            if (openTasks.isNotEmpty()) {
                appendLine()
                appendLine("Open tasks:")
                openTasks.forEach { appendLine("- #${it.id} [${it.status}] ${it.title}") }
            }
        }.trim()
    }

    private fun buildSubagentPrompt(settings: AppSettings, provider: ProviderConfig): String = buildString {
        appendLine("You are a focused sub-agent of Atlas, a personal agent on a rooted Android phone. Model: ${provider.model}.")
        appendLine("Complete exactly the delegated task. Reply in the same language as the task (Thai or English).")
        appendLine("- You cannot ask the user questions: if something is ambiguous, choose the safest reasonable interpretation, state the assumption in your result, and continue.")
        appendLine("- Keep trying alternative approaches when tools fail. Base your result only on tool outputs; quote concrete evidence (paths, values, lines).")
        appendLine("- shell_exec runs via su -> chroot-distro '${settings.distro}' in the Atlas workspace.")
        appendLine("Return a concise result the parent agent can relay verbatim.")
    }.trim()

    private fun MessageRecord.toChatMessage(): ChatMessage {
        val calls = if (toolCallsJson.isNullOrBlank()) emptyList() else try {
            json.decodeFromString<List<ToolCall>>(toolCallsJson)
        } catch (_: Exception) {
            emptyList()
        }
        return ChatMessage(
            role = ChatRole.fromWire(role),
            content = content,
            toolCallId = toolCallId,
            toolName = toolName,
            toolCalls = calls
        )
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}