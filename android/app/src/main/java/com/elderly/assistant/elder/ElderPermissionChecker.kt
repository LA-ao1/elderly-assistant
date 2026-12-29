package com.elderly.assistant.elder

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.content.ContextCompat
import com.elderly.assistant.accessibility.ElderAccessibilityService

data class PermissionStatusDetail(
    val item: PermissionCheckItem,
    val granted: Boolean,
    val guideSteps: String,
    val actionLabel: String,
)

/**
 * Checks and launches system settings for the 7 child-assisted permission checklist items
 * (spec §3.1.3, review §2.1, ticket 005).
 */
object ElderPermissionChecker {

    fun inspectAll(context: Context): List<PermissionStatusDetail> {
        return PermissionCheckItem.entries
            .filter { it.appliesToSdk(Build.VERSION.SDK_INT) }
            .map { item ->
                PermissionStatusDetail(
                    item = item,
                    granted = isGranted(context, item),
                    guideSteps = guideStepsFor(item),
                    actionLabel = actionLabelFor(item),
                )
            }
    }

    fun isGranted(context: Context, item: PermissionCheckItem): Boolean = when (item) {
        PermissionCheckItem.ANDROID_13_RESTRICTED_SETTINGS -> {
            // Once Accessibility Service can be enabled on Android 13+, restricted settings are unlocked.
            isAccessibilityEnabled(context)
        }
        PermissionCheckItem.ACCESSIBILITY_SERVICE -> isAccessibilityEnabled(context)
        PermissionCheckItem.DEFAULT_HOME_LAUNCHER -> isDefaultHomeLauncher(context)
        PermissionCheckItem.CALL_SCREENING_ROLE -> isCallScreeningRoleHeld(context)
        PermissionCheckItem.SMS_PERMISSION -> hasSmsPermissions(context)
        PermissionCheckItem.MICROPHONE_PERMISSION -> hasMicrophonePermission(context)
        PermissionCheckItem.BATTERY_OPTIMIZATION -> isIgnoringBatteryOptimizations(context)
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        val manager = context.getSystemService(AccessibilityManager::class.java)
        val expectedPackage = context.packageName
        val expectedClass = ElderAccessibilityService::class.java.name

        val enabledList = runCatching {
            manager?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        }.getOrNull().orEmpty()

        if (enabledList.any { info ->
                val serviceInfo = info.resolveInfo?.serviceInfo
                serviceInfo?.packageName == expectedPackage &&
                    (serviceInfo.name == expectedClass || serviceInfo.name.endsWith("ElderAccessibilityService"))
            }
        ) {
            return true
        }

        val secureValue = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
        }.getOrNull().orEmpty()

        return secureValue.contains(expectedPackage) &&
            secureValue.contains("ElderAccessibilityService")
    }

    fun isDefaultHomeLauncher(context: Context): Boolean {
        val roleManager = context.getSystemService(RoleManager::class.java)
        if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
            if (roleManager.isRoleHeld(RoleManager.ROLE_HOME)) return true
        }
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        return resolved?.activityInfo?.packageName == context.packageName
    }

    fun isCallScreeningRoleHeld(context: Context): Boolean {
        val roleManager = context.getSystemService(RoleManager::class.java) ?: return false
        return roleManager.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) &&
            roleManager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
    }

    fun hasSmsPermissions(context: Context): Boolean {
        val receive = ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) ==
            PackageManager.PERMISSION_GRANTED
        val read = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) ==
            PackageManager.PERMISSION_GRANTED
        return receive && read
    }

    fun hasMicrophonePermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun createAppDetailsIntent(context: Context): Intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun createAccessibilitySettingsIntent(): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun createHomeRoleIntent(context: Context): Intent {
        val roleManager = context.getSystemService(RoleManager::class.java)
        if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
            return roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME)
        }
        return Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun createCallScreeningRoleIntent(context: Context): Intent? {
        val roleManager = context.getSystemService(RoleManager::class.java) ?: return null
        if (!roleManager.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) return null
        return roleManager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
    }

    fun createBatteryOptimizationIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Best-effort shortcuts for Chinese ROM background autostart / keep-alive pages (spec §3.1.3 & §6.3).
     */
    fun openRomAutoStartSettings(context: Context): Boolean {
        val candidates = listOf(
            // Xiaomi MIUI / HyperOS
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            // Huawei HarmonyOS / EMUI
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            // OPPO ColorOS
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"),
            // Vivo OriginOS / FuntouchOS
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            // Honor
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        )
        for (component in candidates) {
            val intent = Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolved = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            if (resolved != null) {
                val ok = runCatching { context.startActivity(intent) }.isSuccess
                if (ok) return true
            }
        }
        return runCatching { context.startActivity(createAppDetailsIntent(context)) }.isSuccess
    }

    private fun guideStepsFor(item: PermissionCheckItem): String = when (item) {
        PermissionCheckItem.ANDROID_13_RESTRICTED_SETTINGS ->
            "【Android 13+ 图解】点下方按钮打开应用信息 → 点右上角“三个点”图标 → 选择“允许受限制的设置”并验证锁屏密码。完成后即可开启第 2 项无障碍服务。"
        PermissionCheckItem.ACCESSIBILITY_SERVICE ->
            "点下方按钮进入无障碍设置 → 找到“已下载的应用” → 开启“长辈掌上助手守护与教学服务”，用于悬浮指路、跳过广告与高危防骗。"
        PermissionCheckItem.DEFAULT_HOME_LAUNCHER ->
            "将本助手设为默认主屏幕，长辈每次按 Home 键都能直接回到清晰的大字极简桌面。"
        PermissionCheckItem.CALL_SCREENING_ROLE ->
            "在弹窗中选择“长辈掌上助手”作为默认来电骚扰拦截应用，可自动拒接黑名单高危诈骗来电。"
        PermissionCheckItem.SMS_PERMISSION ->
            "允许读取陌生诈骗短信并及时弹大字警示与播报（不会删除或拦截正常短信）。"
        PermissionCheckItem.MICROPHONE_PERMISSION ->
            "允许使用麦克风，长辈点桌面中间大按钮说话就能一步步学操作。"
        PermissionCheckItem.BATTERY_OPTIMIZATION ->
            "选择“允许/无限制”关闭省电限制；国产手机请同时点“国产 ROM 自启动指引”开启后台自启动并在多任务列表加锁。"
    }

    private fun actionLabelFor(item: PermissionCheckItem): String = when (item) {
        PermissionCheckItem.ANDROID_13_RESTRICTED_SETTINGS -> "去应用信息解锁受限设置"
        PermissionCheckItem.ACCESSIBILITY_SERVICE -> "去开启无障碍服务"
        PermissionCheckItem.DEFAULT_HOME_LAUNCHER -> "设为默认极简桌面"
        PermissionCheckItem.CALL_SCREENING_ROLE -> "开启来电骚扰拦截"
        PermissionCheckItem.SMS_PERMISSION -> "授予短信监测权限"
        PermissionCheckItem.MICROPHONE_PERMISSION -> "授予麦克风权限"
        PermissionCheckItem.BATTERY_OPTIMIZATION -> "关闭电池优化限制"
    }
}
