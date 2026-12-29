package com.elderly.assistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.elderly.assistant.core.privacy.PrivacyCircuitBreaker
import com.elderly.assistant.core.privacy.SensitiveReason
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArraySet

data class AccessibilitySnapshotEvent(
    val packageName: String,
    val className: String,
    val eventType: Int,
    val timestampMs: Long,
)

interface AccessibilityEventListener {
    fun onAccessibilityEvent(
        event: AccessibilitySnapshotEvent,
        rawEvent: AccessibilityEvent,
        rootNode: AccessibilityNodeInfo?,
        service: AccessibilityService,
    )

    fun onSensitivePageEntered(reason: SensitiveReason, packageName: String?, className: String?) = Unit
}

interface AccessibilityController {
    val isServiceConnected: StateFlow<Boolean>

    fun requestScreenshotIfAllowed(onResult: (Bitmap?) -> Unit)
    fun performClickAtIfAllowed(x: Float, y: Float, onResult: ((Boolean) -> Unit)? = null)
    fun performGlobalBack(): Boolean
}

/**
 * Thread-safe event bus connecting [ElderAccessibilityService] to Phase 2 engines
 * (guide, adblock, screen fraud) while strictly enforcing [PrivacyCircuitBreaker].
 */
class AccessibilityEventBus(
    private val circuitBreaker: PrivacyCircuitBreaker,
) {
    private val listeners = CopyOnWriteArraySet<AccessibilityEventListener>()

    private val _isServiceConnected = MutableStateFlow(false)
    val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

    @Volatile
    var activeController: AccessibilityController? = null
        private set

    fun register(listener: AccessibilityEventListener) {
        listeners.add(listener)
    }

    fun unregister(listener: AccessibilityEventListener) {
        listeners.remove(listener)
    }

    fun onServiceAttached(controller: AccessibilityController) {
        activeController = controller
        _isServiceConnected.value = true
    }

    fun onServiceDetached() {
        activeController = null
        _isServiceConnected.value = false
    }

    fun dispatchIfAllowed(
        snapshot: AccessibilitySnapshotEvent,
        rawEvent: AccessibilityEvent,
        rootNode: AccessibilityNodeInfo?,
        service: AccessibilityService,
    ) {
        if (!circuitBreaker.canScrapeAccessibility()) return
        for (listener in listeners) {
            runCatching {
                listener.onAccessibilityEvent(snapshot, rawEvent, rootNode, service)
            }
        }
    }

    fun notifySensitivePage(reason: SensitiveReason, packageName: String?, className: String?) {
        for (listener in listeners) {
            runCatching {
                listener.onSensitivePageEntered(reason, packageName, className)
            }
        }
    }
}
