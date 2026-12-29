package com.elderly.assistant.elder

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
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
 * Minimalist Elder Launcher Activity.
 *
 * CRITICAL RED LINE: Declared with `android:enabled="false"` in AndroidManifest.xml and enabled
 * dynamically ONLY when the user selects the ELDER role.
 * Intercepts Back press on home screen per spec §3.2.1 so the elder cannot accidentally exit the launcher.
 */
class LauncherActivity : ComponentActivity() {

    private val container: AppContainer
        get() = (application as ElderlyApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Spec §3.2.1: Home Launcher intercepts Back key so elder stays on home screen.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // Intentionally consumed on root launcher screen.
                }
            },
        )

        setContent {
            ElderTheme {
                val customProvider = container.elderHomeScreenProvider
                if (customProvider != null) {
                    customProvider.Content(
                        container = container,
                        onOpenDiagnostics = ::openDiagnostics,
                        onResetRole = ::resetRoleAndReturn,
                    )
                } else {
                    DefaultElderHomeStubScreen(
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
private fun DefaultElderHomeStubScreen(
    container: AppContainer,
    onOpenDiagnostics: () -> Unit,
    onResetRole: () -> Unit,
) {
    val session = container.sessionStore
    val deviceUuid = session.getOrCreateDeviceUuid()
    val isBound = session.isBoundAsElder()

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = { ElderTopBar(title = "长辈极简桌面") },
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
                colors = CardDefaults.cardColors(containerColor = ElderColors.SafeGreenContainer),
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = "安全守护已就绪",
                        style = MaterialTheme.typography.titleMedium,
                        color = ElderColors.SafeGreen,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (isBound) {
                            "已绑定家庭：${session.familyName ?: "我的家"}"
                        } else {
                            "尚未扫码绑定家人，请由儿女协助完成配对"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "设备标识：${deviceUuid.take(8)}… | 已拦截广告 ${session.adsBlockedCount} 次",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            ElderPrimaryButton(
                text = "联调与隐私检测（001/007）",
                onClick = onOpenDiagnostics,
                containerColor = ElderColors.Primary,
            )

            ElderPrimaryButton(
                text = "重新选择角色（儿女调试用）",
                onClick = onResetRole,
                containerColor = ElderColors.GuideOrange,
            )
        }
    }
}
