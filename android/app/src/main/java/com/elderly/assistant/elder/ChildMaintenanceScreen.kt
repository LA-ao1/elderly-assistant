package com.elderly.assistant.elder

import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderPrimaryButton
import com.elderly.assistant.core.ui.ElderTopBar
import com.elderly.assistant.core.ui.debouncedClickable
import kotlinx.coroutines.launch

/**
 * 4-digit child maintenance PIN dialog (spec §3.1.4, ticket 005).
 */
@Composable
fun GuardPinVerifyDialog(
    pinManager: ElderGuardPinManager,
    onVerified: () -> Unit,
    onDismiss: () -> Unit,
) {
    var pinInput by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
            color = ElderColors.Background,
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = "儿女维护验证",
                    style = MaterialTheme.typography.headlineMedium,
                    color = ElderColors.TextPrimary,
                )
                Text(
                    text = "请输入 4 位数字维护 PIN 码（可在家人端“看护管理”查看，默认 1234）。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ElderColors.TextSecondary,
                )

                OutlinedTextField(
                    value = pinInput,
                    onValueChange = { raw ->
                        pinInput = raw.filter { it.isDigit() }.take(ElderGuardPinManager.PIN_LENGTH)
                        errorMsg = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("4 位数字 PIN", style = MaterialTheme.typography.bodyMedium) },
                    textStyle = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                )

                if (errorMsg != null) {
                    Text(
                        text = errorMsg!!,
                        style = MaterialTheme.typography.bodyLarge,
                        color = ElderColors.AlertRed,
                    )
                }

                ElderPrimaryButton(
                    text = "确认进入维护页",
                    onClick = {
                        when (val result = pinManager.verify(pinInput)) {
                            is PinVerifyResult.Success -> onVerified()
                            is PinVerifyResult.WrongPin -> {
                                pinInput = ""
                                errorMsg = "PIN 码错误，还可尝试 ${result.remainingAttempts} 次"
                            }
                            is PinVerifyResult.LockedOut -> {
                                pinInput = ""
                                errorMsg = "连续输错 3 次，已锁定，请 ${result.remainingSeconds} 秒后再试"
                            }
                        }
                    },
                    enabled = pinInput.length == ElderGuardPinManager.PIN_LENGTH,
                    containerColor = ElderColors.Primary,
                )

                ElderPrimaryButton(
                    text = "取消",
                    onClick = onDismiss,
                    containerColor = ElderColors.TextSecondary,
                )
            }
        }
    }
}

private data class InstalledAppEntry(
    val label: String,
    val packageName: String,
)

/**
 * Hidden child maintenance portal (spec §3.1.4, ticket 005):
 * - 7-item permission wizard
 * - Temporarily switch back to original system launcher
 * - Browse & launch all installed apps
 * - Configure server URL & test connectivity
 * - Unbind care relationship / reset role / open diagnostics
 */
@Composable
fun ChildMaintenanceScreen(
    container: AppContainer,
    onOpenPermissionWizard: () -> Unit,
    onOpenBindScreen: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onResetRole: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = container.sessionStore

    var serverUrl by remember { mutableStateOf(session.serverBaseUrl) }
    var emergencyPhone by remember { mutableStateOf(session.emergencyPhone.orEmpty()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var showAllApps by remember { mutableStateOf(false) }
    var showUnbindConfirm by remember { mutableStateOf(false) }

    if (showAllApps) {
        AllInstalledAppsScreen(
            onBack = { showAllApps = false },
        )
        return
    }

    if (showUnbindConfirm) {
        AlertDialog(
            onDismissRequest = { showUnbindConfirm = false },
            title = { Text("确认解除看护绑定？", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    "解除后将清除本机绑定的家庭 Token，需要重新扫码配对后才能同步预警和缴费单。",
                    style = MaterialTheme.typography.bodyLarge,
                )
            },
            confirmButton = {
                ElderPrimaryButton(
                    text = "确认解除",
                    onClick = {
                        showUnbindConfirm = false
                        session.clearAuth(keepDeviceUuid = true)
                        onOpenBindScreen()
                    },
                    containerColor = ElderColors.AlertRed,
                )
            },
            dismissButton = {
                ElderPrimaryButton(
                    text = "先不解除",
                    onClick = { showUnbindConfirm = false },
                    containerColor = ElderColors.Primary,
                )
            },
        )
    }

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = { ElderTopBar(title = "儿女维护中心", onBack = onBack) },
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
                shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                colors = CardDefaults.cardColors(containerColor = ElderColors.PrimaryContainer),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "当前家庭：${session.familyName ?: "未绑定"}",
                        style = MaterialTheme.typography.titleMedium,
                        color = ElderColors.Primary,
                    )
                    Text(
                        text = "设备标识：${session.getOrCreateDeviceUuid().take(12)}…",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "维护 PIN：${session.guardPin} | 紧急电话：${session.emergencyPhone ?: "未设置"}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            if (statusMessage != null) {
                Text(
                    text = statusMessage!!,
                    style = MaterialTheme.typography.bodyLarge,
                    color = ElderColors.SafeGreen,
                )
            }

            ElderPrimaryButton(
                text = "7 项权限体检向导",
                onClick = onOpenPermissionWizard,
                containerColor = ElderColors.SafeGreen,
            )

            ElderPrimaryButton(
                text = "查看全部已装 App",
                onClick = { showAllApps = true },
                containerColor = ElderColors.Primary,
            )

            ElderPrimaryButton(
                text = "临时切回系统原桌面",
                onClick = {
                    // Disable LauncherActivity temporarily and open system Home selector / Home.
                    container.launcherComponentManager.disableLauncher()
                    val homeSettings = Intent(Settings.ACTION_HOME_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    val launched = runCatching { context.startActivity(homeSettings) }.isSuccess
                    if (!launched) {
                        val homeIntent = Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_HOME)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(homeIntent) }
                    }
                    statusMessage = "已临时切回系统原桌面。下次点击应用图标打开本助手会自动恢复极简桌面组件。"
                },
                containerColor = ElderColors.GuideOrange,
            )

            // Server URL & Emergency Phone config card.
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                border = BorderStroke(2.dp, ElderColors.Border),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "服务器地址与紧急联系电话",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("服务端地址", style = MaterialTheme.typography.bodyMedium) },
                        textStyle = MaterialTheme.typography.bodyLarge,
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = emergencyPhone,
                        onValueChange = { emergencyPhone = it.filter { c -> c.isDigit() || c == '+' || c == '-' }.take(20) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("儿女紧急联系电话（一键呼叫用）", style = MaterialTheme.typography.bodyMedium) },
                        textStyle = MaterialTheme.typography.bodyLarge,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        singleLine = true,
                    )
                    ElderPrimaryButton(
                        text = "保存配置并测试连接",
                        onClick = {
                            if (serverUrl.isNotBlank()) {
                                session.serverBaseUrl = serverUrl.trim()
                            }
                            session.emergencyPhone = emergencyPhone.trim().takeIf { it.isNotEmpty() }
                            scope.launch {
                                when (val res = safeApiCall { container.apiService.health() }) {
                                    is ApiResult.Success -> {
                                        statusMessage = "配置已保存，服务端连通正常（${res.data.status}）"
                                    }
                                    is ApiResult.ApiError -> {
                                        statusMessage = "配置已保存，服务端返回异常：${res.message}"
                                    }
                                    is ApiResult.NetworkError -> {
                                        statusMessage = "配置已保存，当前无法连接服务端：${res.message}"
                                    }
                                }
                            }
                        },
                        containerColor = ElderColors.Primary,
                    )
                }
            }

            ElderPrimaryButton(
                text = "联调与隐私自检（001/007）",
                onClick = onOpenDiagnostics,
                containerColor = ElderColors.TextSecondary,
            )

            if (session.isBoundAsElder()) {
                ElderPrimaryButton(
                    text = "解除看护绑定",
                    onClick = { showUnbindConfirm = true },
                    containerColor = ElderColors.AlertRed,
                )
            } else {
                ElderPrimaryButton(
                    text = "前往扫码绑定家人",
                    onClick = onOpenBindScreen,
                    containerColor = ElderColors.SafeGreen,
                )
            }

            ElderPrimaryButton(
                text = "切换使用角色（老人端/家人端）",
                onClick = onResetRole,
                containerColor = ElderColors.AlertRed,
            )
        }
    }
}

@Composable
private fun AllInstalledAppsScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }

    val installedApps = remember(context) {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = info.loadLabel(pm)?.toString().orEmpty().ifBlank { pkg }
                InstalledAppEntry(label = label, packageName = pkg)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label }
    }

    val filtered = remember(installedApps, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) installedApps else installedApps.filter {
            it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = { ElderTopBar(title = "全部已装应用（${installedApps.size}）", onBack = onBack) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(ElderDimens.ScreenPadding)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("搜索应用名称或包名", style = MaterialTheme.typography.bodyMedium) },
                textStyle = MaterialTheme.typography.bodyLarge,
                singleLine = true,
            )

            filtered.forEach { app ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = ElderDimens.MinTouchTarget)
                        .debouncedClickable(role = Role.Button) {
                            val launch = context.packageManager.getLaunchIntentForPackage(app.packageName)
                            if (launch != null) {
                                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                runCatching { context.startActivity(launch) }
                            }
                        },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                    border = BorderStroke(1.dp, ElderColors.Border),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = app.label,
                                style = MaterialTheme.typography.titleMedium,
                                color = ElderColors.TextPrimary,
                            )
                            Text(
                                text = app.packageName,
                                style = MaterialTheme.typography.bodySmall,
                                color = ElderColors.TextSecondary,
                            )
                        }
                        Text(
                            text = "打开",
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                            color = ElderColors.Primary,
                        )
                    }
                }
            }
        }
    }
}
