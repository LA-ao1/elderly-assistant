package com.elderly.assistant.overlay

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import kotlin.math.max
import kotlin.math.min

/**
 * Fullscreen click-through native View rendering:
 * - Subtle surrounding dim spotlight (keeps target area clear & untouched)
 * - 4dp bright orange/yellow (#FF6D00 / #FFD600) pulsing breathing frame
 * - Directional pointing arrow aimed at the highlighted control
 * - Optional elder-friendly large label pill (e.g., for ad-block medium confidence hint)
 */
class HighlightOverlayView(context: Context) : View(context) {

    private var targetRect: HighlightRect? = null
    private var labelText: String? = null
    private var pulseFraction: Float = 0f

    private val density = resources.displayMetrics.density
    private val baseStrokePx = OverlayLayoutPolicy.HIGHLIGHT_STROKE_DP * density
    private val cornerRadiusPx = 12f * density
    private val paddingPx = 4f * density
    private val arrowSizePx = 18f * density
    private val argbEvaluator = ArgbEvaluator()

    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(72, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = OverlayLayoutPolicy.GUIDE_ORANGE_COLOR
        style = Paint.Style.STROKE
        strokeWidth = baseStrokePx
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = OverlayLayoutPolicy.GUIDE_YELLOW_COLOR
        style = Paint.Style.STROKE
        strokeWidth = baseStrokePx * 1.8f
        alpha = 110
    }

    private val arrowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = OverlayLayoutPolicy.GUIDE_ORANGE_COLOR
        style = Paint.Style.FILL
    }

    private val arrowStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = OverlayLayoutPolicy.GUIDE_YELLOW_COLOR
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = OverlayLayoutPolicy.GUIDE_ORANGE_COLOR
        style = Paint.Style.FILL
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.DEFAULT_BOLD
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            22f,
            resources.displayMetrics,
        )
    }

    private val arrowPath = Path()
    private val drawRect = RectF()
    private val glowRect = RectF()
    private val labelRect = RectF()

    private var pulseAnimator: ValueAnimator? = null

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun updateTarget(rect: HighlightRect, label: String?) {
        targetRect = rect
        labelText = label?.trim()?.takeIf(String::isNotEmpty)
        startPulseIfAttached()
        invalidate()
    }

    fun clearTarget() {
        targetRect = null
        labelText = null
        stopPulse()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (targetRect != null) {
            startPulseIfAttached()
        }
    }

    override fun onDetachedFromWindow() {
        stopPulse()
        super.onDetachedFromWindow()
    }

    private fun startPulseIfAttached() {
        if (!isAttachedToWindow) return
        if (pulseAnimator?.isRunning == true) return
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                pulseFraction = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val rect = targetRect ?: return
        if (width <= 0 || height <= 0) return

        val left = max(0f, rect.left - paddingPx)
        val top = max(0f, rect.top - paddingPx)
        val right = min(width.toFloat(), rect.right + paddingPx)
        val bottom = min(height.toFloat(), rect.bottom + paddingPx)
        if (right <= left || bottom <= top) return

        // 1. Subtle 4-quadrant dim outside the highlight rect (hardware-accelerated, zero cutout artifact)
        canvas.drawRect(0f, 0f, width.toFloat(), top, dimPaint)
        canvas.drawRect(0f, bottom, width.toFloat(), height.toFloat(), dimPaint)
        canvas.drawRect(0f, top, left, bottom, dimPaint)
        canvas.drawRect(right, top, width.toFloat(), bottom, dimPaint)

        // 2. Pulsing outer glow + 4dp bright orange/yellow breathing border
        val animatedColor = argbEvaluator.evaluate(
            pulseFraction,
            OverlayLayoutPolicy.GUIDE_ORANGE_COLOR,
            OverlayLayoutPolicy.GUIDE_YELLOW_COLOR,
        ) as Int
        val expandPx = (2f + 5f * pulseFraction) * density

        glowRect.set(
            max(0f, left - expandPx),
            max(0f, top - expandPx),
            min(width.toFloat(), right + expandPx),
            min(height.toFloat(), bottom + expandPx),
        )
        glowPaint.alpha = (140 - (70 * pulseFraction)).toInt().coerceIn(40, 180)
        canvas.drawRoundRect(glowRect, cornerRadiusPx + expandPx * 0.4f, cornerRadiusPx + expandPx * 0.4f, glowPaint)

        drawRect.set(left, top, right, bottom)
        borderPaint.color = animatedColor
        borderPaint.strokeWidth = baseStrokePx + (1.2f * density * pulseFraction)
        canvas.drawRoundRect(drawRect, cornerRadiusPx, cornerRadiusPx, borderPaint)

        // 3. Directional pointing arrow (above target if space allows, otherwise below)
        val centerX = ((left + right) / 2f).coerceIn(arrowSizePx + 8f * density, width - arrowSizePx - 8f * density)
        val bounceOffset = 6f * density * pulseFraction
        val placeArrowAbove = top > (arrowSizePx * 2.8f + 48f * density)

        arrowPath.reset()
        val labelAnchorY: Float
        if (placeArrowAbove) {
            val tipY = top - 6f * density - bounceOffset
            val baseY = tipY - arrowSizePx
            arrowPath.moveTo(centerX, tipY)
            arrowPath.lineTo(centerX - arrowSizePx * 0.75f, baseY)
            arrowPath.lineTo(centerX + arrowSizePx * 0.75f, baseY)
            arrowPath.close()
            labelAnchorY = baseY - 10f * density
        } else {
            val tipY = bottom + 6f * density + bounceOffset
            val baseY = tipY + arrowSizePx
            arrowPath.moveTo(centerX, tipY)
            arrowPath.lineTo(centerX - arrowSizePx * 0.75f, baseY)
            arrowPath.lineTo(centerX + arrowSizePx * 0.75f, baseY)
            arrowPath.close()
            labelAnchorY = baseY + 10f * density
        }
        arrowFillPaint.color = animatedColor
        canvas.drawPath(arrowPath, arrowFillPaint)
        canvas.drawPath(arrowPath, arrowStrokePaint)

        // 4. Optional large elder-friendly label pill
        val label = labelText ?: return
        val textWidth = labelTextPaint.measureText(label)
        val fm = labelTextPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val hPad = 14f * density
        val vPad = 8f * density
        val pillWidth = min(width - 24f * density, textWidth + hPad * 2)
        val pillHeight = textHeight + vPad * 2
        val pillLeft = (centerX - pillWidth / 2f).coerceIn(12f * density, width - pillWidth - 12f * density)
        val pillTop = if (placeArrowAbove) {
            max(12f * density, labelAnchorY - pillHeight)
        } else {
            min(height - pillHeight - 12f * density, labelAnchorY)
        }
        labelRect.set(pillLeft, pillTop, pillLeft + pillWidth, pillTop + pillHeight)
        canvas.drawRoundRect(labelRect, 10f * density, 10f * density, labelBgPaint)
        val textX = pillLeft + hPad
        val textY = pillTop + vPad - fm.ascent
        canvas.drawText(label, textX, textY, labelTextPaint)
    }
}
