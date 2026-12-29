package com.elderly.assistant.family

import android.content.Context
import androidx.compose.runtime.Composable
import com.elderly.assistant.app.AppContainer

/**
 * Extension point for Phase 2 family UI worker to render the full Family Workspace
 * (Alerts, Bills, Care Management) inside [FamilyMainActivity].
 */
fun interface FamilyHomeScreenProvider {
    @Composable
    fun Content(
        container: AppContainer,
        onOpenDiagnostics: () -> Unit,
        onResetRole: () -> Unit,
    )
}

/**
 * Extension point for Phase 2 family sync worker (SSE + 5s fallback polling + high-priority alerts)
 * invoked by [FamilyGuardService].
 */
interface FamilyGuardSyncDelegate {
    fun onGuardServiceStarted(context: Context, container: AppContainer)
    fun onGuardServiceStopped()
}
