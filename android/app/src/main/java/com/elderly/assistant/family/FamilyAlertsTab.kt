package com.elderly.assistant.family

import android.content.Intent
import android.net.Uri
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.network.AlertEventDto
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class AlertFilter(val label: String) {
    ALL("全部"),
    UNREAD("待处理"),
    ACKNOWLEDGED("已处理"),
}

/**
 * Family Alert Center tab (spec §3.7, ticket 018):
 * - Reverse chronological list of alerts with source app, channel, red/orange risk badge,
 *   redacted summary, and AI reason
 * - Supports [标记已处理] (PATCH /alerts/:id/ack) and [立即给长辈打电话]
 */
@Composable
fun FamilyAlertsTab(
    container: AppContainer,
    state: FamilyWorkspaceState,
    stateStore: FamilySyncStateStore,
    onRefresh: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var filter by remember { mutableStateOf(AlertFilter.ALL) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val visibleAlerts = remember(state.alerts, filter) {
        val sorted = state.alerts.sortedByDescending { it.createdAt }
        when (filter) {
            AlertFilter.ALL -> sorted
            AlertFilter.UNREAD -> sorted.filter { it.status.uppercase() != "ACKNOWLEDGED" }
            AlertFilter.ACKNOWLEDGED -> sorted.filter { it.status.uppercase() == "ACKNOWLEDGED" }
        }
    }

    fun callElder() {
        val phone = container.sessionStore.emergencyPhone?.trim().orEmpty()
        val uri = if (phone.isNotEmpty()) Uri.parse("tel:$phone") else Uri.parse("tel:")
        runCatching {
            context.startActivity(Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            feedback = "无法拉起拨号界面，请手动联系长辈"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AlertFilter.entries.forEach { item ->
                    FilterChip(
                        selected = filter == item,
                        onClick = { filter = item },
                        label = { Text(item.label, style = MaterialTheme.typography.bodyMedium) },
                    )
                }
            }
            OutlinedButton(onClick = onRefresh) {
                Text("刷新")
            }
        }

        if (feedback != null) {
            Text(
                text = feedback!!,
                style = MaterialTheme.typography.bodyMedium,
                color = ElderColors.Primary,
            )
        }

        if (visibleAlerts.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ElderColors.SafeGreenContainer),
                border = BorderStroke(1.dp, ElderColors.SafeGreen),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "当前暂无风险预警",
                        style = MaterialTheme.typography.titleMedium,
                        color = ElderColors.SafeGreen,
                    )
                    Text(
                        text = "短信、来电、屏幕监测通道均在实时守护中，发现疑似诈骗将在 5 秒内推送响铃提醒。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        } else {
            visibleAlerts.forEach { alert ->
                AlertEventCard(
                    alert = alert,
                    onAcknowledge = {
                        scope.launch {
                            when (val res = safeApiCall { container.apiService.acknowledgeAlert(alert.id) }) {
                                is ApiResult.Success -> {
                                    stateStore.markAlertAcknowledged(alert.id)
                                    feedback = "已标记为已处理"
                                }
                                is ApiResult.ApiError -> {
                                    feedback = "操作失败：${res.message}"
                                }
                                is ApiResult.NetworkError -> {
                                    feedback = "网络错误，请稍后重试"
                                }
                            }
                        }
                    },
                    onCallElder = ::callElder,
                )
            }
        }
    }
}

@Composable
private fun AlertEventCard(
    alert: AlertEventDto,
    onAcknowledge: () -> Unit,
    onCallElder: () -> Unit,
) {
    val isHigh = alert.riskLevel.uppercase() == "HIGH"
    val isAcked = alert.status.uppercase() == "ACKNOWLEDGED"
    val accentColor = when {
        isAcked -> ElderColors.SafeGreen
        isHigh -> ElderColors.AlertRed
        else -> ElderColors.GuideOrange
    }
    val cardBg = when {
        isAcked -> ElderColors.Surface
        isHigh -> ElderColors.AlertRedContainer
        else -> ElderColors.GuideContainer
    }
    val timeStr = remember(alert.createdAt) {
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(Date(alert.createdAt))
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(if (isHigh && !isAcked) 3.dp else 1.5.dp, accentColor),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isHigh) ElderColors.AlertRed else ElderColors.GuideOrange,
                    ) {
                        Text(
                            text = if (isHigh) "高危预警" else "中危风险",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = ElderColors.OnAlertRed,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = ElderColors.PrimaryContainer,
                    ) {
                        Text(
                            text = alertChannelDisplay(alert.channel),
                            style = MaterialTheme.typography.labelMedium,
                            color = ElderColors.Primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                Text(
                    text = if (isAcked) "已处理" else "未处理",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = accentColor,
                )
            }

            Text(
                text = "来源应用：${alert.sourceApp?.takeIf { it.isNotBlank() } ?: "未知来源"} · $timeStr",
                style = MaterialTheme.typography.bodySmall,
                color = ElderColors.TextSecondary,
            )

            if (!alert.category.isNullOrBlank()) {
                Text(
                    text = "风险类型：${alert.category}",
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                    color = ElderColors.TextPrimary,
                )
            }

            Text(
                text = "脱敏摘要：${alert.summary}",
                style = MaterialTheme.typography.bodyLarge,
                color = ElderColors.TextPrimary,
            )

            if (!alert.aiReason.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = ElderColors.Surface,
                ) {
                    Text(
                        text = "AI 复核判因：${alert.aiReason}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ElderColors.TextSecondary,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!isAcked) {
                    Button(
                        onClick = onAcknowledge,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = ElderColors.SafeGreen),
                    ) {
                        Text("标记已处理", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Button(
                    onClick = onCallElder,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = ElderColors.AlertRed),
                ) {
                    Text("立即给长辈打电话", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
