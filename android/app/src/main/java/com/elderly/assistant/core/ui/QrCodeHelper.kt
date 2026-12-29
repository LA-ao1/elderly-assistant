package com.elderly.assistant.core.ui

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * ZXing-based QR code generation & bind payload parsing utility shared by Family & Elder bind flows.
 */
object QrCodeHelper {

    private val json = Json { ignoreUnknownKeys = true }
    private val SIX_CHAR_CODE = Regex("^[A-Za-z0-9]{6}$")
    private val QUERY_CODE = Regex("""(?:code|bind_code)=([A-Za-z0-9]{6})""", RegexOption.IGNORE_CASE)

    /**
     * Generates a high-contrast black-on-white QR code [Bitmap] for the given payload.
     */
    fun generateQrBitmap(payload: String, sizePx: Int = 512): Bitmap {
        require(payload.isNotBlank()) { "QR payload must not be blank" }
        require(sizePx > 0) { "QR size must be positive" }

        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 2,
        )
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val rowOffset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[rowOffset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        }
    }

    /**
     * Extracts a 6-character bind code from either:
     * - Raw 6-char code ("123456")
     * - JSON payload ({"code":"123456", ...})
     * - URI / query payload ("elderly://bind?code=123456")
     */
    fun extractBindCode(rawPayload: String): String? {
        val trimmed = rawPayload.trim()
        if (trimmed.isEmpty()) return null

        if (SIX_CHAR_CODE.matches(trimmed)) {
            return trimmed.uppercase()
        }

        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            val parsed = runCatching {
                json.parseToJsonElement(trimmed).jsonObject["code"]?.jsonPrimitive?.content
            }.getOrNull()
            if (!parsed.isNullOrBlank() && SIX_CHAR_CODE.matches(parsed.trim())) {
                return parsed.trim().uppercase()
            }
        }

        QUERY_CODE.find(trimmed)?.groupValues?.getOrNull(1)?.let { code ->
            return code.uppercase()
        }

        return null
    }
}
