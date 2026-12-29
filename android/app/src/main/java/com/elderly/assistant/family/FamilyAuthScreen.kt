package com.elderly.assistant.family

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.LoginRequest
import com.elderly.assistant.core.network.RegisterRequest
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderPrimaryButton
import com.elderly.assistant.core.ui.ElderTopBar
import kotlinx.coroutines.launch

/**
 * Family Mode Login / Register screen with server URL configuration (spec §3.1.2, ticket 004).
 */
@Composable
fun FamilyAuthScreen(
    container: AppContainer,
    onAuthenticated: () -> Unit,
    onResetRole: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val session = container.sessionStore

    var isRegisterMode by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var nickname by remember { mutableStateOf("儿女") }
    var familyName by remember { mutableStateOf("温暖的家") }
    var serverUrl by remember { mutableStateOf(session.serverBaseUrl) }
    var showServerEditor by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val cleanPhone = phone.trim()
        val cleanPassword = password.trim()
        if (cleanPhone.length < 6) {
            errorMessage = "请输入正确的登录手机号"
            return
        }
        if (cleanPassword.length < 6) {
            errorMessage = "密码长度至少 6 位"
            return
        }
        if (isRegisterMode && (nickname.trim().isEmpty() || familyName.trim().isEmpty())) {
            errorMessage = "请填写称呼和家庭名称"
            return
        }
        if (serverUrl.isNotBlank()) {
            session.serverBaseUrl = serverUrl.trim()
        }

        isSubmitting = true
        errorMessage = null

        scope.launch {
            val result = if (isRegisterMode) {
                safeApiCall {
                    container.apiService.register(
                        RegisterRequest(
                            phone = cleanPhone,
                            password = cleanPassword,
                            nickname = nickname.trim(),
                            familyName = familyName.trim(),
                        ),
                    )
                }
            } else {
                safeApiCall {
                    container.apiService.login(
                        LoginRequest(
                            phone = cleanPhone,
                            password = cleanPassword,
                        ),
                    )
                }
            }

            isSubmitting = false
            when (result) {
                is ApiResult.Success -> {
                    val data = result.data
                    session.familyToken = data.familyToken
                    session.familyId = data.family.id
                    session.familyName = data.family.name
                    session.guardPin = data.family.guardPin
                    onAuthenticated()
                }
                is ApiResult.ApiError -> {
                    errorMessage = "${if (isRegisterMode) "注册" else "登录"}失败：${result.message}"
                }
                is ApiResult.NetworkError -> {
                    errorMessage = "无法连接服务器，请检查地址与网络：${result.message}"
                }
            }
        }
    }

    Scaffold(
        containerColor = ElderColors.Background,
        topBar = { ElderTopBar(title = "家人守护 · 账号登录") },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(ElderDimens.ScreenPadding)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = {
                        isRegisterMode = false
                        errorMessage = null
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (!isRegisterMode) ElderColors.Primary else ElderColors.SurfaceVariant,
                        contentColor = if (!isRegisterMode) ElderColors.OnPrimary else ElderColors.TextPrimary,
                    ),
                ) {
                    Text("登录已有家庭", style = MaterialTheme.typography.bodyLarge)
                }
                Button(
                    onClick = {
                        isRegisterMode = true
                        errorMessage = null
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isRegisterMode) ElderColors.Primary else ElderColors.SurfaceVariant,
                        contentColor = if (isRegisterMode) ElderColors.OnPrimary else ElderColors.TextPrimary,
                    ),
                ) {
                    Text("注册创建家庭", style = MaterialTheme.typography.bodyLarge)
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
                colors = CardDefaults.cardColors(containerColor = ElderColors.Surface),
                border = BorderStroke(1.dp, ElderColors.Border),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = phone,
                        onValueChange = { phone = it.filter { c -> c.isDigit() }.take(15) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("手机号", style = MaterialTheme.typography.bodyMedium) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge,
                    )

                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it.take(32) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("密码（至少 6 位）", style = MaterialTheme.typography.bodyMedium) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge,
                    )

                    if (isRegisterMode) {
                        OutlinedTextField(
                            value = nickname,
                            onValueChange = { nickname = it.take(20) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("您的称呼（如：女儿、儿子）", style = MaterialTheme.typography.bodyMedium) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge,
                        )
                        OutlinedTextField(
                            value = familyName,
                            onValueChange = { familyName = it.take(24) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("家庭名称（如：张阿姨的家）", style = MaterialTheme.typography.bodyMedium) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge,
                        )
                    }

                    if (errorMessage != null) {
                        Text(
                            text = errorMessage!!,
                            style = MaterialTheme.typography.bodyMedium,
                            color = ElderColors.AlertRed,
                        )
                    }

                    ElderPrimaryButton(
                        text = when {
                            isSubmitting -> "正在提交…"
                            isRegisterMode -> "注册并创建家庭"
                            else -> "登录进入工作台"
                        },
                        onClick = { submit() },
                        enabled = !isSubmitting,
                        containerColor = ElderColors.Primary,
                    )
                }
            }

            if (showServerEditor) {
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
                        Text("服务器地址配置", style = MaterialTheme.typography.bodyLarge)
                        OutlinedTextField(
                            value = serverUrl,
                            onValueChange = { serverUrl = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedButton(
                            onClick = {
                                if (serverUrl.isNotBlank()) {
                                    session.serverBaseUrl = serverUrl.trim()
                                }
                                showServerEditor = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("保存地址")
                        }
                    }
                }
            } else {
                OutlinedButton(
                    onClick = { showServerEditor = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("设置服务器地址（当前：${session.serverBaseUrl}）")
                }
            }

            OutlinedButton(
                onClick = onResetRole,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("切换角色（重新选择长辈/家人）", color = ElderColors.AlertRed)
            }
        }
    }
}
