package com.aistudio.atlas.presentation

enum class VoiceCallState {
    Idle,
    Listening,
    Thinking,
    Speaking,
    Error
}

data class VoiceUiState(
    val inCall: Boolean = false,
    val state: VoiceCallState = VoiceCallState.Idle,
    val userPartial: String = "",
    val assistantText: String = "",
    val errorMessage: String = "",
    val ttsNotice: String = "",
    val audioLevel: Float = 0f,
    val screenMode: Boolean = true,
    val screenshotPath: String? = null,
    val screenshotTick: Int = 0
)
