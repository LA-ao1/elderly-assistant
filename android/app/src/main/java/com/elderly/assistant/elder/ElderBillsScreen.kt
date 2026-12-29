package com.elderly.assistant.elder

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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.BillOrderDto
import com.elderly.assistant.core.network.CreateBillRequest
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.storage.BillType
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderPrimaryButton
import com.elderly.assistant.core.ui.ElderTopBar
import com.elderly.assistant.core.ui.debouncedClickable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Elder Utility Bills Screen (spec §3.6, ticket 019):
 * - Electricity / Water / Gas 3 big icon radio buttons
 * - Auto-remembers and restores last used account number per bill type
 * - Exact decimal -> integer cents validation (0.01 ~ 9999.99)
 * - Submits bill order (no payment SDK / no real funds)
 * - Polls status & automatically speaks TTS when a bill transitions to PAID
 */
@Composable
fun ElderBillsScreen(
    container: AppContainer,
    paidTracker: PaidBillTransitionTracker,
    onPendingCountChanged: (Int) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val accountMemory = remember(container.sessionStore) { BillAccountMemory(container.sessionStore) }

    var selectedType by remember { mutableStateOf(BillType.ELECTRICITY) }
    var accountNo by remember { mutableStateOf(accountMemory.getRememberedAccount(BillType.ELECTRICITY)) }
    var amountInput by remember { mutableStateOf("") }
    var elderNote by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var receiptMessage by remember { mutableStateOf<String?>(null) }
    var bills by remember { mutableStateOf<List<BillOrderDto>>(emptyList()) }
    var isLoadingList by remember { mutableStateOf(false) }

    suspend fun refreshBills() {
        if (!container.sessionStore.isBoundAsElder()) return
        isLoadingList = true
        when (val res = safeApiCall { container.apiService.listBills() }) {
            is ApiResult.Success -> {
                val items = res.data.items.sortedByDescending { it.createdAt }
                bills = items
                onPendingCountChanged(items.count { it.status.uppercase() == "PENDING" })
                val announcements = paidTracker.recordAndFindNewPaidAnnouncements(items)
                announcements.forEach { sentence ->
                    container.ttsManager.speak(sentence, interrupt = false)
                }
            }
            else -> Unit
        }
        isLoadingList = false
    }

    LaunchedEffect(Unit) {
        refreshBills()
        while (true) {
            delay(8_000L)
            refreshBills()
        }
    }

    fun selectBillType(type: BillType) {
        selectedType = type
        val remembered = accountMemory.getRememberedAccount(type)
        accountNo = remembered
        errorMessage = null
    }

    fun submitBill() {
        errorMessage = null
        receiptMessage = null

        if (!container.sessionStore.isBoundAsElder()) {
            errorMessage = "当前尚未绑定家人，请先由儿女扫码绑定后再提交缴费单"
            return
        }
        if (!BillAmountParser.isValidAccountNo(accountNo)) {
            errorMessage = "请填写正确的户号（4~32 位数字或字母）"
            return
        }
        val cents = BillAmountParser.parseYuanToCents(amountInput)
        if (cents == null) {
            errorMessage = "请填写正确金额（0.01 ~ 9999.99 元，最多两位小数）"
            return
        }

        isSubmitting = true
        scope.launch {
            val res = safeApiCall {
                container.apiService.createBill(
                    CreateBillRequest(
                        billType = selectedType.name,
                        accountNo = accountNo.trim(),
                        amountCents = cents,
                        elderNote = elderNote.trim().takeIf { it.isNotEmpty() },
                    ),
                )
            }
            isSubmitting = false
            when (res) {
                is ApiResult.Success -> {
                    accountMemory.rememberAccount(selectedType, accountNo.trim())
                    amountInput = ""
                    elderNote = ""
                    receiptMessage = "已通知儿女帮忙缴${selectedType.displayLabel()}，请放心！"
                    container.ttsManager.speak(receiptMessage!!, interrupt = true)
                    refreshBills()
                }
                is ApiResult.ApiError -> {
                    errorMessage = "提交失败：${res.message}"
                }
                is ApiResult.NetworkError -> {
                    errorMessage = "网络暂时不通，请稍后再点一次发给儿女"
                }
            }
        }
    }

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = { ElderTopBar(title = "生活缴费", onBack = onBack) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(ElderDimens.ScreenPadding)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ElderDimens.StandardSpacing),
        ) {
            Text(
                text = "1. 请选择缴费类型",
                style = MaterialTheme.typography.titleMedium,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ElderDimens.MinButtonSpacing),
            ) {
                BillType.entries.forEach { type ->
                    val selected = type == selectedType
                    val emoji = when (type) {
                        BillType.ELECTRICITY -> "⚡"
                        BillType.WATER -> "💧"
                        BillType.GAS -> "🔥"
                    }
                    Card(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 96.dp)
                            .debouncedClickable(role = Role.RadioButton) { selectBillType(type) },
                        shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                        colors = CardDefaults.cardColors(
                            containerColor = if (selected) ElderColors.PrimaryContainer else ElderColors.Surface,
                        ),
                        border = BorderStroke(
                            width = if (selected) 3.dp else 2.dp,
                            color = if (selected) ElderColors.Primary else ElderColors.Border,
                        ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 16.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = emoji,
                                style = MaterialTheme.typography.headlineMedium,
                            )
                            Text(
                                text = type.displayLabel(),
                                style = MaterialTheme.typography.titleMedium,
                                color = if (selected) ElderColors.Primary else ElderColors.TextPrimary,
                            )
                        }
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                border = BorderStroke(2.dp, ElderColors.Border),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        text = "2. 填写户号与金额（不扣款，发给儿女代缴）",
                        style = MaterialTheme.typography.titleMedium,
                    )

                    OutlinedTextField(
                        value = accountNo,
                        onValueChange = { accountNo = it.trim().take(32) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("${selectedType.displayLabel()}户号（自动记住上次户号）", style = MaterialTheme.typography.bodyMedium) },
                        textStyle = MaterialTheme.typography.titleLarge,
                        singleLine = true,
                    )

                    OutlinedTextField(
                        value = amountInput,
                        onValueChange = { raw ->
                            val filtered = raw.filter { it.isDigit() || it == '.' }
                            if (filtered.count { it == '.' } <= 1) {
                                amountInput = filtered.take(8)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("金额（元，0.01 ~ 9999.99）", style = MaterialTheme.typography.bodyMedium) },
                        placeholder = { Text("例如 100 或 88.50", style = MaterialTheme.typography.bodyLarge) },
                        textStyle = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                    )

                    // Quick amount presets for easier tapping.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        listOf("50", "100", "200").forEach { preset ->
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = ElderDimens.MinTouchTarget)
                                    .debouncedClickable(role = Role.Button) { amountInput = preset },
                                shape = RoundedCornerShape(14.dp),
                                color = ElderColors.PrimaryContainer,
                                border = BorderStroke(1.dp, ElderColors.Primary),
                            ) {
                                Column(
                                    modifier = Modifier.padding(vertical = 14.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Text(
                                        text = "${preset}元",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = ElderColors.Primary,
                                    )
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = elderNote,
                        onValueChange = { elderNote = it.take(60) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("给儿女留言（可选）", style = MaterialTheme.typography.bodyMedium) },
                        placeholder = { Text("例如：本月电费单", style = MaterialTheme.typography.bodyLarge) },
                        textStyle = MaterialTheme.typography.bodyLarge,
                        singleLine = true,
                    )

                    if (errorMessage != null) {
                        Text(
                            text = errorMessage!!,
                            style = MaterialTheme.typography.bodyLarge,
                            color = ElderColors.AlertRed,
                        )
                    }

                    if (receiptMessage != null) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = ElderColors.SafeGreenContainer),
                            border = BorderStroke(2.dp, ElderColors.SafeGreen),
                        ) {
                            Text(
                                text = receiptMessage!!,
                                style = MaterialTheme.typography.titleMedium,
                                color = ElderColors.SafeGreen,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }

                    ElderPrimaryButton(
                        text = if (isSubmitting) "正在发送给儿女…" else "发给儿女帮我交",
                        onClick = { submitBill() },
                        enabled = !isSubmitting,
                        containerColor = ElderColors.SafeGreen,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "我的缴费记录",
                    style = MaterialTheme.typography.titleLarge,
                )
                Surface(
                    modifier = Modifier
                        .defaultMinSize(minWidth = ElderDimens.MinTouchTarget, minHeight = ElderDimens.MinTouchTarget)
                        .debouncedClickable(role = Role.Button) {
                            scope.launch { refreshBills() }
                        },
                    shape = RoundedCornerShape(14.dp),
                    color = ElderColors.PrimaryContainer,
                ) {
                    Text(
                        text = if (isLoadingList) "刷新中" else "刷新",
                        style = MaterialTheme.typography.bodyLarge,
                        color = ElderColors.Primary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    )
                }
            }

            if (bills.isEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                ) {
                    Text(
                        text = "暂无缴费记录，填好上方表单即可发给儿女代缴。",
                        style = MaterialTheme.typography.bodyLarge,
                        color = ElderColors.TextSecondary,
                        modifier = Modifier.padding(20.dp),
                    )
                }
            } else {
                bills.forEach { bill ->
                    ElderBillItemCard(bill = bill)
                }
            }
        }
    }
}

@Composable
private fun ElderBillItemCard(bill: BillOrderDto) {
    val statusUpper = bill.status.uppercase()
    val (statusText, statusColor, bgColor) = when (statusUpper) {
        "PAID" -> Triple("儿女已缴清", ElderColors.SafeGreen, ElderColors.SafeGreenContainer)
        "CANCELLED" -> Triple("已退回修改", ElderColors.AlertRed, ElderColors.AlertRedContainer)
        else -> Triple("等待儿女代缴", ElderColors.GuideOrange, ElderColors.GuideContainer)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
        colors = CardDefaults.cardColors(containerColor = bgColor),
        border = BorderStroke(2.dp, statusColor),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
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
                    shape = RoundedCornerShape(10.dp),
                    color = statusColor,
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = ElderColors.OnPrimary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            Text(
                text = "户号：${bill.accountNo}",
                style = MaterialTheme.typography.bodyLarge,
            )
            if (!bill.elderNote.isNullOrBlank()) {
                Text(
                    text = "我的备注：${bill.elderNote}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ElderColors.TextSecondary,
                )
            }
            if (!bill.familyNote.isNullOrBlank()) {
                Text(
                    text = "儿女留言：${bill.familyNote}",
                    style = MaterialTheme.typography.bodyLarge,
                    color = statusColor,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
