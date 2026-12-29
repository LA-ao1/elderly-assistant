package com.elderly.assistant.fraud

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.elderly.assistant.app.ElderlyApplication

/**
 * Manifest-registered SMS fraud monitor (spec §3.5.1, review §1.2).
 * NOTE: Non-default SMS apps cannot block SMS delivery on Android 10+; never call abortBroadcast().
 * This receiver reads incoming SMS and forwards it to [AppContainer.smsInboundListener]
 * for local rule scoring, TextRedactor redaction, overlay warning, and alert reporting.
 */
class FraudSmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return

        val sender = messages.firstOrNull()?.originatingAddress.orEmpty()
        val fullBody = messages.joinToString(separator = "") { it.messageBody.orEmpty() }
        val timestamp = messages.firstOrNull()?.timestampMillis ?: System.currentTimeMillis()

        if (fullBody.isBlank()) return
        val app = context.applicationContext as? ElderlyApplication ?: return
        app.container.smsInboundListener?.onSmsReceived(sender, fullBody, timestamp)
    }
}
