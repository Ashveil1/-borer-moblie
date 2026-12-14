package com.aistudio.atlas.domain.agent

import com.aistudio.atlas.domain.model.ChatMessage
import com.aistudio.atlas.domain.model.ToolDef
import kotlinx.coroutines.flow.Flow

class ProviderException(message: String) : Exception(message)

data class ToolCallDelta(
    val index: Int,
    val id: String? = null,
    val name: String? = null,
    val argumentsDelta: String = ""
)

data class StreamDelta(
    val textDelta: String = "",
    val toolCalls: List<ToolCallDelta> = emptyList(),
    val reasoningDelta: String = ""
)

interface LlmClient {
    fun stream(messages: List<ChatMessage>, tools: List<ToolDef>): Flow<StreamDelta>
    suspend fun listModels(): List<String>
}