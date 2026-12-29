package com.elderly.assistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.elderly.assistant.core.privacy.PrivacyCircuitBreaker
import com.elderly.assistant.core.privacy.SensitiveReason
import org.junit.Assert.assertEquals
import org.junit.Test

class AccessibilityEventBusTest {

    @Test
    fun eventBusNotifiesSensitivePageAndBlocksDispatchWhenCircuitBreakerTripped() {
        val breaker = PrivacyCircuitBreaker()
        val bus = AccessibilityEventBus(breaker)

        val sensitiveEvents = mutableListOf<SensitiveReason>()
        val listener = object : AccessibilityEventListener {
            override fun onAccessibilityEvent(
                event: AccessibilitySnapshotEvent,
                rawEvent: AccessibilityEvent,
                rootNode: AccessibilityNodeInfo?,
                service: AccessibilityService,
            ) = Unit

            override fun onSensitivePageEntered(
                reason: SensitiveReason,
                packageName: String?,
                className: String?,
            ) {
                sensitiveEvents.add(reason)
            }
        }

        bus.register(listener)
        breaker.trip(SensitiveReason.BANKING_APP, "pkg:com.icbc", "com.icbc", "MainActivity")
        bus.notifySensitivePage(SensitiveReason.BANKING_APP, "com.icbc", "MainActivity")

        assertEquals(listOf(SensitiveReason.BANKING_APP), sensitiveEvents)
        assertEquals(false, breaker.canScrapeAccessibility())
        assertEquals(false, breaker.canTakeScreenshot())
        assertEquals(false, breaker.canAutoClick())

        bus.unregister(listener)
        bus.notifySensitivePage(SensitiveReason.PAYMENT_PASSWORD_PAGE, "com.tencent.mm", "WalletPayUI")
        assertEquals(1, sensitiveEvents.size)
    }
}
