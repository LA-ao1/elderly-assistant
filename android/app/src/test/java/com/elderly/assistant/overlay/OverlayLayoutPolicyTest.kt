package com.elderly.assistant.overlay

import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayLayoutPolicyTest {

    @Test
    fun highlightOverlayFlagsEnforceClickThroughRedLine() {
        val flags = OverlayLayoutPolicy.HIGHLIGHT_WINDOW_FLAGS
        assertTrue(
            "Highlight overlay MUST set FLAG_NOT_FOCUSABLE",
            (flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0,
        )
        assertTrue(
            "Highlight overlay MUST set FLAG_NOT_TOUCHABLE for 100% click-through",
            (flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0,
        )
        assertTrue(
            "Highlight overlay MUST set FLAG_LAYOUT_IN_SCREEN",
            (flags and WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN) != 0,
        )
    }

    @Test
    fun narrationBarIsInteractiveAndFraudWarningIsBlocking() {
        val narrationFlags = OverlayLayoutPolicy.NARRATION_WINDOW_FLAGS
        assertTrue((narrationFlags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertEquals(0, narrationFlags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)

        val fraudFlags = OverlayLayoutPolicy.FRAUD_WARNING_WINDOW_FLAGS
        assertEquals(0, fraudFlags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        assertEquals(0, fraudFlags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    @Test
    fun narrationBarShiftsToTopWhenTargetInBottom25Percent() {
        val screenHeight = 2400

        // Target near top-right (e.g. WeChat '+' button) -> stay docked at bottom
        val topTarget = HighlightRect(left = 920, top = 80, right = 1060, bottom = 220)
        assertFalse(OverlayLayoutPolicy.shouldDockNarrationAtTop(topTarget, screenHeight))

        // Target in middle -> stay docked at bottom
        val midTarget = HighlightRect(left = 200, top = 1000, right = 880, bottom = 1200)
        assertFalse(OverlayLayoutPolicy.shouldDockNarrationAtTop(midTarget, screenHeight))

        // Target inside bottom 25% (y >= 1800) -> MUST auto-shift to top
        val bottomTarget = HighlightRect(left = 930, top = 2160, right = 1068, bottom = 2360)
        assertTrue(OverlayLayoutPolicy.shouldDockNarrationAtTop(bottomTarget, screenHeight))

        // Target crossing the 75% boundary -> MUST auto-shift to top
        val boundaryTarget = HighlightRect(left = 100, top = 1700, right = 900, bottom = 1800)
        assertTrue(OverlayLayoutPolicy.shouldDockNarrationAtTop(boundaryTarget, screenHeight))

        // Explicit override -> top
        assertTrue(
            OverlayLayoutPolicy.shouldDockNarrationAtTop(
                targetRect = topTarget,
                screenHeightPx = screenHeight,
                explicitDockAtTop = true,
            ),
        )
    }

    @Test
    fun topDockedBarDoesNotOverlapBottomTargetAndVisualTokensMatchSpec() {
        val topBarRect = HighlightRect(left = 0, top = 0, right = 1080, bottom = 360)
        val bottomTarget = HighlightRect(left = 930, top = 2160, right = 1068, bottom = 2360)
        assertFalse(OverlayLayoutPolicy.rectsOverlap(topBarRect, bottomTarget))

        val overlapping = HighlightRect(left = 100, top = 300, right = 400, bottom = 500)
        assertTrue(OverlayLayoutPolicy.rectsOverlap(topBarRect, overlapping))

        assertEquals(0xFFFF6D00.toInt(), OverlayLayoutPolicy.GUIDE_ORANGE_COLOR)
        assertEquals(0xFFFFD600.toInt(), OverlayLayoutPolicy.GUIDE_YELLOW_COLOR)
        assertEquals(0xFFD32F2F.toInt(), OverlayLayoutPolicy.FRAUD_RED_COLOR)
        assertEquals(4f, OverlayLayoutPolicy.HIGHLIGHT_STROKE_DP)
        assertTrue(OverlayLayoutPolicy.NARRATION_MIN_TEXT_SP >= 22f)
        assertEquals(64, NarrationBarOverlayView.ACTION_BUTTON_MIN_HEIGHT_DP)
        assertEquals(12, NarrationBarOverlayView.ACTION_BUTTON_SPACING_DP)
    }
}
