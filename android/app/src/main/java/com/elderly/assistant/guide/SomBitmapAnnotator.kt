package com.elderly.assistant.guide

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Base64
import com.elderly.assistant.core.network.SomElementDto
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Compresses screenshots to long edge <= 1080px, draws Set-of-Mark red boxes + high-contrast
 * black-background white-text `[1]..[N]` tags, encodes JPEG 70% Base64, and ALWAYS recycles
 * bitmaps immediately after encoding (spec §3.3.5 & §6.1).
 */
object SomBitmapAnnotator {

    const val MAX_LONG_EDGE_PX: Int = 1080
    const val JPEG_QUALITY: Int = 70

    data class ScaledSize(
        val width: Int,
        val height: Int,
        val scaleX: Float,
        val scaleY: Float,
    )

    fun computeScaledSize(
        srcWidth: Int,
        srcHeight: Int,
        maxLongEdge: Int = MAX_LONG_EDGE_PX,
    ): ScaledSize {
        if (srcWidth <= 0 || srcHeight <= 0) {
            return ScaledSize(0, 0, 1f, 1f)
        }
        val longEdge = max(srcWidth, srcHeight)
        if (longEdge <= maxLongEdge) {
            return ScaledSize(srcWidth, srcHeight, 1f, 1f)
        }
        val ratio = maxLongEdge.toFloat() / longEdge.toFloat()
        val dstWidth = max(1, (srcWidth * ratio).roundToInt())
        val dstHeight = max(1, (srcHeight * ratio).roundToInt())
        return ScaledSize(
            width = dstWidth,
            height = dstHeight,
            scaleX = dstWidth.toFloat() / srcWidth.toFloat(),
            scaleY = dstHeight.toFloat() / srcHeight.toFloat(),
        )
    }

    /**
     * Annotates [sourceBitmap] with SoM markers and returns JPEG-70 Base64 string.
     * Ownership: [sourceBitmap] is ALWAYS recycled before returning (even on error).
     */
    fun annotateAndEncodeBase64(
        sourceBitmap: Bitmap,
        elements: List<SomElementDto>,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): String? {
        var workingBitmap: Bitmap? = null
        try {
            if (sourceBitmap.isRecycled) return null
            val scaled = computeScaledSize(sourceBitmap.width, sourceBitmap.height, MAX_LONG_EDGE_PX)
            if (scaled.width <= 0 || scaled.height <= 0) return null

            val resized = if (scaled.width == sourceBitmap.width && scaled.height == sourceBitmap.height) {
                sourceBitmap.copy(Bitmap.Config.ARGB_8888, true)
            } else {
                Bitmap.createScaledBitmap(sourceBitmap, scaled.width, scaled.height, true)
                    .let { tmp ->
                        if (tmp.isMutable) {
                            tmp
                        } else {
                            val mutableCopy = tmp.copy(Bitmap.Config.ARGB_8888, true)
                            if (tmp !== sourceBitmap) tmp.recycle()
                            mutableCopy
                        }
                    }
            }
            workingBitmap = resized

            val coordScaleX = if (screenWidthPx > 0) {
                resized.width.toFloat() / screenWidthPx.toFloat()
            } else {
                scaled.scaleX
            }
            val coordScaleY = if (screenHeightPx > 0) {
                resized.height.toFloat() / screenHeightPx.toFloat()
            } else {
                scaled.scaleY
            }

            drawMarks(Canvas(resized), elements, coordScaleX, coordScaleY, resized.width, resized.height)

            val outputStream = ByteArrayOutputStream(64 * 1024)
            val compressed = resized.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, outputStream)
            if (!compressed) return null
            return Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
        } catch (_: Throwable) {
            return null
        } finally {
            if (workingBitmap != null && workingBitmap !== sourceBitmap && !workingBitmap.isRecycled) {
                workingBitmap.recycle()
            }
            if (!sourceBitmap.isRecycled) {
                sourceBitmap.recycle()
            }
        }
    }

    private fun drawMarks(
        canvas: Canvas,
        elements: List<SomElementDto>,
        scaleX: Float,
        scaleY: Float,
        bitmapWidth: Int,
        bitmapHeight: Int,
    ) {
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E53935")
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 0, 0, 0)
            style = Paint.Style.FILL
        }
        val tagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textSize = 20f
        }

        val fm = tagTextPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val tagPadX = 6f
        val tagPadY = 3f
        val boxRect = RectF()
        val tagRect = RectF()

        for (element in elements) {
            if (element.bounds.size != 4) continue
            val left = (element.bounds[0] * scaleX).coerceIn(0f, bitmapWidth.toFloat())
            val top = (element.bounds[1] * scaleY).coerceIn(0f, bitmapHeight.toFloat())
            val right = (element.bounds[2] * scaleX).coerceIn(0f, bitmapWidth.toFloat())
            val bottom = (element.bounds[3] * scaleY).coerceIn(0f, bitmapHeight.toFloat())
            if (right <= left || bottom <= top) continue

            boxRect.set(left, top, right, bottom)
            canvas.drawRect(boxRect, boxPaint)

            val label = "[${element.id}]"
            val tagWidth = tagTextPaint.measureText(label) + tagPadX * 2
            val tagHeight = textHeight + tagPadY * 2
            val tagLeft = left.coerceIn(0f, max(0f, bitmapWidth - tagWidth))
            val tagTop = top.coerceIn(0f, max(0f, bitmapHeight - tagHeight))
            tagRect.set(tagLeft, tagTop, min(bitmapWidth.toFloat(), tagLeft + tagWidth), min(bitmapHeight.toFloat(), tagTop + tagHeight))
            canvas.drawRect(tagRect, tagBgPaint)
            canvas.drawText(label, tagLeft + tagPadX, tagTop + tagPadY - fm.ascent, tagTextPaint)
        }
    }
}
