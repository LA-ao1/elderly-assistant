package com.elderly.assistant.guide

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.elderly.assistant.accessibility.AccessibilityEventListener
import com.elderly.assistant.accessibility.AccessibilityNodeExtractor
import com.elderly.assistant.accessibility.AccessibilitySnapshotEvent
import com.elderly.assistant.accessibility.ScreenSnapshot
import com.elderly.assistant.core.network.ElderlyApiService
import com.elderly.assistant.core.privacy.PrivacyCircuitBreaker
import com.elderly.assistant.core.privacy.SensitivePageGuard
import com.elderly.assistant.core.privacy.SensitiveReason
import com.elderly.assistant.core.privacy.TextRedactor
import com.elderly.assistant.core.tts.TtsSpeaker
import com.elderly.assistant.overlay.GuideNarrationBarState
import com.elderly.assistant.overlay.HighlightRect
import com.elderly.assistant.overlay.OverlayController
import com.elderly.assistant.overlay.OverlayLayoutPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Abstraction for launching a target app or calling family from [DefaultGuideEngine].
 */
interface GuideSystemActions {
    fun launchApp(packageName: String): Boolean
    fun dialEmergencyFamily(): Boolean
    fun navigateHome(): Boolean = false
}

/**
 * Hybrid floating guidance engine (Tickets 009, 010, 011, 013; spec §3.3):
 * - Runs offline preset teaching scripts with multi-strategy localization & jump-ahead lookahead
 * - Detects app deviation (>2s away from target package) and step timeouts (`timeout_ms`)
 * - Strictly enforces privacy circuit breaker & payment password page termination (Ticket 010)
 * - Seamlessly falls back to a single-step SoM vision call when all accessibility locators fail
 * - Runs full multi-round SoM vision fallback via [startFallback] (max 8 rounds)
 */
class DefaultGuideEngine(
    private val scriptRepository: TeachingScriptRepository,
    private val overlayController: OverlayController,
    private val ttsSpeaker: TtsSpeaker,
    private val sensitivePageGuard: SensitivePageGuard,
    private val circuitBreaker: PrivacyCircuitBreaker,
    textRedactor: TextRedactor,
    guideFallbackApiService: ElderlyApiService,
    somImageProvider: SomImageProvider,
    private val systemActions: GuideSystemActions,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val packageDeviationThresholdMs: Long = PACKAGE_DEVIATION_THRESHOLD_MS,
    private val somApiTimeoutMs: Long = SomFallbackCoordinator.API_TIMEOUT_MS,
    private val somUiStableDebounceMs: Long = SomFallbackCoordinator.UI_STABLE_DEBOUNCE_MS,
) : GuideEngine, AccessibilityEventListener {

    private val _state = MutableStateFlow<GuideState>(GuideState.Idle)
    override val state: StateFlow<GuideState> = _state.asStateFlow()

    private val somCoordinator = SomFallbackCoordinator(
        apiService = guideFallbackApiService,
        sensitivePageGuard = sensitivePageGuard,
        circuitBreaker = circuitBreaker,
        textRedactor = textRedactor,
        imageProvider = somImageProvider,
        overlayController = overlayController,
        ttsSpeaker = ttsSpeaker,
        scope = scope,
        onStateChanged = { newState -> _state.value = newState },
        onCallFamily = { systemActions.dialEmergencyFamily() },
        onExitRequested = { stop("user_exit") },
        apiTimeoutMs = somApiTimeoutMs,
        uiStableDebounceMs = somUiStableDebounceMs,
    )

    private var activeScript: TeachingScript? = null
    private var currentStepIndex: Int = 0
    private var currentNarration: String = ""
    private var lastSnapshot: ScreenSnapshot? = null
    private var leftTargetSinceMs: Long? = null
    private var isDeviated: Boolean = false
    private val stepSomAttempted = HashSet<Int>()

    private var stepTimeoutJob: Job? = null
    private var packageDeviationJob: Job? = null
    private var singleStepSomJob: Job? = null
    private var terminalAutoHideJob: Job? = null

    val somRoundCount: Int
        get() = somCoordinator.roundCount

    override fun startScript(scriptId: String) {
        if (circuitBreaker.isTripped) {
            stopForPrivacy(PRIVACY_GENERAL_STOP_MESSAGE)
            return
        }

        val script = scriptRepository.findById(scriptId)
        if (script == null) {
            startFallback(scriptId)
            return
        }

        cancelInternalJobs()
        somCoordinator.stopSession()

        activeScript = script
        currentStepIndex = 0
        leftTargetSinceMs = null
        isDeviated = false
        stepSomAttempted.clear()

        if (script.entryAction.equals("LAUNCH_APP", ignoreCase = true) && script.targetPackage.isNotBlank()) {
            systemActions.launchApp(script.targetPackage)
        }

        val firstStep = script.steps.firstOrNull()
        if (firstStep == null) {
            stop("empty_script")
            return
        }

        enterStep(script, stepIndex = 0, snapshot = lastSnapshot?.takeIf { it.packageName == script.targetPackage })
    }

    override fun startFallback(taskGoal: String) {
        cancelInternalJobs()
        activeScript = null
        currentStepIndex = 0
        leftTargetSinceMs = null
        isDeviated = false
        stepSomAttempted.clear()

        somCoordinator.startSession(taskGoal, lastSnapshot)
    }

    override fun replayCurrentNarration() {
        if (somCoordinator.isRunning) {
            somCoordinator.replayNarration()
            return
        }
        if (currentNarration.isNotBlank()) {
            ttsSpeaker.speak(currentNarration)
        }
    }

    override fun stop(reason: String) {
        cancelInternalJobs()
        somCoordinator.stopSession()
        activeScript = null
        currentStepIndex = 0
        currentNarration = ""
        leftTargetSinceMs = null
        isDeviated = false
        stepSomAttempted.clear()
        overlayController.hideHighlight()
        overlayController.hideNarrationBar()
        ttsSpeaker.stop()
        _state.value = GuideState.Idle
    }

    override fun onAccessibilityEvent(
        event: AccessibilitySnapshotEvent,
        rawEvent: AccessibilityEvent,
        rootNode: AccessibilityNodeInfo?,
        service: AccessibilityService,
    ) {
        if (activeScript == null && !somCoordinator.isRunning) return
        val snapshot = AccessibilityNodeExtractor.extract(event, rootNode, service)
        onScreenSnapshot(snapshot)
    }

    override fun onSensitivePageEntered(
        reason: SensitiveReason,
        packageName: String?,
        className: String?,
    ) {
        if (activeScript != null || somCoordinator.isRunning) {
            val message = when (reason) {
                SensitiveReason.PAYMENT_PASSWORD_PAGE, SensitiveReason.BANKING_APP ->
                    PRIVACY_PAYMENT_STOP_MESSAGE
                else -> PRIVACY_GENERAL_STOP_MESSAGE
            }
            stopForPrivacy(message)
        } else {
            // Even when idle, ensure no guide overlays linger on sensitive pages.
            overlayController.hideHighlight()
            overlayController.hideNarrationBar()
        }
    }

    /**
     * Pure-Kotlin event entry point used both by [onAccessibilityEvent] and JVM unit tests.
     */
    fun onScreenSnapshot(snapshot: ScreenSnapshot) {
        lastSnapshot = snapshot

        if (somCoordinator.isRunning) {
            somCoordinator.onScreenSnapshot(snapshot)
            return
        }

        val script = activeScript ?: return

        // Priority 1: Sensitive page / payment password circuit breaker (Ticket 010 RED LINE)
        if (shouldStopForPrivacy(script, snapshot)) {
            stopForPrivacy(PRIVACY_PAYMENT_STOP_MESSAGE)
            return
        }

        // Priority 2: Target package deviation detection (>2s away -> show "带我回去")
        if (script.targetPackage.isNotBlank() && snapshot.packageName != script.targetPackage) {
            handlePackageDeviation(script, snapshot.timestampMs)
            return
        } else if (leftTargetSinceMs != null || isDeviated) {
            // User returned to the target app
            clearPackageDeviation()
            val step = script.steps.getOrNull(currentStepIndex)
            if (step != null) {
                renderStep(script, step, snapshot, speakNarration = false)
            }
        }

        val currentStep = script.steps.getOrNull(currentStepIndex) ?: return

        // Priority 3: Jump-ahead lookahead (跳步前瞻) & current step advance condition
        val nextIndex = resolveNextStepIndex(script, currentStepIndex, snapshot)
        if (nextIndex != currentStepIndex) {
            enterStep(script, nextIndex, snapshot)
            return
        }

        // Priority 4: Localize current step (or trigger single-step SoM fallback if all locators miss)
        if (!currentStep.isTerminal) {
            renderStep(script, currentStep, snapshot, speakNarration = false)
        }
    }

    private fun resolveNextStepIndex(
        script: TeachingScript,
        currentIndex: Int,
        snapshot: ScreenSnapshot,
    ): Int {
        val steps = script.steps
        val currentStep = steps[currentIndex]
        if (currentStep.isTerminal) return currentIndex

        // Check jump-ahead: if a later step's advance condition is ALREADY satisfied, jump past it.
        for (k in steps.lastIndex downTo currentIndex + 1) {
            val futureStep = steps[k]
            if (futureStep.advanceCondition != null &&
                AdvanceConditionEvaluator.isSatisfied(futureStep.advanceCondition, snapshot)
            ) {
                return (k + 1).coerceAtMost(steps.lastIndex)
            }
        }

        // Check if current step's advance condition is satisfied -> advance to currentIndex + 1.
        if (AdvanceConditionEvaluator.isSatisfied(currentStep.advanceCondition, snapshot)) {
            return (currentIndex + 1).coerceAtMost(steps.lastIndex)
        }

        // Jump-ahead by direct real-node locator match: if current step's real node is NOT present,
        // but a future step's real node (excluding REGION_FALLBACK) IS present, jump directly there.
        val currentRealMatch = NodeLocatorMatcher.match(
            locators = currentStep.locators,
            snapshot = snapshot,
            allowRegionFallback = false,
        )
        if (currentRealMatch == null) {
            for (k in (currentIndex + 1)..steps.lastIndex) {
                val futureStep = steps[k]
                if (futureStep.isTerminal) continue
                val futureRealMatch = NodeLocatorMatcher.match(
                    locators = futureStep.locators,
                    snapshot = snapshot,
                    allowRegionFallback = false,
                )
                if (futureRealMatch != null) {
                    return k
                }
            }
        }

        return currentIndex
    }

    private fun enterStep(
        script: TeachingScript,
        stepIndex: Int,
        snapshot: ScreenSnapshot?,
    ) {
        stepTimeoutJob?.cancel()
        singleStepSomJob?.cancel()
        terminalAutoHideJob?.cancel()

        currentStepIndex = stepIndex
        val step = script.steps[stepIndex]
        currentNarration = step.narration

        if (step.isTerminal) {
            overlayController.hideHighlight()
            showScriptNarration(
                script = script,
                narration = step.narration,
                targetRect = null,
                screenHeightPx = snapshot?.screenHeightPx ?: 0,
                showReturnToApp = false,
            )
            ttsSpeaker.speak(step.narration)
            activeScript = null
            _state.value = GuideState.Completed(step.narration)
            terminalAutoHideJob = scope.launch {
                delay(TERMINAL_BANNER_AUTO_HIDE_MS)
                if (_state.value is GuideState.Completed) {
                    overlayController.hideNarrationBar()
                }
            }
            return
        }

        _state.value = GuideState.RunningScript(
            scriptId = script.scriptId,
            stepId = step.stepId,
            narration = step.narration,
        )

        if (snapshot != null && snapshot.packageName == script.targetPackage) {
            renderStep(script, step, snapshot, speakNarration = true)
        } else {
            overlayController.hideHighlight()
            showScriptNarration(
                script = script,
                narration = step.narration,
                targetRect = null,
                screenHeightPx = snapshot?.screenHeightPx ?: 0,
                showReturnToApp = false,
            )
            ttsSpeaker.speak(step.narration)
        }

        scheduleStepTimeout(script, step)
    }

    private fun renderStep(
        script: TeachingScript,
        step: TeachingStep,
        snapshot: ScreenSnapshot,
        speakNarration: Boolean,
    ) {
        val match = NodeLocatorMatcher.match(step.locators, snapshot, allowRegionFallback = true)
        if (match != null) {
            overlayController.showHighlight(match.rect)
            showScriptNarration(
                script = script,
                narration = step.narration,
                targetRect = match.rect,
                screenHeightPx = snapshot.screenHeightPx,
                showReturnToApp = false,
            )
            if (speakNarration) {
                ttsSpeaker.speak(step.narration)
            }
        } else {
            // All accessibility locators failed (e.g. WebView / MiniProgram in hospital_register).
            // Automatically trigger one online SoM fallback pass for this step (spec §3.3.4).
            showScriptNarration(
                script = script,
                narration = step.narration,
                targetRect = null,
                screenHeightPx = snapshot.screenHeightPx,
                showReturnToApp = false,
            )
            if (speakNarration) {
                ttsSpeaker.speak(step.narration)
            }
            triggerSingleStepSomFallbackIfNeeded(script, step, snapshot)
        }
    }

    private fun triggerSingleStepSomFallbackIfNeeded(
        script: TeachingScript,
        step: TeachingStep,
        snapshot: ScreenSnapshot,
    ) {
        if (step.stepId in stepSomAttempted) return
        stepSomAttempted.add(step.stepId)

        singleStepSomJob?.cancel()
        singleStepSomJob = scope.launch {
            val outcome = somCoordinator.runSingleStep(
                taskGoal = "${script.title}：${step.narration}",
                snapshot = snapshot,
                stepIndex = step.stepId,
            )
            // Ensure script & step have not changed while SoM call was in flight
            val currentActive = activeScript ?: return@launch
            if (currentActive.scriptId != script.scriptId ||
                currentActive.steps.getOrNull(currentStepIndex)?.stepId != step.stepId
            ) {
                return@launch
            }

            when (outcome) {
                is SomStepOutcome.StoppedForPrivacy -> stopForPrivacy(outcome.message)
                is SomStepOutcome.Highlighted -> {
                    currentNarration = outcome.narration
                    if (outcome.rect != null) {
                        overlayController.showHighlight(outcome.rect)
                    }
                    showScriptNarration(
                        script = currentActive,
                        narration = outcome.narration,
                        targetRect = outcome.rect,
                        screenHeightPx = snapshot.screenHeightPx,
                        showReturnToApp = false,
                    )
                    ttsSpeaker.speak(outcome.narration)
                }

                is SomStepOutcome.Completed -> {
                    enterStep(currentActive, currentActive.steps.lastIndex, snapshot)
                }

                is SomStepOutcome.CannotHelp, is SomStepOutcome.Failed -> {
                    val hint = step.deviationHint ?: SomFallbackCoordinator.NETWORK_SLOW_MESSAGE
                    currentNarration = hint
                    showScriptNarration(
                        script = currentActive,
                        narration = hint,
                        targetRect = null,
                        screenHeightPx = snapshot.screenHeightPx,
                        showReturnToApp = false,
                    )
                    ttsSpeaker.speak(hint)
                }
            }
        }
    }

    private fun handlePackageDeviation(script: TeachingScript, eventTimestampMs: Long) {
        val now = if (eventTimestampMs > 0L) eventTimestampMs else clock()
        val firstLeft = leftTargetSinceMs
        if (firstLeft == null) {
            leftTargetSinceMs = now
            packageDeviationJob?.cancel()
            packageDeviationJob = scope.launch {
                delay(packageDeviationThresholdMs)
                val active = activeScript ?: return@launch
                if (active.scriptId == script.scriptId && leftTargetSinceMs != null && !isDeviated) {
                    enterPackageDeviationState(active)
                }
            }
        } else if (now - firstLeft >= packageDeviationThresholdMs && !isDeviated) {
            enterPackageDeviationState(script)
        }
    }

    private fun enterPackageDeviationState(script: TeachingScript) {
        isDeviated = true
        val hint = PACKAGE_DEVIATION_MESSAGE
        currentNarration = hint
        overlayController.hideHighlight()
        showScriptNarration(
            script = script,
            narration = hint,
            targetRect = null,
            screenHeightPx = lastSnapshot?.screenHeightPx ?: 0,
            showReturnToApp = true,
        )
        ttsSpeaker.speak(hint)
        _state.value = GuideState.Deviated(hint = hint, targetPackage = script.targetPackage)
    }

    private fun clearPackageDeviation() {
        leftTargetSinceMs = null
        packageDeviationJob?.cancel()
        packageDeviationJob = null
        if (isDeviated) {
            isDeviated = false
            val script = activeScript ?: return
            val step = script.steps.getOrNull(currentStepIndex) ?: return
            currentNarration = step.narration
            _state.value = GuideState.RunningScript(script.scriptId, step.stepId, step.narration)
        }
    }

    private fun scheduleStepTimeout(script: TeachingScript, step: TeachingStep) {
        stepTimeoutJob?.cancel()
        stepTimeoutJob = scope.launch {
            delay(step.timeoutMs)
            val active = activeScript ?: return@launch
            if (active.scriptId != script.scriptId) return@launch
            val stillOnSameStep = active.steps.getOrNull(currentStepIndex)?.stepId == step.stepId
            if (!stillOnSameStep || isDeviated) return@launch

            val hint = step.deviationHint?.takeIf(String::isNotBlank)
                ?: "好像停留太久了，请点返回键退回上一步再试"
            currentNarration = hint
            showScriptNarration(
                script = active,
                narration = "$hint（如点错页面，请按返回退回上一步）",
                targetRect = null,
                screenHeightPx = lastSnapshot?.screenHeightPx ?: 0,
                showReturnToApp = true,
            )
            ttsSpeaker.speak(hint)
        }
    }

    private fun shouldStopForPrivacy(script: TeachingScript, snapshot: ScreenSnapshot): Boolean {
        if (circuitBreaker.isTripped) return true

        val visibleTexts = snapshot.collectVisibleTexts()
        val guardResult = sensitivePageGuard.evaluate(
            packageName = snapshot.packageName,
            activityOrClassName = snapshot.className,
            visibleTexts = visibleTexts,
        )
        if (guardResult.isSensitive) {
            guardResult.reason?.let { reason ->
                circuitBreaker.trip(reason, guardResult.matchedRule, snapshot.packageName, snapshot.className)
            }
            return true
        }

        val clsLower = snapshot.className.lowercase()
        if (clsLower.isNotEmpty() && script.sensitiveStopPages.any { stopPage ->
                stopPage.isNotBlank() && clsLower.contains(stopPage.lowercase())
            }
        ) {
            return true
        }

        // Red-packet payment confirmation extra guard (Ticket 010)
        if (script.scriptId == TeachingScriptRepository.SCRIPT_WX_RED_PACKET) {
            val hasPaymentConfirmCue = visibleTexts.any { text ->
                PAYMENT_STOP_TEXT_KEYWORDS.any { kw -> text.contains(kw, ignoreCase = true) }
            }
            if (hasPaymentConfirmCue) return true
        }

        return false
    }

    private fun stopForPrivacy(message: String) {
        cancelInternalJobs()
        somCoordinator.stopSession()
        // Clear active script so returning from the password page NEVER auto-resumes capture/guidance (Ticket 010).
        activeScript = null
        currentStepIndex = 0
        leftTargetSinceMs = null
        isDeviated = false
        stepSomAttempted.clear()
        currentNarration = message
        overlayController.hideHighlight()
        overlayController.hideNarrationBar()
        ttsSpeaker.speak(message)
        _state.value = GuideState.StoppedForPrivacy(message)
    }

    private fun showScriptNarration(
        script: TeachingScript,
        narration: String,
        targetRect: HighlightRect?,
        screenHeightPx: Int,
        showReturnToApp: Boolean,
    ) {
        val dockAtTop = OverlayLayoutPolicy.shouldDockNarrationAtTop(targetRect, screenHeightPx)
        overlayController.showNarrationBar(
            state = GuideNarrationBarState(
                narration = narration,
                visible = true,
                dockAtTop = dockAtTop,
                showReturnToAppButton = showReturnToApp,
            ),
            onReplay = { replayCurrentNarration() },
            onExit = { stop("user_exit") },
            onCallFamily = { systemActions.dialEmergencyFamily() },
            onReturnToApp = if (showReturnToApp) {
                {
                    clearPackageDeviation()
                    systemActions.launchApp(script.targetPackage)
                }
            } else {
                null
            },
        )
    }

    private fun cancelInternalJobs() {
        stepTimeoutJob?.cancel()
        stepTimeoutJob = null
        packageDeviationJob?.cancel()
        packageDeviationJob = null
        singleStepSomJob?.cancel()
        singleStepSomJob = null
        terminalAutoHideJob?.cancel()
        terminalAutoHideJob = null
    }

    companion object {
        const val PACKAGE_DEVIATION_THRESHOLD_MS: Long = 2_000L
        const val TERMINAL_BANNER_AUTO_HIDE_MS: Long = 4_000L

        const val PRIVACY_PAYMENT_STOP_MESSAGE =
            "接下来请输入密码，注意核对金额，助手已退出保护您的隐私"
        const val PRIVACY_GENERAL_STOP_MESSAGE =
            "涉及隐私安全页面，助手已自动退出保护您的隐私"
        const val PACKAGE_DEVIATION_MESSAGE =
            "您离开当前软件了，点下面“带我回去”继续操作"

        private val PAYMENT_STOP_TEXT_KEYWORDS = listOf(
            "请输入支付密码",
            "输入支付密码",
            "确认支付密码",
            "安全键盘",
            "指纹支付",
            "面容支付",
            "确认支付",
        )
    }
}
