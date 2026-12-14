package com.aistudio.atlas.data.provider

import com.aistudio.atlas.domain.agent.LlmClient
import com.aistudio.atlas.domain.model.ProviderConfig
import com.aistudio.atlas.domain.model.ProviderKind

object ProviderFactory {
    fun create(config: ProviderConfig): LlmClient = when (config.kind) {
        ProviderKind.OPENAI_COMPAT -> OpenAiCompatClient(config)
        ProviderKind.ANTHROPIC -> AnthropicClient(config)
        ProviderKind.GEMINI -> GeminiClient(config)
    }

    suspend fun fetchModels(config: ProviderConfig): List<String> = create(config).listModels()
}