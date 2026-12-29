package com.elderly.assistant.guide

import android.graphics.Bitmap
import com.elderly.assistant.accessibility.AccessibilityEventBus
import com.elderly.assistant.accessibility.ScreenSnapshot
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.ElderlyApiService
import com.elderly.assistant.core.network.GuideFallbackRequest
import com.elderly.assistant.core.network.GuideFallbackResponse
import com.elderly.assistant.core.network.SomElementDto
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.privacy.PrivacyCircuitBreaker
import com.elderly.assistant.core.privacy.SensitivePageGuard
import com.elderly.assistant.core.privacy.TextRedactor
import com.elderly.assistant.core.tts.TtsSpeaker
import com.elderly.assistant.overlay.GuideNarrationBarState
import com.elderly.assistant.overlay.HighlightRect
import com.elderly.assistant.overlay.OverlayController
import com.elderly.assistant.overlay.OverlayLayoutPolicy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Abstraction for capturing and encoding the SoM-annotated screenshot as JPEG-70 Base64.
 * In production this uses `AccessibilityService.takeScreenshot()` + [SomBitmapAnnotator];
 * unit tests can inject a lightweight deterministic stub.
 */
fun interface SomImageProvider {
    suspend fun captureAnnotatedBase64(
        elements: List<SomElementDto>,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): String?
}

/**
 * Default Android [SomImageProvider] backed by [AccessibilityEventBus.activeController]
 * and [SomBitmapAnnotator] (<=1080px, JPEG 70%, immediate `Bitmap.recycle()`).
 */
class AccessibilitySomImageProvider(
    private val eventBus: AccessibilityEventBus,
    private val circuitBreaker: PrivacyCircuitBreaker,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : SomImageProvider {

    override suspend fun captureAnnotatedBase64(
        elements: List<SomElementDto>,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): String? {
        if (!circuitBreaker.canTakeScreenshot()) return null
        val controller = eventBus.activeController ?: return null

        val rawBitmap: Bitmap = suspendCancellableCoroutine { cont ->
            controller.requestScreenshotIfAllowed { bmp ->
                if (cont.isActive) {
                    cont.resume(bmp)
                } else if (bmp != null && !bmp.isRecycled) {
                    bmp.recycle()
                }
            }
        } ?: return null

        return withContext(computeDispatcher) {
            if (!circuitBreaker.canTakeScreenshot()) {
                if (!rawBitmap.isRecycled) rawBitmap.recycle()
                return@withContext null
            }
            SomBitmapAnnotator.annotateAndEncodeBase64(
                sourceBitmap = rawBitmap,
                elements = elements,
                screenWidthPx = screenWidthPx,
                screenHeightPx = screenHeightPx,
            )
        }
    }
}

sealed class SomStepOutcome {
    data class Highlighted(
        val action: String,
        val rect: HighlightRect?,
        val narration: String,
        val markId: Int?,
        val confidence: Double,
    ) : SomStepOutcome()

    data class Completed(val narration: String) : SomStepOutcome()
    data class StoppedForPrivacy(val message: String) : SomStepOutcome()
    data class CannotHelp(val narration: String) : SomStepOutcome()
    data class Failed(val narration: String) : SomStepOutcome()
}

/**
 * Coordinates Set-of-Mark (SoM) vision LLM fallback guidance (spec §3.3.5 & Ticket 013).
 *
 * Guarantees:
 * - Pre-check against [SensitivePageGuard] & [PrivacyCircuitBreaker] (zero capture on sensitive pages)
 * - Max 40 visible >=24dp nodes, PII-redacted via [TextRedactor]
 * - 8s hard timeout calling `/api/v1/guide/fallback`
 * - Exact local `boundsInScreen` lookup by `mark_id` (invalid mark_id safely downgrades)
 * - 1.2s UI stability debounce before advancing to the next round
 * - Hard limit of 8 rounds per task to prevent infinite loops
 */
class SomFallbackCoordinator(
    private val apiService: ElderlyApiService,
    private val sensitivePageGuard: SensitivePageGuard,
    private val circuitBreaker: PrivacyCircuitBreaker,
    textRedactor: TextRedactor,
    private val imageProvider: SomImageProvider,
    private val overlayController: OverlayController,
    private val ttsSpeaker: TtsSpeaker,
    private val scope: CoroutineScope,
    private val onStateChanged: (GuideState) -> Unit,
    private val onCallFamily: () -> Unit,
    private val onExitRequested: () -> Unit,
    private val apiTimeoutMs: Long = API_TIMEOUT_MS,
    private val uiStableDebounceMs: Long = UI_STABLE_DEBOUNCE_MS,
    private val maxRounds: Int = MAX_ROUNDS,
) {
    private val nodeSelector = SomNodeSelector(textRedactor)

    private var activeTaskGoal: String? = null
    private var currentRound: Int = 0
    private val stepHistory = mutableListOf<String>()
    private var lastAnalyzedFingerprint: Int? = null
    private var lastSnapshot: ScreenSnapshot? = null
    private var lastNarration: String = ""
    private var waitingForUiChange: Boolean = false
    private var inFlightJob: Job? = null
    private var debounceJob: Job? = null

    val isRunning: Boolean
        get() = activeTaskGoal != null

    val roundCount: Int
        get() = currentRound

    fun startSession(taskGoal: String, initialSnapshot: ScreenSnapshot?) {
        stopSession()
        val goal = taskGoal.trim()
        if (goal.isEmpty()) return

        if (circuitBreaker.isTripped) {
            emitPrivacyStop()
            return
        }

        activeTaskGoal = goal
        currentRound = 0
        stepHistory.clear()
        lastAnalyzedFingerprint = null
        lastSnapshot = initialSnapshot
        waitingForUiChange = false

        val startNarration = "正在帮您看屏幕，请稍等几秒钟"
        lastNarration = startNarration
        onStateChanged(GuideState.RunningFallback(goal, roundIndex = 0, narration = startNarration))
        showFallbackNarration(startNarration, targetRect = null, screenHeightPx = initialSnapshot?.screenHeightPx ?: 0)
        ttsSpeaker.speak(startNarration)

        if (initialSnapshot != null) {
            triggerNextRound(initialSnapshot)
        }
    }

    fun onScreenSnapshot(snapshot: ScreenSnapshot) {
        if (activeTaskGoal == null) return
        lastSnapshot = snapshot

        // Pre-check sensitive page immediately on every snapshot
        if (isSensitiveSnapshot(snapshot)) {
            emitPrivacyStop()
            return
        }

        // First snapshot after session started without one
        if (currentRound == 0 && inFlightJob?.isActive != true) {
            triggerNextRound(snapshot)
            return
        }

        if (!waitingForUiChange) return
        val newFingerprint = snapshot.contentFingerprint()
        if (newFingerprint == lastAnalyzedFingerprint) return

        // UI changed: debounce for 1.2s until screen stabilizes before next round
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(uiStableDebounceMs)
            val latest = lastSnapshot ?: return@launch
            if (activeTaskGoal == null || !waitingForUiChange) return@launch
            if (isSensitiveSnapshot(latest)) {
                emitPrivacyStop()
                return@launch
            }
            if (currentRound >= maxRounds) {
                finishMaxRoundsReached()
                return@launch
            }
            triggerNextRound(latest)
        }
    }

    /**
     * Runs a single SoM fallback round for a mismatched step inside a preset teaching script
     * without taking over the full multi-round session lifecycle.
     */
    suspend fun runSingleStep(
        taskGoal: String,
        snapshot: ScreenSnapshot,
        stepIndex: Int = 1,
        history: List<String> = emptyList(),
    ): SomStepOutcome {
        if (isSensitiveSnapshot(snapshot)) {
            return SomStepOutcome.StoppedForPrivacy(PRIVACY_SOM_STOP_MESSAGE)
        }

        val selection = nodeSelector.select(snapshot)
        val imageBase64 = imageProvider.captureAnnotatedBase64(
            elements = selection.elements,
            screenWidthPx = snapshot.screenWidthPx,
            screenHeightPx = snapshot.screenHeightPx,
        )
        if (imageBase64.isNullOrBlank()) {
            return if (circuitBreaker.isTripped) {
                SomStepOutcome.StoppedForPrivacy(PRIVACY_SOM_STOP_MESSAGE)
            } else {
                SomStepOutcome.Failed(NETWORK_SLOW_MESSAGE)
            }
        }

        val request = GuideFallbackRequest(
            taskGoal = taskGoal,
            stepIndex = stepIndex,
            stepHistory = history,
            imageBase64 = imageBase64,
            elements = selection.elements,
        )

        val apiResult = withTimeoutOrNull(apiTimeoutMs) {
            safeApiCall { apiService.requestGuideFallback(request) }
        }

        if (circuitBreaker.isTripped) {
            return SomStepOutcome.StoppedForPrivacy(PRIVACY_SOM_STOP_MESSAGE)
        }

        return when (apiResult) {
            is ApiResult.Success -> interpretResponse(apiResult.data, selection.boundsByMarkId)
            null, is ApiResult.NetworkError, is ApiResult.ApiError -> {
                SomStepOutcome.Failed(NETWORK_SLOW_MESSAGE)
            }
        }
    }

    fun retryCurrentScreen() {
        val snapshot = lastSnapshot ?: return
        if (activeTaskGoal == null) return
        if (currentRound >= maxRounds) {
            finishMaxRoundsReached()
            return
        }
        triggerNextRound(snapshot)
    }

    fun replayNarration() {
        if (lastNarration.isNotBlank()) {
            ttsSpeaker.speak(lastNarration)
        }
    }

    fun stopSession() {
        inFlightJob?.cancel()
        inFlightJob = null
        debounceJob?.cancel()
        debounceJob = null
        activeTaskGoal = null
        currentRound = 0
        waitingForUiChange = false
        lastAnalyzedFingerprint = null
        stepHistory.clear()
    }

    private fun triggerNextRound(snapshot: ScreenSnapshot) {
        val goal = activeTaskGoal ?: return
        if (isSensitiveSnapshot(snapshot)) {
            emitPrivacyStop()
            return
        }
        if (currentRound >= maxRounds) {
            finishMaxRoundsReached()
            return
        }

        inFlightJob?.cancel()
        debounceJob?.cancel()
        waitingForUiChange = false

        val nextRound = currentRound + 1
        currentRound = nextRound
        lastAnalyzedFingerprint = snapshot.contentFingerprint()

        inFlightJob = scope.launch {
            val outcome = runSingleStep(
                taskGoal = goal,
                snapshot = snapshot,
                stepIndex = nextRound,
                history = stepHistory.toList(),
            )
            if (activeTaskGoal != goal) return@launch

            when (outcome) {
                is SomStepOutcome.StoppedForPrivacy -> {
                    emitPrivacyStop()
                }

                is SomStepOutcome.Completed -> {
                    overlayController.hideHighlight()
                    lastNarration = outcome.narration
                    showFallbackNarration(outcome.narration, null, snapshot.screenHeightPx)
                    ttsSpeaker.speak(outcome.narration)
                    stopSession()
                    onStateChanged(GuideState.Completed(outcome.narration))
                }

                is SomStepOutcome.Highlighted -> {
                    stepHistory.add("第${nextRound}步(${outcome.action}): ${outcome.narration}")
                    lastNarration = outcome.narration
                    if (outcome.rect != null) {
                        overlayController.showHighlight(outcome.rect)
                    } else {
                        overlayController.hideHighlight()
                    }
                    showFallbackNarration(outcome.narration, outcome.rect, snapshot.screenHeightPx)
                    ttsSpeaker.speak(outcome.narration)
                    onStateChanged(GuideState.RunningFallback(goal, nextRound, outcome.narration))
                    waitingForUiChange = true
                }

                is SomStepOutcome.CannotHelp -> {
                    overlayController.hideHighlight()
                    lastNarration = outcome.narration
                    showFallbackNarration(outcome.narration, null, snapshot.screenHeightPx)
                    ttsSpeaker.speak(outcome.narration)
                    onStateChanged(GuideState.RunningFallback(goal, nextRound, outcome.narration))
                    waitingForUiChange = false
                }

                is SomStepOutcome.Failed -> {
                    overlayController.hideHighlight()
                    lastNarration = outcome.narration
                    showFallbackNarration(outcome.narration, null, snapshot.screenHeightPx)
                    ttsSpeaker.speak(outcome.narration)
                    onStateChanged(GuideState.RunningFallback(goal, nextRound, outcome.narration))
                    waitingForUiChange = false
                }
            }
        }
    }

    private fun interpretResponse(
        response: GuideFallbackResponse,
        boundsByMarkId: Map<Int, HighlightRect>,
    ): SomStepOutcome {
        val action = response.action.trim().uppercase()
        val narration = response.narration.trim()

        return when (action) {
            "DONE" -> SomStepOutcome.Completed(
                narration = narration.ifEmpty { "已经帮您完成操作啦" },
            )

            "CLICK" -> {
                val markId = response.markId
                val exactBounds = markId?.let { boundsByMarkId[it] }
                if (exactBounds == null) {
                    // Safety red line (Ticket 013): invalid mark_id must safely downgrade, never guess pixels.
                    SomStepOutcome.CannotHelp(INVALID_MARK_MESSAGE)
                } else {
                    SomStepOutcome.Highlighted(
                        action = "CLICK",
                        rect = exactBounds,
                        narration = narration.ifEmpty { "请点击框起来的这个按钮" },
                        markId = markId,
                        confidence = response.confidence,
                    )
                }
            }

            "SCROLL_DOWN" -> SomStepOutcome.Highlighted(
                action = "SCROLL_DOWN",
                rect = null,
                narration = narration.ifEmpty { "请用手指轻轻往上滑一下屏幕，往下看更多内容" },
                markId = null,
                confidence = response.confidence,
            )

            "INPUT" -> {
                val exactBounds = response.markId?.let { boundsByMarkId[it] }
                SomStepOutcome.Highlighted(
                    action = "INPUT",
                    rect = exactBounds,
                    narration = narration.ifEmpty { "请点击输入框并输入需要的内容" },
                    markId = response.markId,
                    confidence = response.confidence,
                )
            }

            "CANNOT_HELP" -> SomStepOutcome.CannotHelp(
                narration = narration.ifEmpty { CANNOT_HELP_MESSAGE },
            )

            else -> SomStepOutcome.CannotHelp(
                narration = narration.ifEmpty { CANNOT_HELP_MESSAGE },
            )
        }
    }

    private fun finishMaxRoundsReached() {
        overlayController.hideHighlight()
        lastNarration = MAX_ROUNDS_MESSAGE
        val height = lastSnapshot?.screenHeightPx ?: 0
        showFallbackNarration(MAX_ROUNDS_MESSAGE, null, height)
        ttsSpeaker.speak(MAX_ROUNDS_MESSAGE)
        stopSession()
        onStateChanged(GuideState.Completed(MAX_ROUNDS_MESSAGE))
    }

    private fun emitPrivacyStop() {
        stopSession()
        overlayController.hideHighlight()
        overlayController.hideNarrationBar()
        lastNarration = PRIVACY_SOM_STOP_MESSAGE
        ttsSpeaker.speak(PRIVACY_SOM_STOP_MESSAGE)
        onStateChanged(GuideState.StoppedForPrivacy(PRIVACY_SOM_STOP_MESSAGE))
    }

    private fun isSensitiveSnapshot(snapshot: ScreenSnapshot): Boolean {
        if (circuitBreaker.isTripped) return true
        val check = sensitivePageGuard.evaluate(
            packageName = snapshot.packageName,
            activityOrClassName = snapshot.className,
            visibleTexts = snapshot.collectVisibleTexts(),
        )
        return check.isSensitive
    }

    private fun showFallbackNarration(
        narration: String,
        targetRect: HighlightRect?,
        screenHeightPx: Int,
    ) {
        val dockAtTop = OverlayLayoutPolicy.shouldDockNarrationAtTop(targetRect, screenHeightPx)
        overlayController.showNarrationBar(
            state = GuideNarrationBarState(
                narration = narration,
                visible = true,
                dockAtTop = dockAtTop,
                showReturnToAppButton = false,
            ),
            onReplay = { retryOrReplay() },
            onExit = onExitRequested,
            onCallFamily = onCallFamily,
            onReturnToApp = null,
        )
    }

    private fun retryOrReplay() {
        if (!waitingForUiChange && activeTaskGoal != null && lastSnapshot != null && currentRound < maxRounds) {
            retryCurrentScreen()
        } else {
            replayNarration()
        }
    }

    companion object {
        const val MAX_ROUNDS: Int = 8
        const val API_TIMEOUT_MS: Long = 8_000L
        const val UI_STABLE_DEBOUNCE_MS: Long = 1_200L

        const val PRIVACY_SOM_STOP_MESSAGE = "涉及隐私页面，无法看屏教学，助手已退出保护您的隐私"
        const val NETWORK_SLOW_MESSAGE = "网络有点慢，可以点下面按钮重看一次，或直接找儿女帮忙"
        const val CANNOT_HELP_MESSAGE = "这个页面有点复杂，您可以点下方重看一次，或直接找儿女帮忙"
        const val INVALID_MARK_MESSAGE = "当前按钮位置不太清晰，您可以点重看一次，或直接找儿女帮忙"
        const val MAX_ROUNDS_MESSAGE = "已经帮您引导了8步啦，如果还没完成，可以点下面找儿女帮忙"
    }
}
