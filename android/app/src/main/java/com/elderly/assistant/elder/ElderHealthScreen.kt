package com.elderly.assistant.elder

import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderPrimaryButton
import com.elderly.assistant.core.ui.ElderTopBar
import com.elderly.assistant.core.ui.debouncedClickable

/**
 * Local-only P2 Health / Medication Reminder & Daily Check-in screen (spec §3.8, ticket 022).
 * Supports up to 3 fixed daily reminder times via AlarmManager + large "我已吃药" check-in card.
 */
@Composable
fun ElderHealthScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val repo = remember(context) { MedicationRepository(context) }

    var reminders by remember { mutableStateOf(repo.listReminders()) }
    var todayCheckIn by remember { mutableStateOf(repo.getTodayCheckIn()) }
    var newLabel by remember { mutableStateOf("降压药") }
    var newHour by remember { mutableIntStateOf(8) }
    var newMinute by remember { mutableIntStateOf(0) }
    var feedback by remember { mutableStateOf<String?>(null) }

    fun syncAlarms(list: List<MedicationReminder>) {
        reminders = list
        MedicationAlarmScheduler.rescheduleAll(context, list)
    }

    val allCheckedToday = if (reminders.any { it.enabled }) {
        reminders.filter { it.enabled }.all { it.id in todayCheckIn.checkedReminderIds }
    } else {
        MedicationRepository.GENERAL_CHECK_IN_ID in todayCheckIn.checkedReminderIds
    }

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = { ElderTopBar(title = "每日用药提醒", onBack = onBack) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(ElderDimens.ScreenPadding)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ElderDimens.StandardSpacing),
        ) {
            // Daily big check-in card.
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                colors = CardDefaults.cardColors(
                    containerColor = if (allCheckedToday) ElderColors.SafeGreenContainer else ElderColors.GuideContainer,
                ),
                border = BorderStroke(
                    3.dp,
                    if (allCheckedToday) ElderColors.SafeGreen else ElderColors.GuideOrange,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "今日吃药打卡（${todayCheckIn.dateKey}）",
                        style = MaterialTheme.typography.titleLarge,
                        color = ElderColors.TextPrimary,
                    )
                    Text(
                        text = if (allCheckedToday) {
                            "今天已经完成吃药打卡，真棒！"
                        } else {
                            "吃完药后点下面绿色大按钮打个卡，不会重复提醒打扰您。"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    ElderPrimaryButton(
                        text = if (allCheckedToday) "✓ 今日我已吃药" else "我已吃药（点我打卡）",
                        onClick = {
                            todayCheckIn = repo.checkInAllEnabledToday()
                            feedback = "今日用药已打卡记录"
                            container.ttsManager.speak("太好了，今天的吃药打卡已经记下来啦", interrupt = true)
                        },
                        containerColor = ElderColors.SafeGreen,
                    )
                }
            }

            if (feedback != null) {
                Text(
                    text = feedback!!,
                    style = MaterialTheme.typography.bodyLarge,
                    color = ElderColors.Primary,
                )
            }

            Text(
                text = "我的吃药闹钟（${reminders.size} / ${MedicationRepository.MAX_REMINDERS} 组）",
                style = MaterialTheme.typography.titleLarge,
            )

            if (reminders.isEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                ) {
                    Text(
                        text = "还没有设置吃药提醒，在下方添加一个固定时间点吧（最多 3 组，仅保存在本机）。",
                        style = MaterialTheme.typography.bodyLarge,
                        color = ElderColors.TextSecondary,
                        modifier = Modifier.padding(20.dp),
                    )
                }
            } else {
                reminders.forEach { item ->
                    val checked = item.id in todayCheckIn.checkedReminderIds
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                        colors = CardDefaults.cardColors(
                            containerColor = if (checked) ElderColors.SafeGreenContainer else ElderColors.Surface,
                        ),
                        border = BorderStroke(2.dp, if (checked) ElderColors.SafeGreen else ElderColors.Border),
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
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.formattedTime(),
                                        style = MaterialTheme.typography.headlineLarge,
                                        color = ElderColors.Primary,
                                    )
                                    Text(
                                        text = item.label,
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                }
                                Switch(
                                    checked = item.enabled,
                                    onCheckedChange = { enabled ->
                                        syncAlarms(repo.toggleReminder(item.id, enabled))
                                    },
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                ElderPrimaryButton(
                                    text = if (checked) "✓ 已打卡" else "我已吃药",
                                    onClick = {
                                        todayCheckIn = repo.checkIn(item.id)
                                        container.ttsManager.speak("${item.label}已打卡", interrupt = true)
                                    },
                                    modifier = Modifier.weight(1f),
                                    containerColor = ElderColors.SafeGreen,
                                )
                                Surface(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = ElderDimens.MinTouchTarget, minHeight = 72.dp)
                                        .debouncedClickable(role = Role.Button) {
                                            syncAlarms(repo.deleteReminder(item.id))
                                            feedback = "已删除 ${item.formattedTime()} 提醒"
                                        },
                                    shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                                    color = ElderColors.AlertRedContainer,
                                    border = BorderStroke(2.dp, ElderColors.AlertRed),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 20.dp),
                                        verticalArrangement = Arrangement.Center,
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Text(
                                            text = "删除",
                                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                            color = ElderColors.AlertRed,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Add new reminder card (capped at 3).
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                border = BorderStroke(2.dp, ElderColors.Primary),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        text = "添加每日提醒（最多 3 组）",
                        style = MaterialTheme.typography.titleMedium,
                    )

                    OutlinedTextField(
                        value = newLabel,
                        onValueChange = { newLabel = it.take(16) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("提醒名称（如：早饭后吃药）", style = MaterialTheme.typography.bodyMedium) },
                        textStyle = MaterialTheme.typography.bodyLarge,
                        singleLine = true,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TimeStepper(
                            title = "小时",
                            value = newHour,
                            onDecrease = { newHour = (newHour + 23) % 24 },
                            onIncrease = { newHour = (newHour + 1) % 24 },
                            modifier = Modifier.weight(1f),
                        )
                        TimeStepper(
                            title = "分钟",
                            value = newMinute,
                            onDecrease = { newMinute = (newMinute + 55) % 60 },
                            onIncrease = { newMinute = (newMinute + 5) % 60 },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    val limitReached = reminders.size >= MedicationRepository.MAX_REMINDERS
                    ElderPrimaryButton(
                        text = if (limitReached) "已达 3 组上限" else "保存每日闹钟提醒",
                        onClick = {
                            when (val res = repo.addReminder(newLabel, newHour, newMinute)) {
                                is AddReminderResult.Added -> {
                                    syncAlarms(repo.listReminders())
                                    feedback = "已设置每天 ${res.reminder.formattedTime()} ${res.reminder.label}"
                                    container.ttsManager.speak(feedback!!, interrupt = true)
                                }
                                is AddReminderResult.LimitReached -> {
                                    feedback = "最多只能设置 3 组用药提醒，请先删除旧提醒"
                                }
                                is AddReminderResult.InvalidInput -> {
                                    feedback = res.reason
                                }
                            }
                        },
                        enabled = !limitReached,
                        containerColor = ElderColors.Primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeStepper(
    title: String,
    value: Int,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text = title, style = MaterialTheme.typography.bodyMedium)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                modifier = Modifier
                    .defaultMinSize(minWidth = ElderDimens.MinTouchTarget, minHeight = ElderDimens.MinTouchTarget)
                    .debouncedClickable(debounceMillis = 150L, role = Role.Button, onClick = onDecrease),
                shape = RoundedCornerShape(12.dp),
                color = ElderColors.PrimaryContainer,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("－", style = MaterialTheme.typography.titleLarge, color = ElderColors.Primary)
                }
            }
            Text(
                text = value.toString().padStart(2, '0'),
                style = MaterialTheme.typography.headlineMedium,
            )
            Surface(
                modifier = Modifier
                    .defaultMinSize(minWidth = ElderDimens.MinTouchTarget, minHeight = ElderDimens.MinTouchTarget)
                    .debouncedClickable(debounceMillis = 150L, role = Role.Button, onClick = onIncrease),
                shape = RoundedCornerShape(12.dp),
                color = ElderColors.PrimaryContainer,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("＋", style = MaterialTheme.typography.titleLarge, color = ElderColors.Primary)
                }
            }
        }
    }
}

/**
 * Fallback utility screen shown when FEATURE_HEALTH_ENABLED == false (spec §1.2, §3.2.2, ticket 022).
 * Provides real camera flashlight toggle + quick emergency phone dialer.
 */
@Composable
fun ElderToolsScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var torchOn by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }

    fun toggleFlashlight() {
        val manager = context.getSystemService(CameraManager::class.java)
        val cameraId = runCatching {
            manager?.cameraIdList?.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull()

        if (manager == null || cameraId == null) {
            statusText = "当前设备没有闪光灯"
            return
        }

        val target = !torchOn
        runCatching {
            manager.setTorchMode(cameraId, target)
            torchOn = target
            statusText = if (target) "手电筒已打开" else "手电筒已关闭"
            container.ttsManager.speak(statusText!!, interrupt = true)
        }.onFailure {
            statusText = "打开手电筒失败，请稍后再试"
        }
    }

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = { ElderTopBar(title = "常用工具", onBack = onBack) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(ElderDimens.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(ElderDimens.StandardSpacing),
        ) {
            ElderPrimaryButton(
                text = if (torchOn) "关闭手电筒" else "打开手电筒",
                onClick = { toggleFlashlight() },
                containerColor = if (torchOn) ElderColors.GuideOrange else ElderColors.Primary,
            )

            ElderPrimaryButton(
                text = "拨打急救电话 120",
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_DIAL, Uri.parse("tel:120")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
                containerColor = ElderColors.AlertRed,
            )

            ElderPrimaryButton(
                text = "拨打报警电话 110",
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_DIAL, Uri.parse("tel:110")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
                containerColor = ElderColors.Primary,
            )

            if (statusText != null) {
                Text(
                    text = statusText!!,
                    style = MaterialTheme.typography.titleMedium,
                    color = ElderColors.SafeGreen,
                )
            }
        }
    }
}
