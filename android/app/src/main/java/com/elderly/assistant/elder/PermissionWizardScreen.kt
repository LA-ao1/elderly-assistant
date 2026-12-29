package com.elderly.assistant.elder

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderPrimaryButton
import com.elderly.assistant.core.ui.ElderTopBar

/**
 * 7-item child-assisted permission checklist wizard (spec §3.1.3, ticket 005).
 * Automatically refreshes all 7 permission states whenever returning from system settings.
 */
@Composable
fun PermissionWizardScreen(
    onFinished: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var statuses by remember { mutableStateOf(ElderPermissionChecker.inspectAll(context)) }
    var feedbackBanner by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        statuses = ElderPermissionChecker.inspectAll(context)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val roleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        refresh()
    }

    val smsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refresh()
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        refresh()
    }

    val readyCount = statuses.count { it.granted }
    val requiredReady = statuses.filter { it.item.required }.all { it.granted }

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = {
            ElderTopBar(
                title = "7 项权限体检向导",
                onBack = onBack,
            )
        },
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
                colors = CardDefaults.cardColors(
                    containerColor = if (requiredReady) ElderColors.SafeGreenContainer else ElderColors.GuideContainer,
                ),
                border = BorderStroke(
                    2.dp,
                    if (requiredReady) ElderColors.SafeGreen else ElderColors.GuideOrange,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "已就绪 $readyCount / ${statuses.size} 项",
                        style = MaterialTheme.typography.titleLarge,
                        color = if (requiredReady) ElderColors.SafeGreen else ElderColors.GuideOrange,
                    )
                    Text(
                        text = if (requiredReady) {
                            "所有必需权限已开启！请确认国产手机已在多任务列表将本应用加锁。"
                        } else {
                            "请按顺序将下方红色“去开启”项逐一打开，开启完成后返回本页会自动变绿。"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }

            if (feedbackBanner != null) {
                Text(
                    text = feedbackBanner!!,
                    style = MaterialTheme.typography.bodyLarge,
                    color = ElderColors.Primary,
                )
            }

            statuses.forEachIndexed { idx, detail ->
                PermissionCheckCard(
                    index = idx + 1,
                    detail = detail,
                    onAction = {
                        feedbackBanner = null
                        when (detail.item) {
                            PermissionCheckItem.ANDROID_13_RESTRICTED_SETTINGS -> {
                                runCatching {
                                    context.startActivity(ElderPermissionChecker.createAppDetailsIntent(context))
                                }.onFailure {
                                    feedbackBanner = "无法打开应用详情，请前往系统设置手动开启受限设置"
                                }
                            }
                            PermissionCheckItem.ACCESSIBILITY_SERVICE -> {
                                runCatching {
                                    context.startActivity(ElderPermissionChecker.createAccessibilitySettingsIntent())
                                }.onFailure {
                                    feedbackBanner = "无法跳转无障碍设置，请前往系统设置 → 无障碍"
                                }
                            }
                            PermissionCheckItem.DEFAULT_HOME_LAUNCHER -> {
                                val intent = ElderPermissionChecker.createHomeRoleIntent(context)
                                runCatching {
                                    if (intent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK != 0) {
                                        context.startActivity(intent)
                                    } else {
                                        roleLauncher.launch(intent)
                                    }
                                }.onFailure {
                                    feedbackBanner = "请前往系统设置 → 默认应用 → 主屏幕应用设为本助手"
                                }
                            }
                            PermissionCheckItem.CALL_SCREENING_ROLE -> {
                                val intent = ElderPermissionChecker.createCallScreeningRoleIntent(context)
                                if (intent != null) {
                                    runCatching { roleLauncher.launch(intent) }.onFailure {
                                        feedbackBanner = "当前系统不支持来电拦截角色弹窗，可在默认应用中手动设置"
                                    }
                                } else {
                                    feedbackBanner = "当前设备暂不支持默认来电筛选角色"
                                }
                            }
                            PermissionCheckItem.SMS_PERMISSION -> {
                                smsPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.RECEIVE_SMS,
                                        Manifest.permission.READ_SMS,
                                    ),
                                )
                            }
                            PermissionCheckItem.MICROPHONE_PERMISSION -> {
                                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                            PermissionCheckItem.BATTERY_OPTIMIZATION -> {
                                runCatching {
                                    context.startActivity(ElderPermissionChecker.createBatteryOptimizationIntent(context))
                                }.onFailure {
                                    ElderPermissionChecker.openRomAutoStartSettings(context)
                                }
                            }
                        }
                    },
                    onOpenRomAutoStart = if (detail.item == PermissionCheckItem.BATTERY_OPTIMIZATION) {
                        {
                            val ok = ElderPermissionChecker.openRomAutoStartSettings(context)
                            if (!ok) {
                                feedbackBanner = "请到手机管家/应用信息中允许本应用自启动与后台运行"
                            }
                        }
                    } else {
                        null
                    },
                )
            }

            ElderPrimaryButton(
                text = "重新检测权限状态",
                onClick = { refresh() },
                containerColor = ElderColors.Primary,
            )

            ElderPrimaryButton(
                text = if (requiredReady) "完成体检，进入极简桌面" else "先进入极简桌面（可随时维护再开）",
                onClick = onFinished,
                containerColor = ElderColors.SafeGreen,
            )
        }
    }
}

@Composable
private fun PermissionCheckCard(
    index: Int,
    detail: PermissionStatusDetail,
    onAction: () -> Unit,
    onOpenRomAutoStart: (() -> Unit)? = null,
) {
    val borderColor = if (detail.granted) ElderColors.SafeGreen else ElderColors.AlertRed
    val containerColor = if (detail.granted) ElderColors.SafeGreenContainer else ElderColors.Surface

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(2.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "$index. ${detail.item.title}",
                    style = MaterialTheme.typography.titleMedium,
                    color = ElderColors.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (detail.granted) ElderColors.SafeGreen else ElderColors.AlertRed,
                ) {
                    Text(
                        text = if (detail.granted) "✓ 已就绪" else if (detail.item.required) "必需" else "推荐",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = ElderColors.OnPrimary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            Text(
                text = detail.guideSteps,
                style = MaterialTheme.typography.bodyMedium,
                color = ElderColors.TextSecondary,
            )

            if (!detail.granted) {
                ElderPrimaryButton(
                    text = detail.actionLabel,
                    onClick = onAction,
                    containerColor = ElderColors.AlertRed,
                )
            }

            if (onOpenRomAutoStart != null) {
                ElderPrimaryButton(
                    text = "国产 ROM 自启动 / 后台保活指引",
                    onClick = onOpenRomAutoStart,
                    containerColor = ElderColors.GuideOrange,
                )
            }
        }
    }
}
