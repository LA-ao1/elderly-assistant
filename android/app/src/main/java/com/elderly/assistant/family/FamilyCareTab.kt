package com.elderly.assistant.family

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.BindCodeRequest
import com.elderly.assistant.core.network.BindCodeResponse
import com.elderly.assistant.core.network.ElderDeviceDto
import com.elderly.assistant.core.network.UpdateGuardPinRequest
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.QrCodeHelper
import com.elderly.assistant.elder.ElderGuardPinManager
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Family Care Management Tab (spec §3.1.2, §3.7, ticket 004):
 * - Displays bound elder devices with online heartbeat status and ads/alerts stats
 * - Generates 6-char bind code + ZXing QR code bitmap
 * - Views & updates 4-digit desktop guard PIN (PATCH /family/guard-pin)
 * - Unbinds elder devices (DELETE /family/devices/:id)
 */
@Composable
fun FamilyCareTab(
    container: AppContainer,
    state: FamilyWorkspaceState,
    stateStore: FamilySyncStateStore,
    onRefresh: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onLogout: () -> Unit,
    onResetRole: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val session = container.sessionStore

    var elderNicknameInput by remember { mutableStateOf("长辈") }
    var activeBindCode by remember { mutableStateOf<BindCodeResponse?>(null) }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isGeneratingCode by remember { mutableStateOf(false) }

    var showPinDialog by remember { mutableStateOf(false) }
    var newPinInput by remember { mutableStateOf("") }
    var elderPhoneInput by remember { mutableStateOf(session.emergencyPhone.orEmpty()) }
    var unbindCandidate by remember { mutableStateOf<ElderDeviceDto?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val currentGuardPin = state.family?.guardPin ?: session.guardPin
    val totalAdsBlocked = state.devices.sumOf { it.adsBlockedCount }

    if (showPinDialog) {
        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            title = { Text("修改桌面儿女维护 PIN 码", style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("请输入新的 4 位数字 PIN 码（用于老人机长按时钟 5 秒进入维护页）：")
                    OutlinedTextField(
                        value = newPinInput,
                        onValueChange = { raw ->
                            newPinInput = raw.filter { it.isDigit() }.take(ElderGuardPinManager.PIN_LENGTH)
                        },
                        label = { Text("4 位数字 PIN") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = ElderGuardPinManager.isValidPinFormat(newPinInput),
                    onClick = {
                        val candidate = newPinInput
                        showPinDialog = false
                        scope.launch {
                            when (val res = safeApiCall {
                                container.apiService.updateGuardPin(UpdateGuardPinRequest(candidate))
                            }) {
                                is ApiResult.Success -> {
                                    session.guardPin = res.data.guardPin
                                    stateStore.updateGuardPin(res.data.guardPin)
                                    feedback = "维护 PIN 码已更新为 ${res.data.guardPin}"
                                }
                                is ApiResult.ApiError -> feedback = "修改失败：${res.message}"
                                is ApiResult.NetworkError -> feedback = "网络异常，请稍后重试"
                            }
                        }
                    },
                ) {
                    Text("保存新 PIN")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showPinDialog = false }) { Text("取消") }
            },
        )
    }

    if (unbindCandidate != null) {
        val target = unbindCandidate!!
        AlertDialog(
            onDismissRequest = { unbindCandidate = null },
            title = { Text("确认解绑设备？", style = MaterialTheme.typography.titleMedium) },
            text = {
                Text("解绑「${target.elderNickname}」（${target.deviceModel ?: target.id.take(8)}）后，该设备将无法继续同步预警与账单。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        unbindCandidate = null
                        scope.launch {
                            when (val res = safeApiCall { container.apiService.unbindDevice(target.id) }) {
                                is ApiResult.Success -> {
                                    stateStore.removeDevice(target.id)
                                    feedback = "已解绑设备：${target.elderNickname}"
                                }
                                is ApiResult.ApiError -> feedback = "解绑失败：${res.message}"
                                is ApiResult.NetworkError -> feedback = "网络异常，请稍后重试"
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ElderColors.AlertRed),
                ) {
                    Text("确认解绑")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { unbindCandidate = null }) { Text("取消") }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Overview stats card.
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
            colors = CardDefaults.cardColors(containerColor = ElderColors.PrimaryContainer),
            border = BorderStroke(1.5.dp, ElderColors.Primary),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = state.family?.name ?: session.familyName ?: "我的家庭",
                        style = MaterialTheme.typography.titleLarge,
                        color = ElderColors.Primary,
                    )
                    SyncStatusBadge(mode = state.connectionMode)
                }
                Text(
                    text = "累计拦截广告 $totalAdsBlocked 次 · 未处理预警 ${state.unreadAlertsCount} 条 · 待代缴账单 ${state.pendingBillsCount} 笔",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ElderColors.TextPrimary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "桌面儿女维护 PIN：$currentGuardPin",
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                    )
                    OutlinedButton(onClick = {
                        newPinInput = currentGuardPin
                        showPinDialog = true
                    }) {
                        Text("修改 PIN")
                    }
                }
            }
        }

        if (feedback != null) {
            Text(
                text = feedback!!,
                style = MaterialTheme.typography.bodyMedium,
                color = ElderColors.SafeGreen,
            )
        }

        // Bind new elder device QR & 6-char code card.
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
            colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
            border = BorderStroke(1.5.dp, ElderColors.SafeGreen),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "绑定新长辈设备（扫码免注册）",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = elderNicknameInput,
                    onValueChange = { elderNicknameInput = it.take(16) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("长辈称呼（如：妈妈、爷爷）") },
                    singleLine = true,
                )
                Button(
                    onClick = {
                        if (isGeneratingCode) return@Button
                        isGeneratingCode = true
                        feedback = null
                        scope.launch {
                            val res = safeApiCall {
                                container.apiService.createBindCode(
                                    BindCodeRequest(elderNicknameInput.trim().ifEmpty { "长辈" }),
                                )
                            }
                            isGeneratingCode = false
                            when (res) {
                                is ApiResult.Success -> {
                                    activeBindCode = res.data
                                    qrBitmap = runCatching {
                                        QrCodeHelper.generateQrBitmap(res.data.qrPayload, sizePx = 520)
                                    }.getOrNull()
                                }
                                is ApiResult.ApiError -> feedback = "生成绑定码失败：${res.message}"
                                is ApiResult.NetworkError -> feedback = "网络异常，请稍后重试"
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = ElderColors.SafeGreen),
                ) {
                    Text(if (isGeneratingCode) "正在生成…" else "生成 6 位绑定码与二维码")
                }

                val codeObj = activeBindCode
                if (codeObj != null) {
                    qrBitmap?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "长辈绑定二维码",
                            modifier = Modifier.size(220.dp),
                        )
                    }
                    Text(
                        text = "6 位短码：${codeObj.code}",
                        style = MaterialTheme.typography.headlineMedium,
                        color = ElderColors.Primary,
                    )
                    val expStr = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(codeObj.expiresAt))
                    Text(
                        text = "15 分钟内有效（至 $expStr），用老人机扫码或手输短码即可完成绑定",
                        style = MaterialTheme.typography.bodySmall,
                        color = ElderColors.TextSecondary,
                    )
                }
            }
        }

        // Bound elder devices list.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "已绑定长辈设备（${state.devices.size}）",
                style = MaterialTheme.typography.titleMedium,
            )
            OutlinedButton(onClick = onRefresh) { Text("刷新状态") }
        }

        if (state.devices.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
            ) {
                Text(
                    text = "暂未绑定长辈设备，点上方按钮生成二维码供长辈扫码配对。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ElderColors.TextSecondary,
                    modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            state.devices.forEach { device ->
                val lastHb = device.lastHeartbeat
                val isOnline = lastHb != null && (System.currentTimeMillis() - lastHb) <= 3 * 60_000L
                val hbText = if (lastHb != null) {
                    SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(Date(lastHb))
                } else {
                    "尚未上报心跳"
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                    border = BorderStroke(1.5.dp, if (isOnline) ElderColors.SafeGreen else ElderColors.Border),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${device.elderNickname}（${device.deviceModel ?: "Android 手机"}）",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (isOnline) ElderColors.SafeGreen else ElderColors.TextSecondary,
                            ) {
                                Text(
                                    text = if (isOnline) "在线" else "离线",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ElderColors.OnPrimary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                        Text(
                            text = "最近心跳：$hbText · 已拦截广告 ${device.adsBlockedCount} 次",
                            style = MaterialTheme.typography.bodySmall,
                            color = ElderColors.TextSecondary,
                        )
                        OutlinedButton(
                            onClick = { unbindCandidate = device },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("解绑该设备", color = ElderColors.AlertRed)
                        }
                    }
                }
            }
        }

        // Elder callback phone setting for Alert Center 1-tap dial.
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
            border = BorderStroke(1.dp, ElderColors.Border),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("长辈联系电话（预警一键回拨用）", style = MaterialTheme.typography.bodyLarge)
                OutlinedTextField(
                    value = elderPhoneInput,
                    onValueChange = { elderPhoneInput = it.filter { c -> c.isDigit() || c == '+' || c == '-' }.take(20) },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("填写长辈手机号") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    singleLine = true,
                )
                OutlinedButton(
                    onClick = {
                        session.emergencyPhone = elderPhoneInput.trim().takeIf { it.isNotEmpty() }
                        feedback = "已保存长辈回拨电话"
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("保存长辈电话")
                }
            }
        }

        OutlinedButton(onClick = onOpenDiagnostics, modifier = Modifier.fillMaxWidth()) {
            Text("联调与隐私自检（001/007）")
        }
        OutlinedButton(onClick = onLogout, modifier = Modifier.fillMaxWidth()) {
            Text("退出家人账号", color = ElderColors.AlertRed)
        }
        OutlinedButton(onClick = onResetRole, modifier = Modifier.fillMaxWidth()) {
            Text("切换角色（长辈端/家人端）", color = ElderColors.GuideOrange)
        }
    }
}

@Composable
fun SyncStatusBadge(mode: SyncConnectionMode) {
    val (label, color) = when (mode) {
        SyncConnectionMode.SSE_CONNECTED -> "SSE 实时守护" to ElderColors.SafeGreen
        SyncConnectionMode.POLLING_FALLBACK -> "5秒轮询保活" to ElderColors.GuideOrange
        SyncConnectionMode.DISCONNECTED -> "连接中…" to ElderColors.TextSecondary
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = color,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = ElderColors.OnPrimary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}
