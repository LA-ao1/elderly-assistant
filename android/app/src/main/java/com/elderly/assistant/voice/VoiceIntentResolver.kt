package com.elderly.assistant.voice

import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.ElderlyApiService
import com.elderly.assistant.core.network.GuideIntentRequest
import com.elderly.assistant.core.network.safeApiCall
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Resolves a spoken utterance following spec §3.3.1 priority:
 * 1. Offline keyword dictionary (instant, zero-network).
 * 2. Cloud LLM semantic classification (`POST /api/v1/guide/intent`) -> SCRIPT or FALLBACK.
 * 3. Graceful fallback to [VoiceIntentResult.Unrecognized] when offline or API fails.
 */
class VoiceIntentResolver(
    private val apiService: ElderlyApiService,
    private val availableScripts: List<String> = OfflineKeywordMatcher.availableScriptIds,
    private val intentTimeoutMs: Long = DEFAULT_INTENT_TIMEOUT_MS,
) {
    fun matchOffline(utterance: String): String? = OfflineKeywordMatcher.match(utterance)

    suspend fun resolve(utterance: String): VoiceIntentResult {
        val cleaned = utterance.trim()
        if (cleaned.isEmpty()) {
            return VoiceIntentResult.Unrecognized("")
        }

        // 1. Offline keyword dictionary has top priority.
        val offlineMatch = matchOffline(cleaned)
        if (offlineMatch != null) {
            return VoiceIntentResult.MatchedScript(
                scriptId = offlineMatch,
                utterance = cleaned,
            )
        }

        // 2. Semantic classification via backend LLM gateway.
        val result = withTimeoutOrNull(intentTimeoutMs) {
            safeApiCall {
                apiService.resolveGuideIntent(
                    GuideIntentRequest(
                        utterance = cleaned,
                        availableScripts = availableScripts,
                    ),
                )
            }
        }

        return when (result) {
            is ApiResult.Success -> {
                val payload = result.data
                when (payload.mode.uppercase()) {
                    "SCRIPT" -> {
                        val scriptId = payload.scriptId?.trim()
                        if (!scriptId.isNullOrEmpty()) {
                            VoiceIntentResult.MatchedScript(scriptId = scriptId, utterance = cleaned)
                        } else {
                            VoiceIntentResult.FallbackGoal(
                                taskGoal = payload.taskGoal.ifBlank { cleaned },
                                utterance = cleaned,
                            )
                        }
                    }
                    "FALLBACK" -> VoiceIntentResult.FallbackGoal(
                        taskGoal = payload.taskGoal.ifBlank { cleaned },
                        utterance = cleaned,
                    )
                    else -> VoiceIntentResult.Unrecognized(cleaned)
                }
            }
            else -> VoiceIntentResult.Unrecognized(cleaned)
        }
    }

    companion object {
        const val DEFAULT_INTENT_TIMEOUT_MS = 5_000L
    }
}
