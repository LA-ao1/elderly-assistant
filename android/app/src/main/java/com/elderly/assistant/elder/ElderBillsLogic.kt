package com.elderly.assistant.elder

import com.elderly.assistant.core.network.BillOrderDto
import com.elderly.assistant.core.storage.BillType
import com.elderly.assistant.core.storage.SessionStore

/**
 * Exact integer-cent amount parsing & formatting for utility bills (spec §3.6, ticket 019).
 * Avoids floating-point rounding drift and strictly enforces [0.01, 9999.99].
 */
object BillAmountParser {
    const val MIN_AMOUNT_CENTS = 1 // 0.01 yuan
    const val MAX_AMOUNT_CENTS = 999_999 // 9999.99 yuan

    private val DECIMAL_PATTERN = Regex("""^\d+(?:\.\d{1,2})?$""")

    /**
     * Parses a user-entered yuan string into exact integer cents, or null if invalid/out of bounds.
     */
    fun parseYuanToCents(raw: String): Int? {
        val cleaned = raw.trim()
        if (!DECIMAL_PATTERN.matches(cleaned)) return null

        val parts = cleaned.split('.')
        val yuanPart = parts[0].toLongOrNull() ?: return null
        if (yuanPart > 9_999L) return null

        val centPart = when (parts.size) {
            1 -> 0L
            2 -> {
                val frac = parts[1]
                when (frac.length) {
                    1 -> (frac.toLongOrNull() ?: return null) * 10L
                    2 -> frac.toLongOrNull() ?: return null
                    else -> return null
                }
            }
            else -> return null
        }

        val totalCents = yuanPart * 100L + centPart
        if (totalCents < MIN_AMOUNT_CENTS || totalCents > MAX_AMOUNT_CENTS) {
            return null
        }
        return totalCents.toInt()
    }

    fun formatCentsToYuan(cents: Int): String {
        val safe = cents.coerceAtLeast(0)
        val yuan = safe / 100
        val rem = safe % 100
        return "$yuan.${rem.toString().padStart(2, '0')}"
    }

    fun isValidAccountNo(accountNo: String): Boolean {
        val trimmed = accountNo.trim()
        return trimmed.length in 4..32 && trimmed.all { it.isLetterOrDigit() || it == '-' }
    }
}

fun BillType.displayLabel(): String = when (this) {
    BillType.ELECTRICITY -> "电费"
    BillType.WATER -> "水费"
    BillType.GAS -> "燃气费"
}

fun billTypeLabel(rawType: String): String = when (rawType.uppercase()) {
    "ELECTRICITY" -> "电费"
    "WATER" -> "水费"
    "GAS" -> "燃气费"
    else -> "生活费"
}

/**
 * Remembers and restores the last used utility account number per [BillType] (spec §3.6.2).
 */
class BillAccountMemory(
    private val sessionStore: SessionStore,
) {
    fun getRememberedAccount(type: BillType): String =
        sessionStore.getCachedBillAccount(type).orEmpty()

    fun rememberAccount(type: BillType, accountNo: String) {
        val trimmed = accountNo.trim()
        if (BillAmountParser.isValidAccountNo(trimmed)) {
            sessionStore.saveCachedBillAccount(type, trimmed)
        }
    }
}

/**
 * Tracks bill status transitions and emits elder TTS announcements exactly once when a bill
 * transitions to `PAID` ("您的XX费儿女已经帮您缴好啦", spec §3.6.2 / ticket 019).
 */
class PaidBillTransitionTracker {
    private val knownStatuses = mutableMapOf<String, String>()
    private var initialized = false

    fun recordAndFindNewPaidAnnouncements(bills: List<BillOrderDto>): List<String> {
        val announcements = mutableListOf<String>()
        if (!initialized) {
            bills.forEach { knownStatuses[it.id] = it.status.uppercase() }
            initialized = true
            return emptyList()
        }

        for (bill in bills) {
            val newStatus = bill.status.uppercase()
            val prevStatus = knownStatuses[bill.id]
            knownStatuses[bill.id] = newStatus
            if (newStatus == "PAID" && prevStatus != null && prevStatus != "PAID") {
                val label = billTypeLabel(bill.billType)
                announcements.add("您的${label}儿女已经帮您缴好啦")
            }
        }
        return announcements
    }

    fun markSeeded(bills: List<BillOrderDto>) {
        bills.forEach { knownStatuses[it.id] = it.status.uppercase() }
        initialized = true
    }
}
