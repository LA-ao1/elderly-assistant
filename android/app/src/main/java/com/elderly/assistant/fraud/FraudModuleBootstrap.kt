package com.elderly.assistant.fraud

import android.content.Context
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.overlay.AccessibilityOverlayController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Runtime handle returned by [FraudModuleBootstrap.install] for observability and lifecycle cleanup.
 */
class FraudModuleHandle internal constructor(
    val ruleEngine: LocalFraudRuleEngine,
    val ruleRepository: FraudRuleRepository,
    val fraudDetector: DefaultFraudDetector,
    val smsFraudHandler: SmsFraudHandler,
    val callFraudHandler: CallFraudHandler,
    val screenFraudMonitor: ScreenFraudMonitor,
    private val container: AppContainer,
    private val scope: CoroutineScope,
) {
    fun shutdown() {
        ruleRepository.stopPeriodicRefresh()
        container.accessibilityEventBus.unregister(screenFraudMonitor)
        scope.cancel()
    }
}

/**
 * Phase 2 Anti-Fraud module entry point (Tickets 015, 016, 020).
 *
 * Mounts [AppContainer.fraudDetector], [AppContainer.smsInboundListener],
 * [AppContainer.callScreeningDelegate], and registers [ScreenFraudMonitor] onto
 * [AppContainer.accessibilityEventBus] without modifying ElderlyApplication.kt.
 */
object FraudModuleBootstrap {

    private val installLock = Any()

    @Volatile
    private var activeHandle: FraudModuleHandle? = null

    @Volatile
    private var installedContainerIdentity: Int = 0

    fun currentHandle(): FraudModuleHandle? = activeHandle

    fun install(context: Context, container: AppContainer): FraudModuleHandle = synchronized(installLock) {
        val identity = System.identityHashCode(container)
        val existing = activeHandle
        if (existing != null && installedContainerIdentity == identity) {
            return@synchronized existing
        }

        existing?.shutdown()

        val appContext = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val ruleEngine = LocalFraudRuleEngine()
        val ruleRepository = FraudRuleRepository(
            cacheFile = FraudRuleRepository.defaultCacheFile(appContext),
            bundledAssetReader = { FraudRuleRepository.readBundledAsset(appContext) },
            ruleEngine = ruleEngine,
            apiService = container.apiService,
            sessionStore = container.sessionStore,
        )

        // Load rules synchronously from cache -> assets/rules/default_fraud_rules.json -> fallback.
        ruleRepository.loadInitialRules()

        val warningPresenter = FraudWarningPresenter(
            overlayControllerProvider = {
                val controller = container.overlayController
                if (controller is AccessibilityOverlayController && !controller.isServiceAttached) {
                    null
                } else {
                    controller
                }
            },
            ttsSpeaker = container.ttsManager,
            sessionStore = container.sessionStore,
            fallbackNotifier = AndroidFraudFallbackNotifier(appContext),
            onNavigateHome = { FraudActionIntents.navigateToHome(appContext) },
            onDialEmergency = { phone -> FraudActionIntents.callEmergencyFamily(appContext, phone) },
        )

        val fraudDetector = DefaultFraudDetector(
            ruleEngine = ruleEngine,
            ruleRepository = ruleRepository,
            textRedactor = container.textRedactor,
            fraudReviewApiService = container.fraudReviewApiService,
            apiService = container.apiService,
            sessionStore = container.sessionStore,
            warningPresenter = warningPresenter,
            backgroundScope = scope,
        )

        val smsHandler = SmsFraudHandler(
            fraudDetector = fraudDetector,
            scope = scope,
        )

        val callHandler = CallFraudHandler(
            ruleEngine = ruleEngine,
            fraudDetector = fraudDetector,
            scope = scope,
        )

        val screenMonitor = ScreenFraudMonitor(
            fraudDetector = fraudDetector,
            sensitivePageGuard = container.sensitivePageGuard,
            privacyCircuitBreaker = container.privacyCircuitBreaker,
            scope = scope,
        )

        container.fraudDetector = fraudDetector
        container.smsInboundListener = smsHandler
        container.callScreeningDelegate = callHandler
        container.accessibilityEventBus.register(screenMonitor)

        // Start startup + 6-hour periodic rule hot-update and best-effort offline alert flush.
        ruleRepository.startPeriodicRefresh(scope)
        scope.launch {
            if (!container.sessionStore.activeAuthToken().isNullOrBlank()) {
                runCatching { fraudDetector.flushOfflineAlerts() }
            }
        }

        val handle = FraudModuleHandle(
            ruleEngine = ruleEngine,
            ruleRepository = ruleRepository,
            fraudDetector = fraudDetector,
            smsFraudHandler = smsHandler,
            callFraudHandler = callHandler,
            screenFraudMonitor = screenMonitor,
            container = container,
            scope = scope,
        )
        activeHandle = handle
        installedContainerIdentity = identity
        handle
    }
}
