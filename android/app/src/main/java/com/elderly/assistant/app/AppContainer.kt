package com.elderly.assistant.app

import android.content.Context
import com.elderly.assistant.accessibility.AccessibilityEventBus
import com.elderly.assistant.adblock.AdBlockEngine
import com.elderly.assistant.core.network.ElderlyApiService
import com.elderly.assistant.core.network.FamilySseClient
import com.elderly.assistant.core.network.NetworkClientFactory
import com.elderly.assistant.core.network.NetworkClients
import com.elderly.assistant.core.privacy.PrivacyCircuitBreaker
import com.elderly.assistant.core.privacy.SensitivePageGuard
import com.elderly.assistant.core.privacy.TextRedactor
import com.elderly.assistant.core.storage.EncryptedSessionStore
import com.elderly.assistant.core.storage.SessionStore
import com.elderly.assistant.core.tts.AndroidTtsManager
import com.elderly.assistant.core.tts.TtsSpeaker
import com.elderly.assistant.elder.ElderHomeScreenProvider
import com.elderly.assistant.family.FamilyGuardSyncDelegate
import com.elderly.assistant.family.FamilyHomeScreenProvider
import com.elderly.assistant.fraud.CallScreeningDelegate
import com.elderly.assistant.fraud.FraudDetector
import com.elderly.assistant.fraud.SmsInboundListener
import com.elderly.assistant.guide.GuideEngine
import com.elderly.assistant.overlay.OverlayController
import com.elderly.assistant.voice.VoiceAssistantController

/**
 * Manual DI container owned by [ElderlyApplication].
 *
 * Exposes all Phase 1 core singletons plus clean mutable extension hooks so Phase 2 parallel
 * workers (accessibility, overlay, guide, adblock, fraud, voice, elder, family) can wire their
 * implementations in disjoint packages without editing shared files.
 */
class AppContainer(
    context: Context,
    val sessionStore: SessionStore = EncryptedSessionStore(context),
    val privacyCircuitBreaker: PrivacyCircuitBreaker = PrivacyCircuitBreaker(),
    val sensitivePageGuard: SensitivePageGuard = SensitivePageGuard.fromAssets(context, privacyCircuitBreaker),
    val textRedactor: TextRedactor = TextRedactor(),
    val ttsManager: TtsSpeaker = AndroidTtsManager(context),
    val launcherComponentManager: LauncherComponentController = AndroidLauncherComponentManager(context),
) {
    val networkClients: NetworkClients = NetworkClientFactory.create(sessionStore)

    val apiService: ElderlyApiService
        get() = networkClients.apiService

    val fraudReviewApiService: ElderlyApiService
        get() = networkClients.fraudReviewApiService

    val guideFallbackApiService: ElderlyApiService
        get() = networkClients.guideFallbackApiService

    val sseClient: FamilySseClient
        get() = networkClients.sseClient

    val roleSelectionCoordinator: RoleSelectionCoordinator = RoleSelectionCoordinator(
        sessionStore = sessionStore,
        launcherController = launcherComponentManager,
    )

    val accessibilityEventBus: AccessibilityEventBus = AccessibilityEventBus(
        circuitBreaker = privacyCircuitBreaker,
    )

    // ---- Phase 2 clean extension hooks (registered by feature initializers) ----
    @Volatile var overlayController: OverlayController? = null
    @Volatile var guideEngine: GuideEngine? = null
    @Volatile var adBlockEngine: AdBlockEngine? = null
    @Volatile var fraudDetector: FraudDetector? = null
    @Volatile var smsInboundListener: SmsInboundListener? = null
    @Volatile var callScreeningDelegate: CallScreeningDelegate? = null
    @Volatile var voiceAssistantController: VoiceAssistantController? = null
    @Volatile var elderHomeScreenProvider: ElderHomeScreenProvider? = null
    @Volatile var familyHomeScreenProvider: FamilyHomeScreenProvider? = null
    @Volatile var familyGuardSyncDelegate: FamilyGuardSyncDelegate? = null
}
