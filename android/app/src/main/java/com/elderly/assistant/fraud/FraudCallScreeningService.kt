package com.elderly.assistant.fraud

import android.telecom.Call
import android.telecom.CallScreeningService
import com.elderly.assistant.app.ElderlyApplication

/**
 * Manifest-registered CallScreeningService (API 29+ ROLE_CALL_SCREENING, spec §3.5.1).
 * Delegates decision logic to [AppContainer.callScreeningDelegate] provided by Phase 2 fraud module.
 */
class FraudCallScreeningService : CallScreeningService() {

    override fun onScreenCall(callDetails: Call.Details) {
        if (callDetails.callDirection != Call.Details.DIRECTION_INCOMING) {
            respondToCall(callDetails, CallResponse.Builder().build())
            return
        }

        val phoneNumber = callDetails.handle?.schemeSpecificPart.orEmpty()
        val delegate = (application as? ElderlyApplication)?.container?.callScreeningDelegate
        val shouldReject = phoneNumber.isNotBlank() && (delegate?.shouldRejectCall(phoneNumber) == true)

        val response = CallResponse.Builder()
            .setDisallowCall(shouldReject)
            .setRejectCall(shouldReject)
            .setSkipCallLog(false)
            .setSkipNotification(shouldReject)
            .build()

        respondToCall(callDetails, response)

        if (phoneNumber.isNotBlank()) {
            delegate?.onIncomingCallEvaluated(phoneNumber, shouldReject)
        }
    }
}
