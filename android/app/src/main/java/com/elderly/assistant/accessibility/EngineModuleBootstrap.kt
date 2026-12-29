package com.elderly.assistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.elderly.assistant.adblock.TripleGuardAdBlockEngine
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.privacy.SensitiveReason
import com.elderly.assistant.guide.AccessibilitySomImageProvider
import com.elderly.assistant.guide.DefaultGuideEngine
import com.elderly.assistant.guide.GuideSystemActions
import com.elderly.assistant.guide.TeachingScriptRepository
import com.elderly.assistant.overlay.AccessibilityOverlayController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Module bootstrapper for Android Phase 2 Core Engine (overlay, guide, SoM, adblock, accessibility).
 *
 * Integration contract:
 * - Call [install] once from `ElderlyApplication.onCreate()` during final integration (idempotent).
 * - [ElderAccessibilityService] also invokes [onServiceConnected] / [onServiceDisconnected] to bind
 *   the live `AccessibilityService` token to [AccessibilityOverlayController].
 */
object EngineModuleBootstrap {

    private val lock = Any()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var installedContainer: AppContainer? = null

    @Volatile
    private var overlayControllerInstance: AccessibilityOverlayController? = null

    private var engineScope: CoroutineScope? = null

    fun install(context: Context, container: AppContainer) {
        val appContext = context.applicationContext
        synchronized(lock) {
            if (installedContainer === container &&
                container.overlayController != null &&
                container.guideEngine != null &&
                container.adBlockEngine != null
            ) {
                return
            }

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            engineScope = scope

            val overlay = AccessibilityOverlayController(appContext)
            overlayControllerInstance = overlay
            container.overlayController = overlay

            val scriptRepository = TeachingScriptRepository.fromAssets(appContext)
            val somImageProvider = AccessibilitySomImageProvider(
                eventBus = container.accessibilityEventBus,
                circuitBreaker = container.privacyCircuitBreaker,
            )

            val systemActions = object : GuideSystemActions {
                override fun launchApp(packageName: String): Boolean {
                    return runCatching {
                        val intent = appContext.packageManager.getLaunchIntentForPackage(packageName)
                            ?: return false
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                        appContext.startActivity(intent)
                        true
                    }.getOrDefault(false)
                }

                override fun dialEmergencyFamily(): Boolean {
                    val phone = container.sessionStore.emergencyPhone?.trim().orEmpty()
                    val uri = if (phone.isNotEmpty()) Uri.parse("tel:$phone") else Uri.parse("tel:")
                    return runCatching {
                        val dialIntent = Intent(Intent.ACTION_DIAL, uri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        appContext.startActivity(dialIntent)
                        true
                    }.getOrDefault(false)
                }

                override fun navigateHome(): Boolean {
                    return runCatching {
                        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        appContext.startActivity(homeIntent)
                        true
                    }.getOrDefault(false)
                }
            }

            val guideEngine = DefaultGuideEngine(
                scriptRepository = scriptRepository,
                overlayController = overlay,
                ttsSpeaker = container.ttsManager,
                sensitivePageGuard = container.sensitivePageGuard,
                circuitBreaker = container.privacyCircuitBreaker,
                textRedactor = container.textRedactor,
                guideFallbackApiService = container.guideFallbackApiService,
                somImageProvider = somImageProvider,
                systemActions = systemActions,
                scope = scope,
            )
            container.guideEngine = guideEngine

            val adBlockEngine = TripleGuardAdBlockEngine(
                overlayController = overlay,
                sensitivePageGuard = container.sensitivePageGuard,
                circuitBreaker = container.privacyCircuitBreaker,
                sessionStore = container.sessionStore,
                accessibilityControllerProvider = { container.accessibilityEventBus.activeController },
                guideEngineProvider = { container.guideEngine },
                scope = scope,
                onLightToast = { message ->
                    mainHandler.post {
                        runCatching {
                            Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
            )
            container.adBlockEngine = adBlockEngine

            // Privacy overlay guard: immediately hide guide overlays whenever a sensitive page opens.
            container.accessibilityEventBus.register(
                object : AccessibilityEventListener {
                    override fun onAccessibilityEvent(
                        event: AccessibilitySnapshotEvent,
                        rawEvent: android.view.accessibility.AccessibilityEvent,
                        rootNode: android.view.accessibility.AccessibilityNodeInfo?,
                        service: AccessibilityService,
                    ) = Unit

                    override fun onSensitivePageEntered(
                        reason: SensitiveReason,
                        packageName: String?,
                        className: String?,
                    ) {
                        overlay.hideGuideOverlays()
                    }
                },
            )

            container.accessibilityEventBus.register(guideEngine)
            container.accessibilityEventBus.register(adBlockEngine)
            installedContainer = container
        }
    }

    internal fun onServiceConnected(service: AccessibilityService, container: AppContainer) {
        install(service.applicationContext, container)
        overlayControllerInstance?.attachService(service)
    }

    internal fun onServiceDisconnected(container: AppContainer) {
        overlayControllerInstance?.detachService()
        container.adBlockEngine?.resetCooldowns()
    }
}
