package com.elderly.assistant.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Independent interactive overlay bar displaying >=22sp narration text and large elder-friendly
 * action buttons: [重听], [退出教学], [找儿女帮忙], plus conditional [带我回去] when deviated.
 */
class NarrationBarOverlayView(context: Context) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private var lastClickTimeMs: Long = 0L

    private val cardContainer: LinearLayout
    private val narrationTextView: TextView
    private val returnToAppButton: Button
    private val replayButton: Button
    private val exitButton: Button
    private val callFamilyButton: Button

    private var onReplayCallback: (() -> Unit)? = null
    private var onExitCallback: (() -> Unit)? = null
    private var onCallFamilyCallback: (() -> Unit)? = null
    private var onReturnToAppCallback: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        val outerPad = dp(12)
        setPadding(outerPad, dp(10), outerPad, dp(14))
        setBackgroundColor(Color.TRANSPARENT)

        cardContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            val innerPad = dp(14)
            setPadding(innerPad, innerPad, innerPad, innerPad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#FFFDF7"))
                setStroke(dp(3), OverlayLayoutPolicy.GUIDE_ORANGE_COLOR)
            }
            elevation = dp(8).toFloat()
        }

        narrationTextView = TextView(context).apply {
            setTextColor(Color.parseColor("#1A1A1A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.DEFAULT_BOLD
            setLineSpacing(0f, 1.2f)
            gravity = Gravity.START
        }

        returnToAppButton = createActionButton(
            text = "带我回去",
            bgColor = OverlayLayoutPolicy.GUIDE_ORANGE_COLOR,
            textColor = Color.WHITE,
            textSizeSp = 22f,
        ).apply {
            visibility = View.GONE
            setOnClickListener { runDebounced { onReturnToAppCallback?.invoke() } }
        }

        val buttonRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        replayButton = createActionButton(
            text = "重听",
            bgColor = Color.parseColor("#FFF3E0"),
            textColor = Color.parseColor("#E65100"),
            strokeColor = OverlayLayoutPolicy.GUIDE_ORANGE_COLOR,
        ).apply {
            setOnClickListener { runDebounced { onReplayCallback?.invoke() } }
        }

        exitButton = createActionButton(
            text = "退出教学",
            bgColor = Color.parseColor("#ECEFF1"),
            textColor = Color.parseColor("#263238"),
            strokeColor = Color.parseColor("#90A4AE"),
        ).apply {
            setOnClickListener { runDebounced { onExitCallback?.invoke() } }
        }

        callFamilyButton = createActionButton(
            text = "找儿女帮忙",
            bgColor = OverlayLayoutPolicy.FRAUD_RED_COLOR,
            textColor = Color.WHITE,
        ).apply {
            setOnClickListener { runDebounced { onCallFamilyCallback?.invoke() } }
        }

        buttonRow.addView(replayButton, rowButtonParams(marginEndDp = ACTION_BUTTON_SPACING_DP))
        buttonRow.addView(exitButton, rowButtonParams(marginEndDp = ACTION_BUTTON_SPACING_DP))
        buttonRow.addView(callFamilyButton, rowButtonParams(marginEndDp = 0))

        cardContainer.addView(
            narrationTextView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            },
        )
        cardContainer.addView(
            returnToAppButton,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            },
        )
        cardContainer.addView(
            buttonRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )

        addView(
            cardContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
    }

    fun bind(
        state: GuideNarrationBarState,
        onReplay: () -> Unit,
        onExit: () -> Unit,
        onCallFamily: () -> Unit,
        onReturnToApp: (() -> Unit)?,
    ) {
        narrationTextView.text = state.narration
        onReplayCallback = onReplay
        onExitCallback = onExit
        onCallFamilyCallback = onCallFamily
        onReturnToAppCallback = onReturnToApp
        returnToAppButton.visibility =
            if (state.showReturnToAppButton && onReturnToApp != null) View.VISIBLE else View.GONE
        visibility = if (state.visible) View.VISIBLE else View.GONE
    }

    private fun createActionButton(
        text: String,
        bgColor: Int,
        textColor: Int,
        strokeColor: Int? = null,
        textSizeSp: Float = 20f,
    ): Button {
        return Button(context).apply {
            this.text = text
            isAllCaps = false
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            typeface = Typeface.DEFAULT_BOLD
            minHeight = dp(ACTION_BUTTON_MIN_HEIGHT_DP)
            minimumHeight = dp(ACTION_BUTTON_MIN_HEIGHT_DP)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(bgColor)
                if (strokeColor != null) {
                    setStroke(dp(2), strokeColor)
                }
            }
        }
    }

    private fun rowButtonParams(marginEndDp: Int): LayoutParams {
        return LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(marginEndDp)
        }
    }

    private fun runDebounced(action: () -> Unit) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastClickTimeMs < OverlayLayoutPolicy.CLICK_DEBOUNCE_MS) return
        lastClickTimeMs = now
        action()
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        const val ACTION_BUTTON_MIN_HEIGHT_DP: Int = 64
        const val ACTION_BUTTON_SPACING_DP: Int = 12
    }
}
