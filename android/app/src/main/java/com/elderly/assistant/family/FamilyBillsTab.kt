package com.elderly.assistant.family

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.BillOrderDto
import com.elderly.assistant.core.network.UpdateBillStatusRequest
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.elder.BillAmountParser
import com.elderly.assistant.elder.billTypeLabel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class BillTabSegment(val label: String) {
    PENDING("待处理"),
    COMPLETED("已完成"),
}

/**
 * Family Utility Bills Tab (spec §3.6.2, §3.7, ticket 019):
 * - Pending / Completed segments
 * - [一键复制户号], [去支付宝/微信缴费] launch helper (no payment SDK),
 *   [我已代缴] (PAID) and [退回修改] (CANCELLED + note)
 */
@Composable
fun FamilyBillsTab(
    container: AppContainer,
    state: FamilyWorkspaceState,
    stateStore: FamilySyncStateStore,
    onRefresh: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var segment by remember { mutableStateOf(BillTabSegment.PENDING) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var paidDialogBill by remember { mutableStateOf<BillOrderDto?>(null) }
    var cancelDialogBill by remember { mutableStateOf<BillOrderDto?>(null) }
    var payGuideBill by remember { mutableStateOf<BillOrderDto?>(null) }
    var noteInput by remember { mutableStateOf("") }

    val visibleBills = remember(state.bills, segment) {
        val sorted = state.bills.sortedByDescending { it.createdAt }
        when (segment) {
            BillTabSegment.PENDING -> sorted.filter { it.status.uppercase() == "PENDING" }
            BillTabSegment.COMPLETED -> sorted.filter { it.status.uppercase() != "PENDING" }
        }
    }

    fun copyAccountNo(accountNo: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("utility_account_no", accountNo))
        feedback = "已复制户号：$accountNo"
    }

    fun launchThirdPartyPayApp(packageName: String, appName: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
        if (intent != null) {
            runCatching { context.startActivity(intent) }.onFailure {
                feedback = "无法打开$appName，请手动打开并粘贴户号缴费"
            }
        } else {
            feedback = "本机未安装$appName，请手动缴费后回到这里点“我已代缴”"
        }
    }

    fun submitBillStatus(bill: BillOrderDto, status: String, note: String) {
        scope.launch {
            val res = safeApiCall {
                container.apiService.updateBillStatus(
                    billId = bill.id,
                    body = UpdateBillStatusRequest(
                        status = status,
                        familyNote = note.trim().takeIf { it.isNotEmpty() },
                    ),
                )
            }
            when (res) {
                is ApiResult.Success -> {
                    stateStore.upsertBill(res.data.bill)
                    feedback = if (status == "PAID") {
                        "已标记代缴完成，长辈端将自动收到更新并语音播报"
                    } else {
                        "已退回长辈修改"
                    }
                }
                is ApiResult.ApiError -> feedback = "更新失败：${res.message}"
                is ApiResult.NetworkError -> feedback = "网络异常，请稍后重试"
            }
        }
    }

    if (paidDialogBill != null) {
        val target = paidDialogBill!!
        AlertDialog(
            onDismissRequest = { paidDialogBill = null },
            title = { Text("确认已完成代缴？", style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "${billTypeLabel(target.billType)} ¥${BillAmountParser.formatCentsToYuan(target.amountCents)}（户号 ${target.accountNo}）",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    OutlinedTextField(
                        value = noteInput,
                        onValueChange = { noteInput = it.take(60) },
                        label = { Text("给长辈的留言（可选）") },
                        placeholder = { Text("例如：已用支付宝帮您缴清") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val note = noteInput.ifBlank { "已代缴完成" }
                        paidDialogBill = null
                        submitBillStatus(target, "PAID", note)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ElderColors.SafeGreen),
                ) {
                    Text("确认已代缴")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { paidDialogBill = null }) { Text("取消") }
            },
        )
    }

    if (cancelDialogBill != null) {
        val target = cancelDialogBill!!
        AlertDialog(
            onDismissRequest = { cancelDialogBill = null },
            title = { Text("退回长辈修改", style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("请说明退回原因（如户号或金额填写有误）：", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = noteInput,
                        onValueChange = { noteInput = it.take(60) },
                        label = { Text("退回留言") },
                        placeholder = { Text("例如：户号少了一位，请核对重填") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val note = noteInput.ifBlank { "信息有误，请核对后重新提交" }
                        cancelDialogBill = null
                        submitBillStatus(target, "CANCELLED", note)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ElderColors.AlertRed),
                ) {
                    Text("确认退回")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { cancelDialogBill = null }) { Text("取消") }
            },
        )
    }

    if (payGuideBill != null) {
        val target = payGuideBill!!
        AlertDialog(
            onDismissRequest = { payGuideBill = null },
            title = { Text("前往支付宝 / 微信代缴", style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(
                    "已为您自动复制户号 ${target.accountNo}（${billTypeLabel(target.billType)} ¥${BillAmountParser.formatCentsToYuan(target.amountCents)}）。\n\n本应用不经手真实资金，请前往支付宝或微信“生活缴费”粘贴户号完成付款后，回到本页点击【我已代缴】。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            payGuideBill = null
                            launchThirdPartyPayApp("com.eg.android.AlipayGphone", "支付宝")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ElderColors.Primary),
                    ) {
                        Text("打开支付宝")
                    }
                    Button(
                        onClick = {
                            payGuideBill = null
                            launchThirdPartyPayApp("com.tencent.mm", "微信")
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ElderColors.SafeGreen),
                    ) {
                        Text("打开微信")
                    }
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { payGuideBill = null }) { Text("知道了") }
            },
        )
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
                BillTabSegment.entries.forEach { item ->
                    val count = when (item) {
                        BillTabSegment.PENDING -> state.pendingBillsCount
                        BillTabSegment.COMPLETED -> state.bills.size - state.pendingBillsCount
                    }
                    FilterChip(
                        selected = segment == item,
                        onClick = { segment = item },
                        label = { Text("${item.label} ($count)", style = MaterialTheme.typography.bodyMedium) },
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
                color = ElderColors.SafeGreen,
            )
        }

        if (visibleBills.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                border = BorderStroke(1.dp, ElderColors.Border),
            ) {
                Text(
                    text = if (segment == BillTabSegment.PENDING) {
                        "当前没有待代缴账单，长辈提交缴费单后会第一时间通知您。"
                    } else {
                        "暂无已完成或退回的历史账单。"
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = ElderColors.TextSecondary,
                    modifier = Modifier.padding(20.dp),
                )
            }
        } else {
            visibleBills.forEach { bill ->
                FamilyBillCard(
                    bill = bill,
                    onCopyAccount = { copyAccountNo(bill.accountNo) },
                    onOpenPayGuide = {
                        copyAccountNo(bill.accountNo)
                        payGuideBill = bill
                    },
                    onMarkPaid = {
                        noteInput = "已用支付宝/微信帮您缴清"
                        paidDialogBill = bill
                    },
                    onCancel = {
                        noteInput = ""
                        cancelDialogBill = bill
                    },
                )
            }
        }
    }
}

@Composable
private fun FamilyBillCard(
    bill: BillOrderDto,
    onCopyAccount: () -> Unit,
    onOpenPayGuide: () -> Unit,
    onMarkPaid: () -> Unit,
    onCancel: () -> Unit,
) {
    val statusUpper = bill.status.uppercase()
    val (statusLabel, accentColor, bgColor) = when (statusUpper) {
        "PAID" -> Triple("已代缴", ElderColors.SafeGreen, ElderColors.SafeGreenContainer)
        "CANCELLED" -> Triple("已退回", ElderColors.AlertRed, ElderColors.AlertRedContainer)
        else -> Triple("待代缴", ElderColors.GuideOrange, ElderColors.Surface)
    }
    val createdStr = remember(bill.createdAt) {
        SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(bill.createdAt))
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
        colors = CardDefaults.cardColors(containerColor = bgColor),
        border = BorderStroke(2.dp, accentColor),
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
                Text(
                    text = "${billTypeLabel(bill.billType)} ¥${BillAmountParser.formatCentsToYuan(bill.amountCents)}",
                    style = MaterialTheme.typography.titleLarge,
                    color = ElderColors.TextPrimary,
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = accentColor,
                ) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = ElderColors.OnPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = "户号：${bill.accountNo}",
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
                text = "提交时间：$createdStr",
                style = MaterialTheme.typography.bodySmall,
                color = ElderColors.TextSecondary,
            )
            if (!bill.elderNote.isNullOrBlank()) {
                Text(
                    text = "长辈备注：${bill.elderNote}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (!bill.familyNote.isNullOrBlank()) {
                Text(
                    text = "处理留言：${bill.familyNote}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = accentColor,
                )
            }

            if (statusUpper == "PENDING") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onCopyAccount,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("一键复制户号")
                    }
                    OutlinedButton(
                        onClick = onOpenPayGuide,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("去支付宝/微信")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onMarkPaid,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = ElderColors.SafeGreen),
                    ) {
                        Text("我已代缴")
                    }
                    Button(
                        onClick = onCancel,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = ElderColors.AlertRed),
                    ) {
                        Text("退回修改")
                    }
                }
            }
        }
    }
}
