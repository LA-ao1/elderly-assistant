package com.elderly.assistant.app

import android.app.Application

class ElderlyApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Enforce red line on every cold start: LauncherActivity stays DISABLED unless ELDER.
        container.launcherComponentManager.applyRole(container.sessionStore.role)
    }

    override fun onTerminate() {
        if (::container.isInitialized) {
            container.ttsManager.shutdown()
        }
        super.onTerminate()
    }
}
