package com.elderly.assistant.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager

/**
 * Native Android View + WindowManager implementation of [OverlayController] backed by
 * [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY].
 *
 * Lifecycle:
 * - [attachService] MUST be called from `ElderAccessibilityService.onServiceConnected()` so all
 *   overlay windows receive the accessibility service window token.
 * - [detachService] MUST be called from `ElderAccessibilityService.onDestroy()` to guarantee
 *   zero dangling windows or leaks.
 */
class AccessibilityOverlayController(
    private val appContext: Context,
) : OverlayController {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var attachedService: AccessibilityService? = null

    private var windowManager: WindowManager? = null
    private var highlightView: HighlightOverlayView? = null
    private var narrationView: NarrationBarOverlayView? = null
    private var narrationDockAtTop: Boolean = false
    private var fraudWarningView: FraudWarningOverlayView? = null

    private var activeHighlightRect: HighlightRect? = null
    private var activeNarrationState: GuideNarrationBarState? = null
    private var lastOnReplay: (() -> Unit)? = null
    private var lastOnExit: (() -> Unit)? = null
    private var lastOnCallFamily: (() -> Unit)? = null
    private var lastOnReturnToApp: (() -> Unit)? = null

    val isServiceAttached: Boolean
        get() = attachedService != null

    fun attachService(service: AccessibilityService) {
        runOnMain {
            attachedService = service
            windowManager = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        }
    }

    fun detachService() {
        runOnMain {
            removeAllViewsOnMain()
            attachedService = null
            windowManager = null
        }
    }

    override fun showHighlight(rect: HighlightRect, label: String?) {
        runOnMain {
            val service = attachedService ?: return@runOnMain
            val wm = windowManager ?: return@runOnMain
            activeHighlightRect = rect

            val view = highlightView ?: HighlightOverlayView(service).also { created ->
                val params = OverlayLayoutPolicy.createHighlightLayoutParams()
                if (safeAddView(wm, created, params)) {
                    highlightView = created
                } else {
                    return@runOnMain
                }
            }
            view.updateTarget(rect, label)

            // Re-evaluate narration bar top/bottom avoidance whenever target rect updates.
            val currentBarState = activeNarrationState
            if (currentBarState != null && narrationView != null) {
                val shouldDockTop = OverlayLayoutPolicy.shouldDockNarrationAtTop(
                    targetRect = rect,
                    screenHeightPx = resolveScreenHeightPx(service),
                    explicitDockAtTop = currentBarState.dockAtTop,
                )
                if (shouldDockTop != narrationDockAtTop) {
                    narrationDockAtTop = shouldDockTop
                    safeUpdateViewLayout(
                        wm,
                        narrationView,
                        OverlayLayoutPolicy.createNarrationLayoutParams(shouldDockTop),
                    )
                }
            }
        }
    }

    override fun hideHighlight() {
        runOnMain {
            activeHighlightRect = null
            highlightView?.clearTarget()
            safeRemoveView(windowManager, highlightView)
            highlightView = null
        }
    }

    override fun showNarrationBar(
        state: GuideNarrationBarState,
        onReplay: () -> Unit,
        onExit: () -> Unit,
        onCallFamily: () -> Unit,
        onReturnToApp: (() -> Unit)?,
    ) {
        runOnMain {
            val service = attachedService ?: return@runOnMain
            val wm = windowManager ?: return@runOnMain

            activeNarrationState = state
            lastOnReplay = onReplay
            lastOnExit = onExit
            lastOnCallFamily = onCallFamily
            lastOnReturnToApp = onReturnToApp

            val dockAtTop = OverlayLayoutPolicy.shouldDockNarrationAtTop(
                targetRect = activeHighlightRect,
                screenHeightPx = resolveScreenHeightPx(service),
                explicitDockAtTop = state.dockAtTop,
            )

            val existing = narrationView
            val view = if (existing != null) {
                if (dockAtTop != narrationDockAtTop) {
                    narrationDockAtTop = dockAtTop
                    safeUpdateViewLayout(
                        wm,
                        existing,
                        OverlayLayoutPolicy.createNarrationLayoutParams(dockAtTop),
                    )
                }
                existing
            } else {
                NarrationBarOverlayView(service).also { created ->
                    narrationDockAtTop = dockAtTop
                    val params = OverlayLayoutPolicy.createNarrationLayoutParams(dockAtTop)
                    if (safeAddView(wm, created, params)) {
                        narrationView = created
                    } else {
                        return@runOnMain
                    }
                }
            }

            view.bind(
                state = state.copy(dockAtTop = dockAtTop),
                onReplay = onReplay,
                onExit = onExit,
                onCallFamily = onCallFamily,
                onReturnToApp = onReturnToApp,
            )
        }
    }

    override fun hideNarrationBar() {
        runOnMain {
            activeNarrationState = null
            safeRemoveView(windowManager, narrationView)
            narrationView = null
        }
    }

    override fun showFraudWarning(
        payload: FraudAlertOverlayPayload,
        onDismissToHome: () -> Unit,
        onCallFamily: () -> Unit,
    ) {
        runOnMain {
            val service = attachedService ?: return@runOnMain
            val wm = windowManager ?: return@runOnMain

            // Hide lower-priority guide overlays when a blocking fraud warning appears.
            hideGuideOverlaysOnMain()

            val view = fraudWarningView ?: FraudWarningOverlayView(service).also { created ->
                val params = OverlayLayoutPolicy.createFraudWarningLayoutParams()
                if (safeAddView(wm, created, params)) {
                    fraudWarningView = created
                } else {
                    return@runOnMain
                }
            }

            view.bind(
                payload = payload,
                onDismissToHome = {
                    hideFraudWarning()
                    onDismissToHome()
                },
                onCallFamily = {
                    onCallFamily()
                },
            )
        }
    }

    override fun hideFraudWarning() {
        runOnMain {
            safeRemoveView(windowManager, fraudWarningView)
            fraudWarningView = null
        }
    }

    /**
     * Immediately removes highlight and narration bar overlays (e.g., on sensitive page circuit breaker).
     */
    fun hideGuideOverlays() {
        runOnMain {
            hideGuideOverlaysOnMain()
        }
    }

    override fun hideAll() {
        runOnMain {
            removeAllViewsOnMain()
        }
    }

    private fun hideGuideOverlaysOnMain() {
        activeHighlightRect = null
        activeNarrationState = null
        highlightView?.clearTarget()
        safeRemoveView(windowManager, highlightView)
        highlightView = null
        safeRemoveView(windowManager, narrationView)
        narrationView = null
    }

    private fun removeAllViewsOnMain() {
        hideGuideOverlaysOnMain()
        safeRemoveView(windowManager, fraudWarningView)
        fraudWarningView = null
    }

    private fun resolveScreenHeightPx(context: Context): Int {
        val wm = windowManager ?: return appContext.resources.displayMetrics.heightPixels
        return runCatching {
            wm.currentWindowMetrics.bounds.height()
        }.getOrElse {
            context.resources.displayMetrics.heightPixels
        }
    }

    private fun safeAddView(
        wm: WindowManager,
        view: View,
        params: WindowManager.LayoutParams,
    ): Boolean {
        return runCatching {
            wm.addView(view, params)
            true
        }.getOrDefault(false)
    }

    private fun safeUpdateViewLayout(
        wm: WindowManager,
        view: View?,
        params: WindowManager.LayoutParams,
    ) {
        if (view == null) return
        runCatching {
            if (view.isAttachedToWindow) {
                wm.updateViewLayout(view, params)
            }
        }
    }

    private fun safeRemoveView(wm: WindowManager?, view: View?) {
        if (wm == null || view == null) return
        runCatching {
            if (view.isAttachedToWindow) {
                wm.removeViewImmediate(view)
            } else {
                wm.removeView(view)
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
