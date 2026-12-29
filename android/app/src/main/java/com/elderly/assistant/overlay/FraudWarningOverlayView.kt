package com.elderly.assistant.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Fullscreen blocking high-contrast fraud warning overlay (spec §3.5 & review §1.2).
 * Uses high-saturation alert red (#D32F2F) + thick border and blocks all touches to underlying
 * screens until the elder taps [一键呼叫儿女] or [我知道了，返回桌面].
 */
class FraudWarningOverlayView(context: Context) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private var lastClickTimeMs: Long = 0L

    private val titleView: TextView
    private val metaView: TextView
    private val categoryView: TextView
    private val reasonView: TextView
    private val callFamilyButton: Button
    private val dismissToHomeButton: Button

    private var onDismissToHomeCallback: (() -> Unit)? = null
    private var onCallFamilyCallback: (() -> Unit)? = null

    init {
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(Color.argb(242, 183, 28, 28))

        val outerMargin = dp(18)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(20)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.WHITE)
                setStroke(dp(6), OverlayLayoutPolicy.FRAUD_RED_COLOR)
            }
            elevation = dp(12).toFloat()
        }

        val banner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(OverlayLayoutPolicy.FRAUD_RED_COLOR)
            }
        }

        titleView = TextView(context).apply {
            text = "高危防诈提醒"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        metaView = TextView(context).apply {
            setTextColor(Color.parseColor("#FFEBEE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        banner.addView(titleView)
        banner.addView(
            metaView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) },
        )

        categoryView = TextView(context).apply {
            setTextColor(OverlayLayoutPolicy.FRAUD_RED_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.START
        }

        reasonView = TextView(context).apply {
            setTextColor(Color.parseColor("#1A1A1A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.DEFAULT_BOLD
            setLineSpacing(0f, 1.25f)
            gravity = Gravity.START
        }

        callFamilyButton = Button(context).apply {
            text = "一键呼叫儿女"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.DEFAULT_BOLD
            minHeight = dp(68)
            minimumHeight = dp(68)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(OverlayLayoutPolicy.FRAUD_RED_COLOR)
            }
            setOnClickListener { runDebounced { onCallFamilyCallback?.invoke() } }
        }

        dismissToHomeButton = Button(context).apply {
            text = "我知道了，返回桌面"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.DEFAULT_BOLD
            minHeight = dp(68)
            minimumHeight = dp(68)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#263238"))
            }
            setOnClickListener { runDebounced { onDismissToHomeCallback?.invoke() } }
        }

        card.addView(
            banner,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(16) },
        )
        card.addView(
            categoryView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) },
        )
        card.addView(
            reasonView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(24) },
        )
        card.addView(
            callFamilyButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(14) },
        )
        card.addView(
            dismissToHomeButton,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        val scrollContainer = ScrollView(context).apply {
            isFillViewport = true
        }
        val centerWrapper = FrameLayout(context).apply {
            setPadding(outerMargin, dp(36), outerMargin, dp(36))
            addView(
                card,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
            )
        }
        scrollContainer.addView(
            centerWrapper,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        addView(scrollContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun bind(
        payload: FraudAlertOverlayPayload,
        onDismissToHome: () -> Unit,
        onCallFamily: () -> Unit,
    ) {
        val riskLabel = when (payload.riskLevel.uppercase()) {
            "HIGH" -> "高危诈骗风险 · 切勿转账"
            "MEDIUM" -> "疑似诈骗风险 · 请先核实"
            else -> "安全风险提醒"
        }
        titleView.text = riskLabel
        val channelLabel = when (payload.channel.uppercase()) {
            "SMS" -> "短信监测"
            "CALL" -> "来电监测"
            "SCREEN" -> "屏幕监测"
            else -> payload.channel
        }
        val sourceText = payload.sourceApp.ifBlank { "未知来源" }
        metaView.text = "$channelLabel · $sourceText"
        categoryView.text = "风险类型：${payload.category.ifBlank { "疑似诈骗" }}"
        reasonView.text = payload.reasonForElder.ifBlank {
            "检测到高度疑似诈骗内容，请不要点击链接、不要透露验证码、不要转账，建议立即联系儿女核实。"
        }
        callFamilyButton.text = if (!payload.emergencyPhone.isNullOrBlank()) {
            "一键呼叫儿女 (${payload.emergencyPhone})"
        } else {
            "一键呼叫儿女"
        }
        onDismissToHomeCallback = onDismissToHome
        onCallFamilyCallback = onCallFamily
    }

    private fun runDebounced(action: () -> Unit) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastClickTimeMs < OverlayLayoutPolicy.CLICK_DEBOUNCE_MS) return
        lastClickTimeMs = now
        action()
    }

    private fun dp(value: Int): Int = (value * density).toInt()
}
