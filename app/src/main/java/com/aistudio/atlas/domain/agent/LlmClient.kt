package com.aistudio.atlas.domain.agent

import com.aistudio.atlas.domain.model.AssistantTurn
import com.aistudio.atlas.domain.model.ChatMessage
import com.aistudio.atlas.domain.model.ToolDef

class ProviderException(message: String) : Exception(message)

interface LlmClient {
    suspend fun complete(messages: List<ChatMessage>, tools: List<ToolDef>): AssistantTurn
    suspend fun listModels(): List<String>
}