package com.elderly.assistant.elder

import android.os.Build
import androidx.compose.runtime.Composable
import com.elderly.assistant.app.AppContainer

/**
 * 7-step child-assisted permission checklist (spec §3.1.3, review §2.1).
 */
enum class PermissionCheckItem(
    val title: String,
    val required: Boolean,
    val minApiLevel: Int = Build.VERSION_CODES.R,
) {
    ANDROID_13_RESTRICTED_SETTINGS(
        title = "允许受限制的设置（Android 13+ 侧载必需）",
        required = true,
        minApiLevel = Build.VERSION_CODES.TIRAMISU,
    ),
    ACCESSIBILITY_SERVICE(
        title = "开启无障碍守护与教学服务",
        required = true,
    ),
    DEFAULT_HOME_LAUNCHER(
        title = "设为默认极简桌面",
        required = true,
    ),
    CALL_SCREENING_ROLE(
        title = "开启来电骚扰拦截（CallScreeningService）",
        required = false,
    ),
    SMS_PERMISSION(
        title = "开启短信安全监测",
        required = false,
    ),
    MICROPHONE_PERMISSION(
        title = "开启麦克风语音提问",
        required = true,
    ),
    BATTERY_OPTIMIZATION(
        title = "关闭电池优化与后台保活",
        required = true,
    );

    fun appliesToSdk(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= minApiLevel
}

/**
 * Extension point for Phase 2 elder UI worker to render the full minimalist Launcher screen
 * inside [LauncherActivity] without modifying AndroidManifest.xml or app/ files.
 */
fun interface ElderHomeScreenProvider {
    @Composable
    fun Content(
        container: AppContainer,
        onOpenDiagnostics: () -> Unit,
        onResetRole: () -> Unit,
    )
}
