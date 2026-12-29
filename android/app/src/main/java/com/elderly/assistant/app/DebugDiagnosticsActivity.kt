package com.elderly.assistant.app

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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.HeartbeatRequest
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderPrimaryButton
import com.elderly.assistant.core.ui.ElderTheme
import com.elderly.assistant.core.ui.ElderTopBar
import kotlinx.coroutines.launch

/**
 * Diagnostics activity satisfying Ticket 001 (server connectivity & server_time check)
 * and Ticket 007 (live TextRedactor before/after demo & SensitivePageGuard circuit-breaker state).
 */
class DebugDiagnosticsActivity : ComponentActivity() {

    private val container: AppContainer
        get() = (application as ElderlyApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ElderTheme {
                DebugDiagnosticsScreen(
                    container = container,
                    onBack = { finish() },
                )
            }
        }
    }
}

@Composable
private fun DebugDiagnosticsScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var serverUrl by remember { mutableStateOf(container.sessionStore.serverBaseUrl) }
    var serverResult by remember { mutableStateOf("尚未测试服务端连接") }
    var sampleText by remember {
        mutableStateOf("公检法通知：请把手机13812345678、身份证11010119550101123X和卡号6222020200012345678发来，验证码：849201")
    }
    val breakerState by container.privacyCircuitBreaker.state.collectAsState()
    val redactedPreview = remember(sampleText) { container.textRedactor.redact(sampleText) }

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = { ElderTopBar(title = "联调与隐私检测", onBack = onBack) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(ElderDimens.ScreenPadding)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ElderDimens.StandardSpacing),
        ) {
            // Section 1: Ticket 001 Server Connectivity & server_time
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "1. 服务端骨架贯通（001）",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        label = { Text("服务端地址", style = MaterialTheme.typography.bodyMedium) },
                        textStyle = MaterialTheme.typography.bodyMedium,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ElderPrimaryButton(
                        text = "测服务端",
                        onClick = {
                            container.sessionStore.serverBaseUrl = serverUrl
                            serverResult = "正在请求服务端…"
                            scope.launch {
                                val health = safeApiCall { container.apiService.health() }
                                val heartbeat = safeApiCall {
                                    container.apiService.sendHeartbeat(HeartbeatRequest(adsBlockedDelta = 0))
                                }
                                serverResult = buildString {
                                    when (health) {
                                        is ApiResult.Success -> appendLine("Health 成功：server_time=${health.data.serverTime}")
                                        is ApiResult.ApiError -> appendLine("Health 业务错误：code=${health.code} ${health.message}")
                                        is ApiResult.NetworkError -> appendLine("Health 网络异常：${health.message}")
                                    }
                                    when (heartbeat) {
                                        is ApiResult.Success -> append("Heartbeat 成功：server_time=${heartbeat.data.serverTime}, rules=v${heartbeat.data.latestRuleVersion}")
                                        is ApiResult.ApiError -> append("Heartbeat 状态：code=${heartbeat.code} (${heartbeat.message})")
                                        is ApiResult.NetworkError -> append("Heartbeat 网络异常：${heartbeat.message}")
                                    }
                                }
                            }
                        },
                    )
                    Text(
                        text = serverResult,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ElderColors.Primary,
                    )
                }
            }

            // Section 2: Ticket 007 TextRedactor Before/After
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "2. 上传前隐私脱敏演示（007）",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    OutlinedTextField(
                        value = sampleText,
                        onValueChange = { sampleText = it },
                        label = { Text("原始文本", style = MaterialTheme.typography.bodyMedium) },
                        textStyle = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "脱敏结果：$redactedPreview",
                        style = MaterialTheme.typography.bodyLarge,
                        color = ElderColors.SafeGreen,
                    )
                }
            }

            // Section 3: Ticket 007 SensitivePageGuard Circuit Breaker
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (breakerState.active) {
                        ElderColors.AlertRedContainer
                    } else {
                        ElderColors.SafeGreenContainer
                    },
                ),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "3. 敏感页面零采集熔断（007）",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = if (breakerState.active) {
                            "状态：已熔断（禁止读屏 / 禁止截屏 / 禁止自动点击）\n原因：${breakerState.reason} (${breakerState.matchedRule})"
                        } else {
                            "状态：正常监测（允许读屏 / 截屏 / 广告跳过）"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (breakerState.active) ElderColors.AlertRed else ElderColors.SafeGreen,
                    )
                    ElderPrimaryButton(
                        text = "模拟进入微信支付密码页",
                        onClick = {
                            container.sensitivePageGuard.inspectAndUpdateCircuitBreaker(
                                packageName = "com.tencent.mm",
                                activityOrClassName = "com.tencent.mm.plugin.wallet.pay.ui.WalletPayUI",
                                visibleTexts = listOf("请输入支付密码"),
                            )
                        },
                        containerColor = ElderColors.AlertRed,
                    )
                    ElderPrimaryButton(
                        text = "模拟回到普通微信聊天页",
                        onClick = {
                            container.sensitivePageGuard.inspectAndUpdateCircuitBreaker(
                                packageName = "com.tencent.mm",
                                activityOrClassName = "com.tencent.mm.ui.LauncherUI",
                                visibleTexts = listOf("微信", "聊天"),
                            )
                        },
                        containerColor = ElderColors.SafeGreen,
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
