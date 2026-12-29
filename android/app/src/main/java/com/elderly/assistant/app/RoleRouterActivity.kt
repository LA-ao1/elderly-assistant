package com.elderly.assistant.app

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.elderly.assistant.core.ui.ElderActionCard
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderPrimaryButton
import com.elderly.assistant.core.ui.ElderTheme
import com.elderly.assistant.elder.LauncherActivity
import com.elderly.assistant.family.FamilyMainActivity

/**
 * Entry role router activity (Ticket 003 / spec §3.1.1).
 *
 * - If role is already ELDER: enables LauncherActivity and navigates to Elder Home.
 * - If role is already FAMILY: ensures LauncherActivity is DISABLED and navigates to Family Workspace.
 * - If role is UNSET: keeps LauncherActivity DISABLED and shows full-screen elder-friendly choice.
 */
class RoleRouterActivity : ComponentActivity() {

    private val container: AppContainer
        get() = (application as ElderlyApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        when (container.roleSelectionCoordinator.resolveStartupDestination()) {
            RoleRouteDestination.ELDER_HOME -> {
                navigateToElderHome()
                return
            }
            RoleRouteDestination.FAMILY_HOME -> {
                navigateToFamilyHome()
                return
            }
            RoleRouteDestination.ROLE_SELECTOR -> Unit
        }

        setContent {
            ElderTheme {
                RoleSelectionScreen(
                    onSelectElder = {
                        container.roleSelectionCoordinator.selectElderRole()
                        container.ttsManager.speak("欢迎使用长辈掌上助手，正在为您打开极简桌面")
                        navigateToElderHome()
                    },
                    onSelectFamily = {
                        container.roleSelectionCoordinator.selectFamilyRole()
                        navigateToFamilyHome()
                    },
                    onOpenDiagnostics = {
                        startActivity(Intent(this, DebugDiagnosticsActivity::class.java))
                    },
                )
            }
        }
    }

    private fun navigateToElderHome() {
        startActivity(
            Intent(this, LauncherActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            },
        )
        finish()
    }

    private fun navigateToFamilyHome() {
        startActivity(
            Intent(this, FamilyMainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            },
        )
        finish()
    }
}

@Composable
private fun RoleSelectionScreen(
    onSelectElder: () -> Unit,
    onSelectFamily: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    Scaffold(
        containerColor = ElderColors.Background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = ElderDimens.ScreenPadding, vertical = 28.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ElderDimens.LargeSpacing),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "长辈掌上助手",
                    style = MaterialTheme.typography.displaySmall,
                    color = ElderColors.Primary,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "请点击选择您在这台手机上的使用身份",
                    style = MaterialTheme.typography.bodyLarge,
                    color = ElderColors.TextSecondary,
                )
            }

            ElderActionCard(
                title = "我是长辈（使用助手）",
                subtitle = "开启超大字极简桌面、语音一步步教操作、自动防诈骗提醒",
                onClick = onSelectElder,
                containerColor = ElderColors.SafeGreenContainer,
                borderColor = ElderColors.SafeGreen,
                titleColor = ElderColors.SafeGreen,
            )

            ElderActionCard(
                title = "我是家人（守护长辈）",
                subtitle = "扫码绑定长辈手机、实时收反诈预警、远程帮缴水电燃气费",
                onClick = onSelectFamily,
                containerColor = ElderColors.PrimaryContainer,
                borderColor = ElderColors.Primary,
                titleColor = ElderColors.Primary,
            )

            Spacer(modifier = Modifier.height(8.dp))

            ElderPrimaryButton(
                text = "联调与隐私检测",
                onClick = onOpenDiagnostics,
                containerColor = ElderColors.SurfaceVariant,
                contentColor = ElderColors.TextPrimary,
            )
        }
    }
}
