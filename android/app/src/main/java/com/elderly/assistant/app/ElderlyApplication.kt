package com.elderly.assistant.app

import android.app.Application
import com.elderly.assistant.accessibility.EngineModuleBootstrap
import com.elderly.assistant.core.storage.UserRole
import com.elderly.assistant.elder.UiModuleBootstrap
import com.elderly.assistant.fraud.FraudModuleBootstrap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class ElderlyApplication : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)

        // Enforce red line on every cold start: LauncherActivity stays DISABLED unless ELDER.
        container.launcherComponentManager.applyRole(container.sessionStore.role)

        // Phase 3 full-stack module wiring in strict dependency order:
        // 1. Core engine (overlayController, guideEngine, adBlockEngine)
        EngineModuleBootstrap.install(this, container)
        // 2. Anti-fraud module (depends on overlayController for blocking fraud warning overlay)
        FraudModuleBootstrap.install(this, container)
        // 3. UI & voice & family workspace module (depends on guideEngine, fraudDetector, etc.)
        UiModuleBootstrap.install(this, container)

        // For already-bound Elder devices, kick off non-blocking background rule sync & offline alert flush.
        if (container.sessionStore.role == UserRole.ELDER && container.sessionStore.isBoundAsElder()) {
            appScope.launch {
                runCatching { container.fraudDetector?.syncRulesIfNeeded(false) }
                runCatching { container.fraudDetector?.flushOfflineAlerts() }
            }
        }
    }

    override fun onTerminate() {
        runCatching { appScope.cancel() }
        if (::container.isInitialized) {
            runCatching { FraudModuleBootstrap.currentHandle()?.shutdown() }
            runCatching { container.guideEngine?.stop() }
            runCatching { container.overlayController?.hideAll() }
            runCatching { container.voiceAssistantController?.stopListening() }
            runCatching { container.familyGuardSyncDelegate?.onGuardServiceStopped() }
            runCatching { container.ttsManager.shutdown() }
        }
        super.onTerminate()
    }
}
