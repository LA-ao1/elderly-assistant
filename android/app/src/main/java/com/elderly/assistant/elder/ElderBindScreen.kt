package com.elderly.assistant.elder

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.ElderBindRequest
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderPrimaryButton
import com.elderly.assistant.core.ui.ElderTopBar
import com.elderly.assistant.core.ui.QrCodeHelper
import kotlinx.coroutines.launch

/**
 * Elder care-binding screen (spec §3.1.2, ticket 004):
 * - No registration / no password for elders
 * - Supports live QR scan or manual 6-char bind code
 * - Persists elder_device_token, family_id, family_name, guard_pin, emergency_phone
 * - Guides into the 7-item Permission Wizard upon success
 */
@Composable
fun ElderBindScreen(
    container: AppContainer,
    onBindCompleted: () -> Unit,
    onSkipOffline: () -> Unit,
    onResetRole: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val session = container.sessionStore

    var codeInput by remember { mutableStateOf("") }
    var serverUrlInput by remember { mutableStateOf(session.serverBaseUrl) }
    var showServerConfig by remember { mutableStateOf(false) }
    var showQrScanner by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var boundSuccessFamily by remember { mutableStateOf<String?>(null) }

    fun submitBind(rawCode: String) {
        val extracted = QrCodeHelper.extractBindCode(rawCode)
        if (extracted == null) {
            errorMessage = "请输入 6 位字母或数字绑定码"
            return
        }
        if (isSubmitting) return
        isSubmitting = true
        errorMessage = null

        val trimmedUrl = serverUrlInput.trim()
        if (trimmedUrl.isNotEmpty()) {
            session.serverBaseUrl = trimmedUrl
        }

        scope.launch {
            val deviceUuid = session.getOrCreateDeviceUuid()
            val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            val result = safeApiCall {
                container.apiService.bindElderDevice(
                    ElderBindRequest(
                        code = extracted,
                        deviceUuid = deviceUuid,
                        deviceModel = model,
                    ),
                )
            }
            isSubmitting = false
            when (result) {
                is ApiResult.Success -> {
                    val data = result.data
                    session.elderDeviceToken = data.elderDeviceToken
                    session.familyId = data.familyId
                    session.familyName = data.familyName
                    session.guardPin = data.guardPin
                    if (!data.emergencyPhone.isNullOrBlank()) {
                        session.emergencyPhone = data.emergencyPhone
                    }
                    boundSuccessFamily = data.familyName
                    // Immediately sync latest fraud rules & flush any queued offline alerts after binding.
                    scope.launch {
                        runCatching { container.fraudDetector?.syncRulesIfNeeded(true) }
                        runCatching { container.fraudDetector?.flushOfflineAlerts() }
                    }
                    container.ttsManager.speak(
                        "已成功绑定${data.familyName}，接下来请由儿女帮您开启手机权限",
                        interrupt = true,
                    )
                }
                is ApiResult.ApiError -> {
                    errorMessage = "绑定失败：${result.message}（错误码 ${result.code}）"
                }
                is ApiResult.NetworkError -> {
                    errorMessage = "连接服务器失败，请检查网络或服务器地址：${result.message}"
                }
            }
        }
    }

    if (showQrScanner) {
        QrScannerDialog(
            onCodeScanned = { code ->
                showQrScanner = false
                codeInput = code
                submitBind(code)
            },
            onDismiss = { showQrScanner = false },
        )
    }

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = { ElderTopBar(title = "扫码绑定家人") },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(ElderDimens.ScreenPadding)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ElderDimens.StandardSpacing),
        ) {
            if (boundSuccessFamily != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                    colors = CardDefaults.cardColors(containerColor = ElderColors.SafeGreenContainer),
                    border = BorderStroke(3.dp, ElderColors.SafeGreen),
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "绑定成功！",
                            style = MaterialTheme.typography.headlineLarge,
                            color = ElderColors.SafeGreen,
                        )
                        Text(
                            text = "已加入家庭：${boundSuccessFamily}",
                            style = MaterialTheme.typography.titleMedium,
                            color = ElderColors.TextPrimary,
                        )
                        Text(
                            text = "紧急联系电话：${session.emergencyPhone ?: "暂未设置"}\n儿女维护 PIN 码已同步保存。",
                            style = MaterialTheme.typography.bodyLarge,
                            color = ElderColors.TextSecondary,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        ElderPrimaryButton(
                            text = "下一步：7 项权限体检",
                            onClick = onBindCompleted,
                            containerColor = ElderColors.SafeGreen,
                        )
                    }
                }
                return@Column
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                colors = CardDefaults.cardColors(containerColor = ElderColors.PrimaryContainer),
                border = BorderStroke(2.dp, ElderColors.Primary),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "儿女代配 · 免注册免密码",
                        style = MaterialTheme.typography.titleMedium,
                        color = ElderColors.Primary,
                    )
                    Text(
                        text = "请在家人手机打开“看护管理”生成二维码，再用本机扫码或输入 6 位绑定短码即可完成配对。",
                        style = MaterialTheme.typography.bodyLarge,
                        color = ElderColors.TextPrimary,
                    )
                }
            }

            ElderPrimaryButton(
                text = "扫一扫家人二维码",
                onClick = { showQrScanner = true },
                enabled = !isSubmitting,
                containerColor = ElderColors.SafeGreen,
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                border = BorderStroke(2.dp, ElderColors.Border),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "或者手动输入 6 位绑定短码",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    OutlinedTextField(
                        value = codeInput,
                        onValueChange = { raw ->
                            codeInput = raw.trim().take(6).uppercase()
                            errorMessage = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("6 位绑定短码", style = MaterialTheme.typography.bodyMedium) },
                        placeholder = { Text("例如 8A3K92", style = MaterialTheme.typography.bodyLarge) },
                        textStyle = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                        singleLine = true,
                    )

                    if (errorMessage != null) {
                        Text(
                            text = errorMessage!!,
                            style = MaterialTheme.typography.bodyLarge,
                            color = ElderColors.AlertRed,
                        )
                    }

                    ElderPrimaryButton(
                        text = if (isSubmitting) "正在绑定…" else "确认绑定",
                        onClick = { submitBind(codeInput) },
                        enabled = !isSubmitting && codeInput.length == 6,
                        containerColor = ElderColors.Primary,
                    )
                }
            }

            if (showServerConfig) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                    colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                    border = BorderStroke(1.dp, ElderColors.Border),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "服务器地址（局域网联调用）",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        OutlinedTextField(
                            value = serverUrlInput,
                            onValueChange = { serverUrlInput = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge,
                        )
                        ElderPrimaryButton(
                            text = "保存服务器地址",
                            onClick = {
                                session.serverBaseUrl = serverUrlInput
                                showServerConfig = false
                            },
                            containerColor = ElderColors.Primary,
                        )
                    }
                }
            } else {
                ElderPrimaryButton(
                    text = "设置服务器地址",
                    onClick = { showServerConfig = true },
                    containerColor = ElderColors.TextSecondary,
                )
            }

            ElderPrimaryButton(
                text = "暂不绑定，先进入离线桌面",
                onClick = onSkipOffline,
                containerColor = ElderColors.GuideOrange,
            )

            ElderPrimaryButton(
                text = "返回重新选择角色",
                onClick = onResetRole,
                containerColor = ElderColors.AlertRed,
            )
        }
    }
}
