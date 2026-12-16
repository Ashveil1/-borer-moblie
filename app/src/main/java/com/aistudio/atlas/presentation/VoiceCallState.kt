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
    val errorMessage: String = ""
)