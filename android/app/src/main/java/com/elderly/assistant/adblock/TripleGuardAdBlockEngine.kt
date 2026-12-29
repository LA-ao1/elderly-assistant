package com.elderly.assistant.adblock

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.elderly.assistant.accessibility.AccessibilityController
import com.elderly.assistant.accessibility.AccessibilityEventBus
import com.elderly.assistant.accessibility.AccessibilityEventListener
import com.elderly.assistant.accessibility.AccessibilityNodeExtractor
import com.elderly.assistant.accessibility.AccessibilitySnapshotEvent
import com.elderly.assistant.accessibility.ScreenSnapshot
import com.elderly.assistant.accessibility.UiNodeSnapshot
import com.elderly.assistant.core.privacy.PrivacyCircuitBreaker
import com.elderly.assistant.core.privacy.SensitivePageGuard
import com.elderly.assistant.core.privacy.SensitiveReason
import com.elderly.assistant.core.storage.SessionStore
import com.elderly.assistant.guide.GuideEngine
import com.elderly.assistant.guide.GuideState
import com.elderly.assistant.overlay.HighlightRect
import com.elderly.assistant.overlay.OverlayController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

enum class AdDispositionAction {
    AUTO_CLICKED,
    HIGHLIGHTED_ONLY,
    BLOCKED_BY_PRIVACY,
    BLOCKED_BY_WHITELIST,
    BLOCKED_BY_WINDOW_GUARD,
    BLOCKED_BY_COOLDOWN,
    IGNORED,
}

data class AdDispositionResult(
    val action: AdDispositionAction,
    val confidence: AdConfidence = AdConfidence.LOW_IGNORE,
    val targetRect: HighlightRect? = null,
    val usedGestureFallback: Boolean = false,
)

/**
 * Pure classification & triple-guard policy for [TripleGuardAdBlockEngine] (spec §3.4 & Ticket 014).
 */
object AdBlockPolicy {

    const val SPLASH_WINDOW_MS: Long = 6_000L
    const val COOLDOWN_MS: Long = 3_000L
    const val MEDIUM_HIGHLIGHT_DURATION_MS: Long = 4_000L
    const val MAX_HIGH_CONFIDENCE_AREA_RATIO: Double = 0.06

    const val AUTO_SKIP_TOAST_MESSAGE = "已帮您跳过广告"
    const val MEDIUM_HIGHLIGHT_LABEL = "这里像广告关闭按钮，点这里关掉"

    val HIGH_CONFIDENCE_SKIP_REGEX = Regex(
        pattern = """^(?:(?:跳过|关闭广告|跳过广告)(?:\s*\d+\s*[sS秒]?)?|\d+\s*[sS秒]\s*跳过)$""",
    )

    private val MEDIUM_CLOSE_SYMBOLS = setOf("x", "×", "✕", "✖", "关闭")

    private val AD_SDK_CLASS_KEYWORDS = listOf(
        "adactivity",
        "splash",
        "interstitial",
        "reward",
        "addialog",
        "popupad",
        "ttfullscreen",
        "ttreward",
        "gdt",
        "ksad",
        "csj",
        "nativead",
        "bannerad",
        "openad",
    )

    private val GENERIC_DIALOG_AD_TEXT_CUES = listOf(
        "广告",
        "跳过广告",
        "关闭广告",
        "赞助",
        "推广",
    )

    val DEFAULT_WHITELIST_PACKAGES: Set<String> = setOf(
        "com.elderly.assistant",
        "android",
        "com.android.settings",
        "com.android.systemui",
        "com.android.launcher",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        "com.miui.home",
        "com.huawei.android.launcher",
        "com.hihonor.android.launcher",
        "com.oppo.launcher",
        "com.coloros.launcher",
        "com.bbk.launcher2",
        "com.sec.android.app.launcher",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.android.incallui",
        "com.android.server.telecom",
        "com.android.contacts",
        "com.android.mms",
        "com.google.android.apps.messaging",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.eg.android.AlipayGphone",
    )

    private val WHITELIST_PACKAGE_KEYWORDS = listOf(
        "launcher",
        "trebuchet",
        "dialer",
        "incallui",
        "telecom",
    )

    fun isWhitelistedPackage(
        packageName: String,
        extraWhitelist: Set<String> = emptySet(),
    ): Boolean {
        val normalized = packageName.trim().lowercase()
        if (normalized.isEmpty()) return true
        if (normalized in DEFAULT_WHITELIST_PACKAGES.mapTo(HashSet()) { it.lowercase() }) return true
        if (extraWhitelist.any { it.equals(normalized, ignoreCase = true) }) return true
        return WHITELIST_PACKAGE_KEYWORDS.any { normalized.contains(it) }
    }

    fun isAdSdkClass(className: String): Boolean {
        val lower = className.trim().lowercase()
        if (lower.isEmpty()) return false
        return AD_SDK_CLASS_KEYWORDS.any { lower.contains(it) }
    }

    fun isAdDialogWindow(className: String, visibleTexts: List<String>): Boolean {
        val lower = className.trim().lowercase()
        if (lower.isEmpty()) return false
        if (isAdSdkClass(lower)) return true
        if (lower.contains("dialog")) {
            return visibleTexts.any { text ->
                GENERIC_DIALOG_AD_TEXT_CUES.any { cue -> text.contains(cue, ignoreCase = true) }
            }
        }
        return false
    }

    /**
     * Checks whether a node's center lies in one of the four corner hot-zones (excluding center dialogs).
     */
    fun isInCornerZone(node: UiNodeSnapshot, screenWidthPx: Int, screenHeightPx: Int): Boolean {
        if (screenWidthPx <= 0 || screenHeightPx <= 0) return false
        val cxRatio = node.centerX / screenWidthPx.toFloat()
        val cyRatio = node.centerY / screenHeightPx.toFloat()
        val isLeftOrRight = cxRatio <= 0.35f || cxRatio >= 0.65f
        val isTopOrBottom = cyRatio <= 0.25f || cyRatio >= 0.75f
        return isLeftOrRight && isTopOrBottom
    }

    fun areaRatio(node: UiNodeSnapshot, screenArea: Long): Double {
        if (screenArea <= 0L || node.area <= 0L) return 1.0
        return node.area.toDouble() / screenArea.toDouble()
    }

    /**
     * Classifies a candidate UI node inside a validated ad window context into
     * [AdConfidence.HIGH_AUTO_CLICK], [AdConfidence.MEDIUM_HIGHLIGHT_ONLY], or [AdConfidence.LOW_IGNORE].
     */
    fun classifyNode(
        node: UiNodeSnapshot,
        snapshot: ScreenSnapshot,
        isAdSdkWindow: Boolean,
    ): AdConfidence {
        if (!node.isVisibleToUser || !node.isEnabled || node.area <= 0L) {
            return AdConfidence.LOW_IGNORE
        }

        val candidates = listOf(node.text.trim(), node.contentDescription.trim())
            .filter(String::isNotEmpty)
        if (candidates.isEmpty()) return AdConfidence.LOW_IGNORE

        val ratio = areaRatio(node, snapshot.screenArea)
        val inCorner = isInCornerZone(node, snapshot.screenWidthPx, snapshot.screenHeightPx)

        val matchesHighRegex = candidates.any { HIGH_CONFIDENCE_SKIP_REGEX.matches(it) }
        if (matchesHighRegex) {
            return if (ratio <= MAX_HIGH_CONFIDENCE_AREA_RATIO && inCorner) {
                AdConfidence.HIGH_AUTO_CLICK
            } else {
                // Oversized or atypical position -> NEVER auto-click, downgrade to highlight!
                AdConfidence.MEDIUM_HIGHLIGHT_ONLY
            }
        }

        val matchesMediumSymbol = candidates.any { it.lowercase() in MEDIUM_CLOSE_SYMBOLS }
        if (matchesMediumSymbol && ratio <= 0.10) {
            return AdConfidence.MEDIUM_HIGHLIGHT_ONLY
        }

        // Suspected close button inside explicit Ad SDK container
        if (isAdSdkWindow && ratio <= 0.08 && inCorner &&
            candidates.any { it.contains("关") || it.contains("close", ignoreCase = true) }
        ) {
            return AdConfidence.MEDIUM_HIGHLIGHT_ONLY
        }

        return AdConfidence.LOW_IGNORE
    }
}

/**
 * Triple-guard ad handling engine (spec §3.4 & Ticket 014):
 * 1. Guard 1: Package whitelist exclusion + SensitivePageGuard / PrivacyCircuitBreaker zero-action
 * 2. Guard 2: Splash window (0..6s after app enters foreground) OR Ad SDK / Ad Dialog class feature
 * 3. Guard 3: Per `(packageName, windowHash)` 3-second cooldown preventing repeat auto-clicks
 *
 * Actions:
 * - HIGH confidence: `ACTION_CLICK` first, fallback `dispatchGesture`, light hint + increment `sessionStore`
 * - MEDIUM confidence: NEVER auto-click; show highlight overlay for 4s guiding elder to tap
 * - LOW confidence: ignore completely
 */
class TripleGuardAdBlockEngine(
    private val overlayController: OverlayController,
    private val sensitivePageGuard: SensitivePageGuard,
    private val circuitBreaker: PrivacyCircuitBreaker,
    private val sessionStore: SessionStore,
    private val accessibilityControllerProvider: () -> AccessibilityController?,
    private val guideEngineProvider: () -> GuideEngine? = { null },
    private val scope: CoroutineScope,
    private val onLightToast: (String) -> Unit = {},
    private val extraWhitelistPackages: Set<String> = emptySet(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) : AdBlockEngine, AccessibilityEventListener {

    private data class CooldownKey(
        val packageName: String,
        val windowHash: Int,
    )

    @Volatile
    private var currentForegroundPackage: String = ""

    @Volatile
    private var foregroundEnteredAtMs: Long = 0L

    private val cooldownTimestamps = ConcurrentHashMap<CooldownKey, Long>()
    private var mediumHighlightAutoHideJob: Job? = null

    override fun onForegroundAppChanged(packageName: String, timestampMs: Long) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return
        if (pkg != currentForegroundPackage) {
            currentForegroundPackage = pkg
            foregroundEnteredAtMs = timestampMs
            cancelMediumHighlight()
        }
    }

    override fun resetCooldowns() {
        cooldownTimestamps.clear()
        cancelMediumHighlight()
    }

    override fun onAccessibilityEvent(
        event: AccessibilitySnapshotEvent,
        rawEvent: AccessibilityEvent,
        rootNode: AccessibilityNodeInfo?,
        service: AccessibilityService,
    ) {
        if (!circuitBreaker.canAutoClick()) return
        if (event.packageName.isNotBlank() && event.packageName != currentForegroundPackage) {
            onForegroundAppChanged(event.packageName, event.timestampMs)
        }
        val snapshot = AccessibilityNodeExtractor.extract(event, rootNode, service)
        processSnapshot(snapshot)
    }

    override fun onSensitivePageEntered(
        reason: SensitiveReason,
        packageName: String?,
        className: String?,
    ) {
        cancelMediumHighlight()
    }

    /**
     * Pure-Kotlin evaluation & disposition entry point used by [onAccessibilityEvent] and unit tests.
     */
    fun processSnapshot(snapshot: ScreenSnapshot): AdDispositionResult {
        val now = if (snapshot.timestampMs > 0L) snapshot.timestampMs else clock()

        if (snapshot.packageName.isNotBlank() && snapshot.packageName != currentForegroundPackage) {
            onForegroundAppChanged(snapshot.packageName, now)
        }

        // Privacy circuit breaker red line: complete halt on sensitive pages
        val visibleTexts = snapshot.collectVisibleTexts()
        if (!circuitBreaker.canAutoClick() ||
            sensitivePageGuard.evaluate(snapshot.packageName, snapshot.className, visibleTexts).isSensitive
        ) {
            cancelMediumHighlight()
            return AdDispositionResult(AdDispositionAction.BLOCKED_BY_PRIVACY)
        }

        // Guard 1: Package whitelist exclusion
        if (AdBlockPolicy.isWhitelistedPackage(snapshot.packageName, extraWhitelistPackages)) {
            return AdDispositionResult(AdDispositionAction.BLOCKED_BY_WHITELIST)
        }

        // Guard 2: Splash 0..6s window OR Ad SDK / Ad Dialog class feature
        val elapsedSinceForeground = now - foregroundEnteredAtMs
        val inSplashWindow = currentForegroundPackage == snapshot.packageName &&
            elapsedSinceForeground in 0L..AdBlockPolicy.SPLASH_WINDOW_MS
        val isAdSdkClass = AdBlockPolicy.isAdSdkClass(snapshot.className)
        val isAdWindow = isAdSdkClass || AdBlockPolicy.isAdDialogWindow(snapshot.className, visibleTexts)
        if (!inSplashWindow && !isAdWindow) {
            return AdDispositionResult(AdDispositionAction.BLOCKED_BY_WINDOW_GUARD)
        }

        // Classify all nodes; prioritize HIGH over MEDIUM
        var highCandidate: UiNodeSnapshot? = null
        var mediumCandidate: UiNodeSnapshot? = null
        for (node in snapshot.nodes) {
            when (AdBlockPolicy.classifyNode(node, snapshot, isAdSdkWindow = isAdSdkClass)) {
                AdConfidence.HIGH_AUTO_CLICK -> {
                    if (highCandidate == null) highCandidate = node
                }
                AdConfidence.MEDIUM_HIGHLIGHT_ONLY -> {
                    if (mediumCandidate == null) mediumCandidate = node
                }
                AdConfidence.LOW_IGNORE -> Unit
            }
        }

        if (highCandidate != null) {
            // Guard 3: 3-second cooldown per (packageName, windowHash)
            val key = CooldownKey(snapshot.packageName, snapshot.windowHash)
            val lastClickAt = cooldownTimestamps[key]
            if (lastClickAt != null && (now - lastClickAt) < AdBlockPolicy.COOLDOWN_MS) {
                return AdDispositionResult(
                    action = AdDispositionAction.BLOCKED_BY_COOLDOWN,
                    confidence = AdConfidence.HIGH_AUTO_CLICK,
                    targetRect = highCandidate.bounds,
                )
            }

            if (!circuitBreaker.canAutoClick()) {
                return AdDispositionResult(AdDispositionAction.BLOCKED_BY_PRIVACY)
            }

            var usedGesture = false
            val clickedByAction = if (highCandidate.isClickable) {
                highCandidate.clickAction?.invoke() == true
            } else {
                false
            }

            val succeeded = if (clickedByAction) {
                true
            } else {
                val controller = accessibilityControllerProvider()
                if (controller != null && highCandidate.width > 0 && highCandidate.height > 0) {
                    usedGesture = true
                    controller.performClickAtIfAllowed(highCandidate.centerX, highCandidate.centerY, null)
                    true
                } else {
                    false
                }
            }

            if (succeeded) {
                cooldownTimestamps[key] = now
                sessionStore.incrementAdsBlocked(1)
                onLightToast(AdBlockPolicy.AUTO_SKIP_TOAST_MESSAGE)
                return AdDispositionResult(
                    action = AdDispositionAction.AUTO_CLICKED,
                    confidence = AdConfidence.HIGH_AUTO_CLICK,
                    targetRect = highCandidate.bounds,
                    usedGestureFallback = usedGesture,
                )
            }
        }

        if (mediumCandidate != null) {
            // Never clobber an active teaching session's highlight overlay.
            val guideState = guideEngineProvider()?.state?.value
            val guideIsActive = guideState is GuideState.RunningScript || guideState is GuideState.RunningFallback
            if (!guideIsActive) {
                showMediumConfidenceHighlight(mediumCandidate.bounds)
            }
            return AdDispositionResult(
                action = AdDispositionAction.HIGHLIGHTED_ONLY,
                confidence = AdConfidence.MEDIUM_HIGHLIGHT_ONLY,
                targetRect = mediumCandidate.bounds,
            )
        }

        return AdDispositionResult(AdDispositionAction.IGNORED)
    }

    private fun showMediumConfidenceHighlight(rect: HighlightRect) {
        mediumHighlightAutoHideJob?.cancel()
        overlayController.showHighlight(rect, label = AdBlockPolicy.MEDIUM_HIGHLIGHT_LABEL)
        mediumHighlightAutoHideJob = scope.launch {
            delay(AdBlockPolicy.MEDIUM_HIGHLIGHT_DURATION_MS)
            overlayController.hideHighlight()
        }
    }

    private fun cancelMediumHighlight() {
        mediumHighlightAutoHideJob?.cancel()
        mediumHighlightAutoHideJob = null
    }
}
