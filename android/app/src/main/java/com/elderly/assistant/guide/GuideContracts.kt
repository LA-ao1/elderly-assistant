package com.elderly.assistant.guide

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Teaching Script JSON Schema models matching docs/spec.md §3.3.2.
 */
@Serializable
data class TeachingScript(
    @SerialName("script_id") val scriptId: String,
    val title: String,
    val keywords: List<String> = emptyList(),
    @SerialName("target_package") val targetPackage: String,
    @SerialName("entry_action") val entryAction: String = "LAUNCH_APP",
    @SerialName("sensitive_stop_pages") val sensitiveStopPages: List<String> = emptyList(),
    val steps: List<TeachingStep> = emptyList(),
)

@Serializable
data class TeachingStep(
    @SerialName("step_id") val stepId: Int,
    val narration: String,
    val locators: List<ElementLocator> = emptyList(),
    @SerialName("expected_action") val expectedAction: String = "CLICK",
    @SerialName("advance_condition") val advanceCondition: AdvanceCondition? = null,
    @SerialName("timeout_ms") val timeoutMs: Long = 15_000L,
    @SerialName("deviation_hint") val deviationHint: String? = null,
    @SerialName("is_terminal") val isTerminal: Boolean = false,
)

@Serializable
data class ElementLocator(
    val type: String, // TEXT | CONTENT_DESC | VIEW_ID | REGION_FALLBACK
    val value: String? = null,
    val match: String = "CONTAINS", // EXACT | CONTAINS | REGEX
    @SerialName("rect_ratio") val rectRatio: List<Float>? = null, // [l, t, r, b]
)

@Serializable
data class AdvanceCondition(
    val type: String, // ANY_TEXT_APPEAR | WINDOW_CLASS_CONTAINS | PACKAGE_EQUALS
    val values: List<String> = emptyList(),
)

sealed class GuideState {
    data object Idle : GuideState()
    data class RunningScript(val scriptId: String, val stepId: Int, val narration: String) : GuideState()
    data class RunningFallback(val taskGoal: String, val roundIndex: Int, val narration: String) : GuideState()
    data class Deviated(val hint: String, val targetPackage: String) : GuideState()
    data class StoppedForPrivacy(val message: String) : GuideState()
    data class Completed(val summary: String) : GuideState()
}

interface GuideEngine {
    val state: StateFlow<GuideState>
    fun startScript(scriptId: String)
    fun startFallback(taskGoal: String)
    fun replayCurrentNarration()
    fun stop(reason: String = "user_exit")
}
