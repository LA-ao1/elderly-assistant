package com.elderly.assistant.fraud

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Call channel delegate wired to [FraudCallScreeningService] (Ticket 015, spec §3.5.1).
 *
 * - Blacklist number hit (`blocked_phones`): [shouldRejectCall] returns `true` -> system rejects call,
 *   then [onIncomingCallEvaluated] triggers warning overlay/notification + TTS + alert report.
 * - High-risk abnormal prefix (`00`, `+00`, `9521`, etc.): [shouldRejectCall] returns `false`
 *   (do NOT force hangup), then [onIncomingCallEvaluated] triggers prominent warning overlay
 *   ("疑似诈骗来电，切勿转账") + TTS + alert report.
 * - Safe number: no rejection, no overlay, no network call.
 */
class CallFraudHandler(
    private val ruleEngine: LocalFraudRuleEngine,
    private val fraudDetector: DefaultFraudDetector,
    private val scope: CoroutineScope,
) : CallScreeningDelegate {

    override fun shouldRejectCall(phoneNumber: String): Boolean {
        if (phoneNumber.isBlank()) return false
        return ruleEngine.evaluatePhone(phoneNumber).shouldRejectCall
    }

    override fun onIncomingCallEvaluated(phoneNumber: String, rejected: Boolean) {
        if (phoneNumber.isBlank()) return
        val match = ruleEngine.evaluatePhone(phoneNumber)

        if (rejected || match.matchType == PhoneMatchType.BLACKLIST) {
            val maskedPhone = maskPhoneForSummary(phoneNumber)
            val category = match.category ?: LocalFraudRuleEngine.CATEGORY_BLACKLIST_PHONE
            val reason = BLACKLIST_REJECTED_REASON

            fraudDetector.presentWarning(
                channel = FraudChannel.CALL,
                sourceApp = SOURCE_APP_CALL,
                riskLevel = FraudRiskLevel.HIGH,
                category = category,
                reasonForElder = reason,
            )

            scope.launch {
                runCatching {
                    fraudDetector.reportAlertOrEnqueue(
                        channel = FraudChannel.CALL,
                        sourceApp = SOURCE_APP_CALL,
                        riskLevel = FraudRiskLevel.HIGH,
                        category = category,
                        rawSummary = "已拒接高危黑名单来电（$maskedPhone）",
                    )
                }
            }
            return
        }

        if (match.matchType == PhoneMatchType.HIGH_RISK_PREFIX) {
            val maskedPhone = maskPhoneForSummary(phoneNumber)
            val prefixLabel = match.matchedPrefix ?: "异常号段"
            val category = match.category ?: LocalFraudRuleEngine.CATEGORY_HIGH_RISK_PREFIX
            val reason = SUSPICIOUS_PREFIX_WARNING_REASON

            fraudDetector.presentWarning(
                channel = FraudChannel.CALL,
                sourceApp = SOURCE_APP_CALL,
                riskLevel = FraudRiskLevel.MEDIUM,
                category = category,
                reasonForElder = reason,
            )

            scope.launch {
                runCatching {
                    fraudDetector.reportAlertOrEnqueue(
                        channel = FraudChannel.CALL,
                        sourceApp = SOURCE_APP_CALL,
                        riskLevel = FraudRiskLevel.MEDIUM,
                        category = category,
                        rawSummary = "命中高危异常号段（$prefixLabel）来电（$maskedPhone），已弹窗提醒切勿转账",
                    )
                }
            }
        }
    }

    /**
     * Graceful degradation helper when the app is NOT granted ROLE_CALL_SCREENING:
     * evaluates the incoming number and displays the overlay warning + reports alert without rejecting.
     */
    fun onIncomingCallFallback(phoneNumber: String) {
        onIncomingCallEvaluated(phoneNumber = phoneNumber, rejected = false)
    }

    companion object {
        const val SOURCE_APP_CALL = "来电"
        const val BLACKLIST_REJECTED_REASON = "已为您自动拒接高危诈骗黑名单来电，请切勿回拨或向陌生人转账"
        const val SUSPICIOUS_PREFIX_WARNING_REASON = "疑似诈骗来电，切勿转账！境外或异常号段来电请务必与儿女核实"

        fun maskPhoneForSummary(rawPhone: String): String {
            val normalized = LocalFraudRuleEngine.normalizePhone(rawPhone)
            return when {
                normalized.length <= 4 -> "****"
                normalized.length <= 7 -> "${normalized.take(3)}****"
                else -> "${normalized.take(4)}****${normalized.takeLast(2)}"
            }
        }
    }
}
