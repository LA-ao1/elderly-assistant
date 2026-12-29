package com.elderly.assistant.family

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderTopBar
import kotlinx.coroutines.launch

private enum class FamilyTab(val title: String) {
    ALERTS("预警中心"),
    BILLS("代缴账单"),
    CARE("看护管理"),
}

/**
 * Full Phase 2 [FamilyHomeScreenProvider] (spec §3.7, tickets 004/017/018/019):
 * - Unauthenticated -> [FamilyAuthScreen]
 * - Authenticated -> automatically launches [FamilyGuardService] & renders 3-Tab Workspace
 */
class DefaultFamilyHomeScreenProvider(
    private val sharedStateStore: FamilySyncStateStore,
) : FamilyHomeScreenProvider {

    @Composable
    override fun Content(
        container: AppContainer,
        onOpenDiagnostics: () -> Unit,
        onResetRole: () -> Unit,
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val session = container.sessionStore

        var isLoggedIn by remember { mutableStateOf(session.isLoggedInAsFamily()) }
        var activeTab by remember { mutableStateOf(FamilyTab.ALERTS) }
        val workspaceState by sharedStateStore.state.collectAsState()

        val notificationPermLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) {
            // Even if denied, keep foreground service running for in-app realtime state.
            DefaultFamilyGuardSyncDelegate.startGuardService(context)
        }

        fun refreshAllFromServer() {
            scope.launch {
                val api = container.apiService
                when (val ov = safeApiCall { api.getFamilyOverview() }) {
                    is ApiResult.Success -> {
                        sharedStateStore.applyOverview(ov.data)
                        session.familyName = ov.data.family.name
                        session.guardPin = ov.data.family.guardPin
                    }
                    else -> Unit
                }
                when (val alertsRes = safeApiCall { api.listAlerts(limit = 100) }) {
                    is ApiResult.Success -> sharedStateStore.replaceAlerts(alertsRes.data.items)
                    else -> Unit
                }
                when (val billsRes = safeApiCall { api.listBills() }) {
                    is ApiResult.Success -> sharedStateStore.replaceBills(billsRes.data.items)
                    else -> Unit
                }
            }
        }

        if (!isLoggedIn) {
            FamilyAuthScreen(
                container = container,
                onAuthenticated = {
                    isLoggedIn = true
                },
                onResetRole = {
                    DefaultFamilyGuardSyncDelegate.stopGuardService(context)
                    sharedStateStore.reset()
                    onResetRole()
                },
            )
            return
        }

        LaunchedEffect(isLoggedIn) {
            if (isLoggedIn) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    DefaultFamilyGuardSyncDelegate.startGuardService(context)
                }
                refreshAllFromServer()
            }
        }

        Scaffold(
            containerColor = ElderColors.Background,
            topBar = {
                ElderTopBar(
                    title = when (activeTab) {
                        FamilyTab.ALERTS -> "预警中心"
                        FamilyTab.BILLS -> "代缴账单"
                        FamilyTab.CARE -> "看护管理"
                    },
                )
            },
            bottomBar = {
                NavigationBar(containerColor = ElderColors.Surface) {
                    NavigationBarItem(
                        selected = activeTab == FamilyTab.ALERTS,
                        onClick = { activeTab = FamilyTab.ALERTS },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (workspaceState.unreadAlertsCount > 0) {
                                        Badge(containerColor = ElderColors.AlertRed) {
                                            Text("${workspaceState.unreadAlertsCount}")
                                        }
                                    }
                                },
                            ) {
                                Icon(Icons.Filled.NotificationsActive, contentDescription = "预警中心")
                            }
                        },
                        label = { Text(FamilyTab.ALERTS.title, style = MaterialTheme.typography.labelSmall) },
                    )

                    NavigationBarItem(
                        selected = activeTab == FamilyTab.BILLS,
                        onClick = { activeTab = FamilyTab.BILLS },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (workspaceState.pendingBillsCount > 0) {
                                        Badge(containerColor = ElderColors.GuideOrange) {
                                            Text("${workspaceState.pendingBillsCount}")
                                        }
                                    }
                                },
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ReceiptLong, contentDescription = "代缴账单")
                            }
                        },
                        label = { Text(FamilyTab.BILLS.title, style = MaterialTheme.typography.labelSmall) },
                    )

                    NavigationBarItem(
                        selected = activeTab == FamilyTab.CARE,
                        onClick = { activeTab = FamilyTab.CARE },
                        icon = {
                            Icon(Icons.Filled.Shield, contentDescription = "看护管理")
                        },
                        label = { Text(FamilyTab.CARE.title, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                when (activeTab) {
                    FamilyTab.ALERTS -> FamilyAlertsTab(
                        container = container,
                        state = workspaceState,
                        stateStore = sharedStateStore,
                        onRefresh = ::refreshAllFromServer,
                    )

                    FamilyTab.BILLS -> FamilyBillsTab(
                        container = container,
                        state = workspaceState,
                        stateStore = sharedStateStore,
                        onRefresh = ::refreshAllFromServer,
                    )

                    FamilyTab.CARE -> FamilyCareTab(
                        container = container,
                        state = workspaceState,
                        stateStore = sharedStateStore,
                        onRefresh = ::refreshAllFromServer,
                        onOpenDiagnostics = onOpenDiagnostics,
                        onLogout = {
                            DefaultFamilyGuardSyncDelegate.stopGuardService(context)
                            sharedStateStore.reset()
                            session.clearAuth(keepDeviceUuid = true)
                            isLoggedIn = false
                        },
                        onResetRole = {
                            DefaultFamilyGuardSyncDelegate.stopGuardService(context)
                            sharedStateStore.reset()
                            onResetRole()
                        },
                    )
                }
            }
        }
    }
}
