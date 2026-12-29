package com.elderly.assistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.elderly.assistant.app.ElderlyApplication
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Core AccessibilityService (Phase 1 base with PrivacyCircuitBreaker enforcement).
 * Phase 2 workers plug into [AccessibilityEventBus] without modifying AndroidManifest.xml.
 */
class ElderAccessibilityService : AccessibilityService(), AccessibilityController {

    private val _isServiceConnected = MutableStateFlow(false)
    override val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

    private val container
        get() = (application as ElderlyApplication).container

    override fun onServiceConnected() {
        super.onServiceConnected()
        _isServiceConnected.value = true
        EngineModuleBootstrap.onServiceConnected(this, container)
        container.accessibilityEventBus.onServiceAttached(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        val cls = event.className?.toString().orEmpty()

        val visibleTexts = buildList {
            event.text?.forEach { cs ->
                cs?.toString()?.takeIf(String::isNotBlank)?.let(::add)
            }
            event.contentDescription?.toString()?.takeIf(String::isNotBlank)?.let(::add)
        }

        // Ticket 007 CRITICAL: inspect sensitive page BEFORE touching rootInActiveWindow.
        val check = container.sensitivePageGuard.inspectAndUpdateCircuitBreaker(
            packageName = pkg,
            activityOrClassName = cls,
            visibleTexts = visibleTexts,
        )
        if (check.isSensitive && check.reason != null) {
            container.accessibilityEventBus.notifySensitivePage(check.reason, pkg, cls)
            return
        }

        val snapshot = AccessibilitySnapshotEvent(
            packageName = pkg,
            className = cls,
            eventType = event.eventType,
            timestampMs = System.currentTimeMillis(),
        )
        container.accessibilityEventBus.dispatchIfAllowed(
            snapshot = snapshot,
            rawEvent = event,
            rootNode = rootInActiveWindow,
            service = this,
        )
    }

    override fun onInterrupt() {
        // No-op in base service
    }

    override fun onDestroy() {
        _isServiceConnected.value = false
        EngineModuleBootstrap.onServiceDisconnected(container)
        container.accessibilityEventBus.onServiceDetached()
        super.onDestroy()
    }

    override fun requestScreenshotIfAllowed(onResult: (Bitmap?) -> Unit) {
        if (!container.privacyCircuitBreaker.canTakeScreenshot()) {
            onResult(null)
            return
        }
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    if (!container.privacyCircuitBreaker.canTakeScreenshot()) {
                        screenshot.hardwareBuffer.close()
                        onResult(null)
                        return
                    }
                    val bitmap = runCatching {
                        Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            ?.copy(Bitmap.Config.ARGB_8888, false)
                    }.getOrNull()
                    screenshot.hardwareBuffer.close()
                    onResult(bitmap)
                }

                override fun onFailure(errorCode: Int) {
                    onResult(null)
                }
            },
        )
    }

    override fun performClickAtIfAllowed(x: Float, y: Float, onResult: ((Boolean) -> Unit)?) {
        if (!container.privacyCircuitBreaker.canAutoClick()) {
            onResult?.invoke(false)
            return
        }
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onResult?.invoke(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onResult?.invoke(false)
                }
            },
            null,
        )
        if (!dispatched) {
            onResult?.invoke(false)
        }
    }

    override fun performGlobalBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
}
