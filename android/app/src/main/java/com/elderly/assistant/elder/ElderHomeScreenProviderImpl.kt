package com.elderly.assistant.elder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import com.elderly.assistant.BuildConfig
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.HeartbeatRequest
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderPrimaryButton
import com.elderly.assistant.core.ui.debouncedClickable
import com.elderly.assistant.voice.OfflineKeywordMatcher
import com.elderly.assistant.voice.VoiceIntentResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class ElderRoute {
    BIND,
    PERMISSION_WIZARD,
    HOME,
    BILLS,
    NEWS,
    HEALTH,
    TOOLS,
    MAINTENANCE,
}

/**
 * Full Phase 2 [ElderHomeScreenProvider] orchestrating:
 * - Care binding (004)
 * - 7-item permission wizard & hidden 5s long-press PIN maintenance portal (005)
 * - Minimalist elder launcher with voice assistant, 2x2 teaching grid, 2x2 services grid (006, 012)
 * - Utility bills with PAID TTS announcements (019)
 * - News reading with paragraph TTS (021)
 * - Local medication reminders / flashlight fallback controlled by FEATURE_HEALTH_ENABLED (022)
 */
class DefaultElderHomeScreenProvider(
    private val featureHealthEnabled: Boolean = BuildConfig.FEATURE_HEALTH_ENABLED,
) : ElderHomeScreenProvider {

    @Composable
    override fun Content(
        container: AppContainer,
        onOpenDiagnostics: () -> Unit,
        onResetRole: () -> Unit,
    ) {
        val context = LocalContext.current
        val session = container.sessionStore

        var route by remember {
            mutableStateOf(
                if (session.isBoundAsElder()) ElderRoute.HOME else ElderRoute.BIND,
            )
        }
        var pendingBillsCount by remember { mutableIntStateOf(0) }
        var adsBlockedCount by remember { mutableIntStateOf(session.adsBlockedCount) }
        var showPinDialog by remember { mutableStateOf(false) }
        val pinManager = remember(session) { ElderGuardPinManager(session) }
        val paidTracker = remember { PaidBillTransitionTracker() }

        // Background heartbeat & bill PAID TTS announcer while elder launcher is active.
        LaunchedEffect(route, session.elderDeviceToken) {
            if (!session.isBoundAsElder()) return@LaunchedEffect
            while (true) {
                adsBlockedCount = session.adsBlockedCount
                val delta = session.consumePendingAdsBlockedDelta()
                when (val hb = safeApiCall { container.apiService.sendHeartbeat(HeartbeatRequest(delta)) }) {
                    is ApiResult.Success -> {
                        pendingBillsCount = hb.data.pendingBillsCount
                    }
                    else -> {
                        // Restore un-uploaded delta if heartbeat failed.
                        if (delta > 0) {
                            session.pendingAdsBlockedDelta += delta
                        }
                    }
                }
                // Also check for bills newly marked PAID so TTS announces even from Home screen.
                when (val billsRes = safeApiCall { container.apiService.listBills() }) {
                    is ApiResult.Success -> {
                        val items = billsRes.data.items
                        pendingBillsCount = items.count { it.status.uppercase() == "PENDING" }
                        val announcements = paidTracker.recordAndFindNewPaidAnnouncements(items)
                        announcements.forEach { sentence ->
                            container.ttsManager.speak(sentence, interrupt = false)
                        }
                    }
                    else -> Unit
                }
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }

        if (showPinDialog) {
            GuardPinVerifyDialog(
                pinManager = pinManager,
                onVerified = {
                    showPinDialog = false
                    route = ElderRoute.MAINTENANCE
                },
                onDismiss = { showPinDialog = false },
            )
        }

        when (route) {
            ElderRoute.BIND -> ElderBindScreen(
                container = container,
                onBindCompleted = { route = ElderRoute.PERMISSION_WIZARD },
                onSkipOffline = { route = ElderRoute.HOME },
                onResetRole = onResetRole,
            )

            ElderRoute.PERMISSION_WIZARD -> PermissionWizardScreen(
                onFinished = { route = ElderRoute.HOME },
                onBack = { route = ElderRoute.HOME },
            )

            ElderRoute.BILLS -> ElderBillsScreen(
                container = container,
                paidTracker = paidTracker,
                onPendingCountChanged = { pendingBillsCount = it },
                onBack = { route = ElderRoute.HOME },
            )

            ElderRoute.NEWS -> ElderNewsScreen(
                container = container,
                onBack = { route = ElderRoute.HOME },
            )

            ElderRoute.HEALTH -> ElderHealthScreen(
                container = container,
                onBack = { route = ElderRoute.HOME },
            )

            ElderRoute.TOOLS -> ElderToolsScreen(
                container = container,
                onBack = { route = ElderRoute.HOME },
            )

            ElderRoute.MAINTENANCE -> ChildMaintenanceScreen(
                container = container,
                onOpenPermissionWizard = { route = ElderRoute.PERMISSION_WIZARD },
                onOpenBindScreen = { route = ElderRoute.BIND },
                onOpenDiagnostics = onOpenDiagnostics,
                onResetRole = onResetRole,
                onBack = { route = ElderRoute.HOME },
            )

            ElderRoute.HOME -> ElderMinimalistHomeScreen(
                container = container,
                adsBlockedCount = adsBlockedCount,
                pendingBillsCount = pendingBillsCount,
                featureHealthEnabled = featureHealthEnabled,
                onTriggerMaintenancePin = { showPinDialog = true },
                onOpenBills = { route = ElderRoute.BILLS },
                onOpenNews = { route = ElderRoute.NEWS },
                onOpenHealthOrTools = {
                    route = if (featureHealthEnabled) ElderRoute.HEALTH else ElderRoute.TOOLS
                },
                onCallFamily = {
                    val phone = session.emergencyPhone?.trim().orEmpty()
                    if (phone.isEmpty()) {
                        container.ttsManager.speak("还没有设置儿女电话，请让儿女在维护中心填写", interrupt = true)
                    } else {
                        val hasCallPerm = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CALL_PHONE,
                        ) == PackageManager.PERMISSION_GRANTED
                        val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
                        val dialIntent = Intent(action, Uri.parse("tel:$phone"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(dialIntent) }
                    }
                },
            )
        }
    }

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 30_000L
        const val MAINTENANCE_HOLD_DURATION_MS = 5_000L
    }
}

@Composable
private fun ElderMinimalistHomeScreen(
    container: AppContainer,
    adsBlockedCount: Int,
    pendingBillsCount: Int,
    featureHealthEnabled: Boolean,
    onTriggerMaintenancePin: () -> Unit,
    onOpenBills: () -> Unit,
    onOpenNews: () -> Unit,
    onOpenHealthOrTools: () -> Unit,
    onCallFamily: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val voiceController = container.voiceAssistantController
    val isListening by voiceController?.isListening?.collectAsState()
        ?: remember { mutableStateOf(false) }

    var nowMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    var voiceStatusBanner by remember { mutableStateOf<String?>(null) }
    var showVoiceFallbackDialog by remember { mutableStateOf(false) }
    var holdProgress by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        while (true) {
            nowMillis = System.currentTimeMillis()
            delay(15_000L)
        }
    }

    val timeText = remember(nowMillis) {
        SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(nowMillis))
    }
    val dateText = remember(nowMillis) {
        SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(Date(nowMillis))
    }

    fun launchScript(scriptId: String, title: String) {
        val engine = container.guideEngine
        if (engine != null) {
            voiceStatusBanner = "正在为您打开「$title」教学引导…"
            container.ttsManager.speak("好的，马上一步步教您$title", interrupt = true)
            engine.startScript(scriptId)
        } else {
            voiceStatusBanner = "「$title」教学引擎尚未挂载，请在联调环境启动引导引擎"
            container.ttsManager.speak("正在准备${title}教学，请稍候", interrupt = true)
        }
    }

    fun launchFallback(taskGoal: String) {
        val engine = container.guideEngine
        if (engine != null) {
            voiceStatusBanner = "正在为您开启智能看屏教学：$taskGoal"
            container.ttsManager.speak("好的，我来一步步教您$taskGoal", interrupt = true)
            engine.startFallback(taskGoal)
        } else {
            voiceStatusBanner = "智能兜底教学目标：$taskGoal（引导引擎未挂载）"
            container.ttsManager.speak("好的，我听懂您想$taskGoal", interrupt = true)
        }
    }

    if (showVoiceFallbackDialog) {
        VoiceQuickIntentFallbackDialog(
            onSelectScript = { scriptId, title ->
                showVoiceFallbackDialog = false
                launchScript(scriptId, title)
            },
            onDismiss = { showVoiceFallbackDialog = false },
        )
    }

    Scaffold(
        containerColor = ElderColors.Background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Top Date/Clock Card (Long-press 5 seconds -> child maintenance PIN verification).
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var triggered = false
                            val timerJob = scope.launch {
                                val start = System.currentTimeMillis()
                                val total = DefaultElderHomeScreenProvider.MAINTENANCE_HOLD_DURATION_MS
                                while (true) {
                                    val elapsed = System.currentTimeMillis() - start
                                    holdProgress = (elapsed.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                    if (elapsed >= total) {
                                        triggered = true
                                        holdProgress = 0f
                                        onTriggerMaintenancePin()
                                        break
                                    }
                                    delay(80L)
                                }
                            }
                            waitForUpOrCancellation()
                            timerJob.cancel()
                            if (!triggered) {
                                holdProgress = 0f
                            }
                        }
                    },
                shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                border = BorderStroke(2.dp, ElderColors.SafeGreen),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = timeText,
                            style = MaterialTheme.typography.displaySmall.copy(
                                fontSize = 44.sp,
                                lineHeight = 50.sp,
                                fontWeight = FontWeight.ExtraBold,
                            ),
                            color = ElderColors.TextPrimary,
                        )
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = dateText,
                                style = MaterialTheme.typography.titleMedium,
                                color = ElderColors.TextPrimary,
                            )
                            Text(
                                text = container.sessionStore.familyName ?: "长辈掌上助手",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ElderColors.TextSecondary,
                            )
                        }
                    }

                    // Safe Guardian green badge.
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = ElderColors.SafeGreenContainer,
                    ) {
                        Text(
                            text = "🛡 安全守护运行中 · 已拦截广告 $adsBlockedCount 次",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            color = ElderColors.SafeGreen,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }

                    if (holdProgress > 0.05f) {
                        LinearProgressIndicator(
                            progress = { holdProgress },
                            modifier = Modifier.fillMaxWidth(),
                            color = ElderColors.GuideOrange,
                        )
                    }
                }
            }

            // 2. Center Giant Voice Microphone Button (single tap to speak + auto silence cutoff).
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 116.dp)
                    .debouncedClickable(role = Role.Button) {
                        if (voiceController == null) {
                            showVoiceFallbackDialog = true
                            return@debouncedClickable
                        }
                        if (isListening) {
                            voiceController.stopListening()
                            voiceStatusBanner = "已停止录音"
                            return@debouncedClickable
                        }
                        voiceStatusBanner = "正在听您说…说完停一下会自动识别"
                        voiceController.startListening(
                            onResult = { result ->
                                when (result) {
                                    is VoiceIntentResult.MatchedScript -> {
                                        val title = OfflineKeywordMatcher.builtInScripts
                                            .firstOrNull { it.scriptId == result.scriptId }
                                            ?.title ?: "操作教学"
                                        launchScript(result.scriptId, title)
                                    }
                                    is VoiceIntentResult.FallbackGoal -> {
                                        launchFallback(result.taskGoal)
                                    }
                                    is VoiceIntentResult.Unrecognized -> {
                                        voiceStatusBanner = "没听清，点下面 4 个大按钮也一样哦"
                                        container.ttsManager.speak("没听清您说什么，点下面的图标也一样", interrupt = true)
                                        showVoiceFallbackDialog = true
                                    }
                                }
                            },
                            onError = { err ->
                                voiceStatusBanner = err
                                container.ttsManager.speak("没听清，点下面的图标也一样", interrupt = true)
                                showVoiceFallbackDialog = true
                            },
                        )
                    },
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isListening) ElderColors.GuideOrange else ElderColors.Primary,
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 22.dp, horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (isListening) "🎙 正在听您说…（点一下结束）" else "🎙 点我说话 · 问怎么操作",
                        style = MaterialTheme.typography.headlineMedium,
                        color = ElderColors.OnPrimary,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = if (isListening) {
                            "可以说“发红包”“扫一扫”“打视频”“挂号”"
                        } else {
                            "点一下直接说想做什么，说完自动教您"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = ElderColors.OnPrimary.copy(alpha = 0.92f),
                        textAlign = TextAlign.Center,
                    )
                }
            }

            if (voiceStatusBanner != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = ElderColors.GuideContainer,
                    border = BorderStroke(2.dp, ElderColors.GuideOrange),
                ) {
                    Text(
                        text = voiceStatusBanner!!,
                        style = MaterialTheme.typography.bodyLarge,
                        color = ElderColors.TextPrimary,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }

            // 3. 2x2 High-Frequency Teaching Grid (100% offline direct script launch).
            Text(
                text = "手把手教您用手机（离线可用）",
                style = MaterialTheme.typography.titleLarge,
                color = ElderColors.TextPrimary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ElderDimens.MinButtonSpacing),
            ) {
                HomeBigTile(
                    icon = "🧧",
                    title = "微信发红包",
                    subtitle = "一步步教您发",
                    containerColor = ElderColors.AlertRedContainer,
                    borderColor = ElderColors.AlertRed,
                    modifier = Modifier.weight(1f),
                    onClick = { launchScript(OfflineKeywordMatcher.SCRIPT_RED_PACKET, "微信发红包") },
                )
                HomeBigTile(
                    icon = "📷",
                    title = "微信扫一扫",
                    subtitle = "扫码付钱看码",
                    containerColor = ElderColors.SafeGreenContainer,
                    borderColor = ElderColors.SafeGreen,
                    modifier = Modifier.weight(1f),
                    onClick = { launchScript(OfflineKeywordMatcher.SCRIPT_SCAN, "微信扫一扫") },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ElderDimens.MinButtonSpacing),
            ) {
                HomeBigTile(
                    icon = "📹",
                    title = "微信视频通话",
                    subtitle = "看看儿女孙子",
                    containerColor = ElderColors.PrimaryContainer,
                    borderColor = ElderColors.Primary,
                    modifier = Modifier.weight(1f),
                    onClick = { launchScript(OfflineKeywordMatcher.SCRIPT_VIDEO_CALL, "微信视频通话") },
                )
                HomeBigTile(
                    icon = "🏥",
                    title = "手机挂号",
                    subtitle = "预约看病医生",
                    containerColor = ElderColors.GuideContainer,
                    borderColor = ElderColors.GuideOrange,
                    modifier = Modifier.weight(1f),
                    onClick = { launchScript(OfflineKeywordMatcher.SCRIPT_HOSPITAL_REGISTER, "手机挂号") },
                )
            }

            // 4. 2x2 Common Services Grid.
            Text(
                text = "生活与家人服务",
                style = MaterialTheme.typography.titleLarge,
                color = ElderColors.TextPrimary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ElderDimens.MinButtonSpacing),
            ) {
                HomeBigTile(
                    icon = "💡",
                    title = "生活缴费",
                    subtitle = if (pendingBillsCount > 0) "待儿女代缴 $pendingBillsCount 笔" else "水电燃气代缴",
                    badgeText = if (pendingBillsCount > 0) "$pendingBillsCount 待缴" else null,
                    containerColor = ElderColors.Surface,
                    borderColor = ElderColors.GuideOrange,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenBills,
                )
                HomeBigTile(
                    icon = "📰",
                    title = "听新闻",
                    subtitle = "大字看·语音读",
                    containerColor = ElderColors.Surface,
                    borderColor = ElderColors.Primary,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenNews,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ElderDimens.MinButtonSpacing),
            ) {
                HomeBigTile(
                    icon = "📞",
                    title = "一键呼叫儿女",
                    subtitle = container.sessionStore.emergencyPhone ?: "点我给儿女打电话",
                    containerColor = ElderColors.SafeGreenContainer,
                    borderColor = ElderColors.SafeGreen,
                    modifier = Modifier.weight(1f),
                    onClick = onCallFamily,
                )
                if (featureHealthEnabled) {
                    HomeBigTile(
                        icon = "💊",
                        title = "健康提醒",
                        subtitle = "用药闹钟打卡",
                        containerColor = ElderColors.Surface,
                        borderColor = ElderColors.SafeGreen,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenHealthOrTools,
                    )
                } else {
                    HomeBigTile(
                        icon = "🔦",
                        title = "手电筒工具",
                        subtitle = "照明与急救电话",
                        containerColor = ElderColors.Surface,
                        borderColor = ElderColors.GuideOrange,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenHealthOrTools,
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun HomeBigTile(
    icon: String,
    title: String,
    subtitle: String,
    containerColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    onClick: () -> Unit,
) {
    Card(
        modifier = modifier
            .defaultMinSize(minWidth = ElderDimens.MinTouchTarget, minHeight = 136.dp)
            .debouncedClickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(2.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = icon,
                    style = MaterialTheme.typography.headlineLarge,
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = ElderColors.TextPrimary,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ElderColors.TextSecondary,
                )
            }

            if (badgeText != null) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = ElderColors.AlertRed,
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = ElderColors.OnAlertRed,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceQuickIntentFallbackDialog(
    onSelectScript: (scriptId: String, title: String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
            color = ElderColors.Background,
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "没听清，点下面直接教您",
                    style = MaterialTheme.typography.headlineMedium,
                    color = ElderColors.TextPrimary,
                )
                OfflineKeywordMatcher.builtInScripts.forEach { script ->
                    ElderPrimaryButton(
                        text = script.title,
                        onClick = { onSelectScript(script.scriptId, script.title) },
                        containerColor = ElderColors.Primary,
                    )
                }
                ElderPrimaryButton(
                    text = "关闭",
                    onClick = onDismiss,
                    containerColor = ElderColors.TextSecondary,
                )
            }
        }
    }
}
