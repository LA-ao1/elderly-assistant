package com.elderly.assistant.fraud

/**
 * Contracts for three-channel fraud monitoring (SMS, CallScreening, Screen text)
 * and rule hot-update (spec §3.5).
 */
enum class FraudChannel {
    SMS,
    CALL,
    SCREEN,
}

enum class FraudRiskLevel {
    LOW,
    MEDIUM,
    HIGH,
}

data class FraudEvaluationResult(
    val isFraud: Boolean,
    val riskLevel: FraudRiskLevel,
    val localScore: Int,
    val category: String?,
    val reasonForElder: String,
    val matchedRuleIds: List<String> = emptyList(),
)

interface SmsInboundListener {
    fun onSmsReceived(sender: String, body: String, timestampMs: Long)
}

interface CallScreeningDelegate {
    /**
     * Returns true if the call should be disallowed/rejected (high-risk blacklist number).
     */
    fun shouldRejectCall(phoneNumber: String): Boolean

    /**
     * Invoked asynchronously so Phase 2 can show an alert overlay or report an alert event.
     */
    fun onIncomingCallEvaluated(phoneNumber: String, rejected: Boolean)
}

interface FraudDetector {
    suspend fun evaluateText(
        channel: FraudChannel,
        sourceApp: String,
        rawContent: String,
    ): FraudEvaluationResult

    suspend fun syncRulesIfNeeded(force: Boolean = false): Boolean
    suspend fun flushOfflineAlerts(): Int
}
