package com.elderly.assistant.overlay

import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager

/**
 * Pure policy & WindowManager layout specification for [AccessibilityOverlayController].
 * Extracted so critical red-line flags and bottom-25% avoidance rules are deterministically unit-tested.
 */
object OverlayLayoutPolicy {
    const val GUIDE_ORANGE_COLOR: Int = 0xFFFF6D00.toInt()
    const val GUIDE_YELLOW_COLOR: Int = 0xFFFFD600.toInt()
    const val FRAUD_RED_COLOR: Int = 0xFFD32F2F.toInt()
    const val BOTTOM_AVOIDANCE_THRESHOLD_RATIO: Float = 0.75f
    const val HIGHLIGHT_STROKE_DP: Float = 4f
    const val NARRATION_MIN_TEXT_SP: Float = 22f
    const val CLICK_DEBOUNCE_MS: Long = 600L

    /**
     * Required flags for click-through fullscreen highlight overlay (spec §3.3.6 & review §2.2).
     */
    const val HIGHLIGHT_WINDOW_FLAGS: Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

    /**
     * Independent interactive narration bar: does not steal focus/IME, receives taps only within its own bounds.
     */
    const val NARRATION_WINDOW_FLAGS: Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL

    /**
     * Fullscreen blocking fraud warning overlay: intentionally intercepts all touches so underlying
     * scam transfer links cannot be tapped accidentally.
     */
    const val FRAUD_WARNING_WINDOW_FLAGS: Int =
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

    /**
     * Returns true when the narration bar must shift to the top of the screen to avoid covering
     * a target control located in the bottom 25% of the screen (spec §3.3.6).
     */
    fun shouldDockNarrationAtTop(
        targetRect: HighlightRect?,
        screenHeightPx: Int,
        explicitDockAtTop: Boolean = false,
    ): Boolean {
        if (explicitDockAtTop) return true
        if (targetRect == null || screenHeightPx <= 0) return false
        val bottomZoneStartY = (screenHeightPx * BOTTOM_AVOIDANCE_THRESHOLD_RATIO).toInt()
        return targetRect.bottom >= bottomZoneStartY
    }

    /**
     * Checks whether two screen rectangles overlap (used to verify non-overlapping control bar & target).
     */
    fun rectsOverlap(a: HighlightRect, b: HighlightRect): Boolean {
        return a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top
    }

    fun createHighlightLayoutParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            HIGHLIGHT_WINDOW_FLAGS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
    }

    fun createNarrationLayoutParams(dockAtTop: Boolean): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            NARRATION_WINDOW_FLAGS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = if (dockAtTop) {
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            } else {
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }
        }
    }

    fun createFraudWarningLayoutParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            FRAUD_WARNING_WINDOW_FLAGS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
    }
}
