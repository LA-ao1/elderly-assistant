package com.elderly.assistant.overlay

/**
 * Contracts for TYPE_ACCESSIBILITY_OVERLAY layer (spec §3.3.6 & review §2.2).
 *
 * Red lines for Phase 2 implementation:
 * - Highlight overlay MUST use TYPE_ACCESSIBILITY_OVERLAY with
 *   FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN so taps pass through.
 * - Narration control bar MUST dock at bottom and shift to top when the target rect lies
 *   in the bottom 25% of the screen.
 * - Fraud alert overlay MUST be high-contrast blocking (#D32F2F) requiring explicit action.
 */
data class HighlightRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

data class GuideNarrationBarState(
    val narration: String,
    val visible: Boolean = true,
    val dockAtTop: Boolean = false,
    val showReturnToAppButton: Boolean = false,
)

data class FraudAlertOverlayPayload(
    val channel: String,
    val sourceApp: String,
    val riskLevel: String,
    val category: String,
    val reasonForElder: String,
    val emergencyPhone: String? = null,
)

interface OverlayController {
    fun showHighlight(rect: HighlightRect, label: String? = null)
    fun hideHighlight()
    fun showNarrationBar(
        state: GuideNarrationBarState,
        onReplay: () -> Unit,
        onExit: () -> Unit,
        onCallFamily: () -> Unit,
        onReturnToApp: (() -> Unit)? = null,
    )
    fun hideNarrationBar()
    fun showFraudWarning(
        payload: FraudAlertOverlayPayload,
        onDismissToHome: () -> Unit,
        onCallFamily: () -> Unit,
    )
    fun hideFraudWarning()
    fun hideAll()
}
