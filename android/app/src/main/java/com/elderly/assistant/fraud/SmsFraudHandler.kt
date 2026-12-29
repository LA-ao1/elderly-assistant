package com.elderly.assistant.fraud

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * SMS channel listener wired to [FraudSmsReceiver] (Ticket 015, spec §3.5.1).
 *
 * Read-only monitoring: never blocks SMS delivery (never calls abortBroadcast()).
 * Dispatches sender + body asynchronously into [DefaultFraudDetector] so the broadcast receiver
 * finishes promptly without blocking the main thread.
 */
class SmsFraudHandler(
    private val fraudDetector: DefaultFraudDetector,
    private val scope: CoroutineScope,
) : SmsInboundListener {

    override fun onSmsReceived(sender: String, body: String, timestampMs: Long) {
        val cleanedBody = body.trim()
        if (cleanedBody.isEmpty()) return

        scope.launch {
            runCatching {
                fraudDetector.evaluateTextWithSender(
                    channel = FraudChannel.SMS,
                    sourceApp = SOURCE_APP_SMS,
                    rawContent = cleanedBody,
                    senderPhone = sender.trim().takeIf(String::isNotEmpty),
                )
            }
        }
    }

    companion object {
        const val SOURCE_APP_SMS = "短信"
    }
}
