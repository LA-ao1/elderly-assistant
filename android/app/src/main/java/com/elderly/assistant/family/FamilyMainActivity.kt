package com.elderly.assistant.family

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.app.DebugDiagnosticsActivity
import com.elderly.assistant.app.ElderlyApplication
import com.elderly.assistant.app.RoleRouterActivity
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderPrimaryButton
import com.elderly.assistant.core.ui.ElderTheme
import com.elderly.assistant.core.ui.ElderTopBar

/**
 * Family Mode Main Workspace Activity.
 * Ensures LauncherActivity stays disabled so Family phones never see a Home chooser dialog.
 */
class FamilyMainActivity : ComponentActivity() {

    private val container: AppContainer
        get() = (application as ElderlyApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container.launcherComponentManager.disableLauncher()

        setContent {
            ElderTheme {
                val customProvider = container.familyHomeScreenProvider
                if (customProvider != null) {
                    customProvider.Content(
                        container = container,
                        onOpenDiagnostics = ::openDiagnostics,
                        onResetRole = ::resetRoleAndReturn,
                    )
                } else {
                    DefaultFamilyStubScreen(
                        container = container,
                        onOpenDiagnostics = ::openDiagnostics,
                        onResetRole = ::resetRoleAndReturn,
                    )
                }
            }
        }
    }

    private fun openDiagnostics() {
        startActivity(Intent(this, DebugDiagnosticsActivity::class.java))
    }

    private fun resetRoleAndReturn() {
        container.roleSelectionCoordinator.resetRole()
        startActivity(
            Intent(this, RoleRouterActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            },
        )
        finish()
    }
}

@Composable
private fun DefaultFamilyStubScreen(
    container: AppContainer,
    onOpenDiagnostics: () -> Unit,
    onResetRole: () -> Unit,
) {
    val launcherEnabled = container.launcherComponentManager.isLauncherEnabled()
    val loggedIn = container.sessionStore.isLoggedInAsFamily()

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = { ElderTopBar(title = "家人守护工作台") },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(ElderDimens.ScreenPadding)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ElderDimens.StandardSpacing),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ElderColors.PrimaryContainer),
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = "家人模式运行中",
                        style = MaterialTheme.typography.titleMedium,
                        color = ElderColors.Primary,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (loggedIn) {
                            "当前家庭：${container.sessionStore.familyName ?: "未命名家庭"}"
                        } else {
                            "工作台骨架已就绪（预警中心 / 代缴账单 / 看护管理）"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "极简桌面组件状态：${if (launcherEnabled) "已启用（异常）" else "已禁用（安全，不污染家人桌面）"}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (launcherEnabled) ElderColors.AlertRed else ElderColors.SafeGreen,
                    )
                }
            }

            ElderPrimaryButton(
                text = "联调与隐私检测（001/007）",
                onClick = onOpenDiagnostics,
                containerColor = ElderColors.Primary,
            )

            ElderPrimaryButton(
                text = "切换角色",
                onClick = onResetRole,
                containerColor = ElderColors.GuideOrange,
            )
        }
    }
}
