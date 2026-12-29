package com.elderly.assistant.voice

import kotlinx.coroutines.flow.StateFlow

sealed class VoiceIntentResult {
    data class MatchedScript(val scriptId: String, val utterance: String) : VoiceIntentResult()
    data class FallbackGoal(val taskGoal: String, val utterance: String) : VoiceIntentResult()
    data class Unrecognized(val utterance: String) : VoiceIntentResult()
}

interface VoiceAssistantController {
    val isListening: StateFlow<Boolean>
    fun startListening(onResult: (VoiceIntentResult) -> Unit, onError: (String) -> Unit)
    fun stopListening()
    fun matchOfflineKeywords(utterance: String): String?
}
