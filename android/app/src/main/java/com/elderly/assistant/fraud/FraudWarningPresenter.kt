package com.elderly.assistant.fraud

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.elderly.assistant.R
import com.elderly.assistant.core.storage.SessionStore
import com.elderly.assistant.core.tts.TtsSpeaker
import com.elderly.assistant.overlay.FraudAlertOverlayPayload
import com.elderly.assistant.overlay.OverlayController

/**
 * Fallback high-priority local notifier invoked when [OverlayController] is unavailable
 * (e.g. accessibility overlay not attached yet).
 */
fun interface FraudFallbackNotifier {
    fun showFallbackNotification(payload: FraudAlertOverlayPayload)
}

/**
 * Presents fraud warnings through blocking [OverlayController] (with high-priority local
 * notification fallback) and loud elder-friendly [TtsSpeaker] playback (Ticket 016, spec §3.5.1).
 */
class FraudWarningPresenter(
    private val overlayControllerProvider: () -> OverlayController?,
    private val ttsSpeaker: TtsSpeaker,
    private val sessionStore: SessionStore,
    private val fallbackNotifier: FraudFallbackNotifier,
    private val onNavigateHome: () -> Unit = {},
    private val onDialEmergency: (String?) -> Unit = {},
) {
    fun presentWarning(
        channel: FraudChannel,
        sourceApp: String,
        riskLevel: FraudRiskLevel,
        category: String?,
        reasonForElder: String,
    ) {
        if (riskLevel == FraudRiskLevel.LOW) return

        val effectiveCategory = category?.takeIf(String::isNotBlank) ?: DEFAULT_CATEGORY
        val effectiveReason = reasonForElder.takeIf(String::isNotBlank)
            ?: defaultReasonForLevel(riskLevel)

        val payload = FraudAlertOverlayPayload(
            channel = channel.name,
            sourceApp = sourceApp.ifBlank { channel.name },
            riskLevel = riskLevel.name,
            category = effectiveCategory,
            reasonForElder = effectiveReason,
            emergencyPhone = sessionStore.emergencyPhone,
        )

        val overlay = overlayControllerProvider()
        val overlayShown = if (overlay != null) {
            runCatching {
                overlay.showFraudWarning(
                    payload = payload,
                    onDismissToHome = {
                        runCatching { overlay.hideFraudWarning() }
                        runCatching { ttsSpeaker.stop() }
                        runCatching { onNavigateHome() }
                    },
                    onCallFamily = {
                        runCatching { overlay.hideFraudWarning() }
                        runCatching { ttsSpeaker.stop() }
                        runCatching { onDialEmergency(sessionStore.emergencyPhone) }
                    },
                )
            }.isSuccess
        } else {
            false
        }

        if (!overlayShown) {
            runCatching { fallbackNotifier.showFallbackNotification(payload) }
        }

        val speechText = buildSpeechPrompt(riskLevel, effectiveReason)
        runCatching { ttsSpeaker.speak(speechText, interrupt = true) }
    }

    companion object {
        private const val DEFAULT_CATEGORY = "疑似诈骗"

        fun defaultReasonForLevel(riskLevel: FraudRiskLevel): String = when (riskLevel) {
            FraudRiskLevel.HIGH -> "检测到高风险诈骗特征，切勿转账或向陌生人透露验证码和密码"
            FraudRiskLevel.MEDIUM -> "这条信息可能不太安全，建议问问儿女再操作"
            FraudRiskLevel.LOW -> ""
        }

        fun buildSpeechPrompt(riskLevel: FraudRiskLevel, reasonForElder: String): String = when (riskLevel) {
            FraudRiskLevel.HIGH -> "注意防骗！检测到高风险诈骗提醒：$reasonForElder。请立刻停止操作，不要转账，可点击按钮联系儿女。"
            FraudRiskLevel.MEDIUM -> "安全提醒：$reasonForElder"
            FraudRiskLevel.LOW -> ""
        }
    }
}

/**
 * Android high-priority notification fallback when no AccessibilityOverlay is active.
 */
class AndroidFraudFallbackNotifier(
    context: Context,
) : FraudFallbackNotifier {

    private val appContext = context.applicationContext

    override fun showFallbackNotification(payload: FraudAlertOverlayPayload) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        ensureChannel(manager)

        val title = if (payload.riskLevel == FraudRiskLevel.HIGH.name) {
            "高危反诈警报：${payload.category}"
        } else {
            "反诈安全提醒：${payload.category}"
        }

        val launchIntent = appContext.packageManager
            .getLaunchIntentForPackage(appContext.packageName)
            ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP) }

        val contentPendingIntent = launchIntent?.let { intent ->
            PendingIntent.getActivity(
                appContext,
                NOTIFICATION_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(payload.reasonForElder)
            .setStyle(NotificationCompat.BigTextStyle().bigText(payload.reasonForElder))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setDefaults(NotificationCompat.DEFAULT_ALL)

        if (contentPendingIntent != null) {
            builder.setContentIntent(contentPendingIntent)
        }

        val phone = payload.emergencyPhone?.trim().orEmpty()
        if (phone.isNotEmpty()) {
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val dialPending = PendingIntent.getActivity(
                appContext,
                NOTIFICATION_DIAL_REQUEST_CODE,
                dialIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, "一键呼叫儿女", dialPending)
        }

        val notificationId = (System.currentTimeMillis() and 0x7FFFFFFF).toInt()
        manager.notify(notificationId, builder.build())
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "反诈高危警示通知",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "当悬浮警示遮罩不可用时，以高优先级通知提醒长辈防范诈骗"
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 400L, 200L, 400L)
            lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "elder_fraud_high_priority"
        private const val NOTIFICATION_REQUEST_CODE = 3101
        private const val NOTIFICATION_DIAL_REQUEST_CODE = 3102
    }
}

internal object FraudActionIntents {
    fun navigateToHome(context: Context) {
        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(homeIntent) }
    }

    fun callEmergencyFamily(context: Context, phone: String?) {
        val trimmed = phone?.trim().orEmpty()
        if (trimmed.isEmpty()) return
        val hasCallPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE,
        ) == PackageManager.PERMISSION_GRANTED
        val action = if (hasCallPermission) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:$trimmed")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }
}
