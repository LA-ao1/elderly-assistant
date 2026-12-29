package com.elderly.assistant.elder

import android.content.Context
import com.elderly.assistant.BuildConfig
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.family.DefaultFamilyGuardSyncDelegate
import com.elderly.assistant.family.DefaultFamilyHomeScreenProvider
import com.elderly.assistant.family.FamilySyncStateStore
import com.elderly.assistant.voice.DefaultVoiceAssistantController

/**
 * Single integration entry point for Phase 2 UI, Voice, Elder & Family modules.
 * Wires all 4 hooks into [AppContainer] without modifying `ElderlyApplication.kt`.
 */
object UiModuleBootstrap {

    fun install(
        context: Context,
        container: AppContainer,
        featureHealthEnabled: Boolean = BuildConfig.FEATURE_HEALTH_ENABLED,
    ) {
        val appContext = context.applicationContext
        val familyStateStore = FamilySyncStateStore()

        container.voiceAssistantController = DefaultVoiceAssistantController(
            context = appContext,
            apiServiceProvider = { container.apiService },
        )
        container.elderHomeScreenProvider = DefaultElderHomeScreenProvider(
            featureHealthEnabled = featureHealthEnabled,
        )
        container.familyGuardSyncDelegate = DefaultFamilyGuardSyncDelegate(
            stateStore = familyStateStore,
        )
        container.familyHomeScreenProvider = DefaultFamilyHomeScreenProvider(
            sharedStateStore = familyStateStore,
        )
    }
}
