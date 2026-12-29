package com.elderly.assistant.family

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.elderly.assistant.R
import com.elderly.assistant.core.network.AlertEventDto
import com.elderly.assistant.core.network.BillOrderDto
import com.elderly.assistant.elder.BillAmountParser
import com.elderly.assistant.elder.billTypeLabel
import java.util.Collections

/**
 * Abstraction for Family local notifications (mockable on JVM tests).
 */
interface FamilyEventNotifier {
    fun notifyAlert(alert: AlertEventDto)
    fun notifyNewBill(bill: BillOrderDto)
    fun notifyBindSuccess(elderNickname: String)
}

/**
 * High-priority lockscreen-visible Android notifications for Family Mode (spec §3.7, tickets 017/018/019).
 * Deduplicates by event ID so SSE + polling catch-up never double-rings.
 */
class AndroidFamilyAlertNotifier(
    context: Context,
) : FamilyEventNotifier {

    private val appContext = context.applicationContext
    private val notifiedAlertIds = Collections.synchronizedSet(mutableSetOf<String>())
    private val notifiedBillIds = Collections.synchronizedSet(mutableSetOf<String>())

    init {
        ensureChannels()
    }

    override fun notifyAlert(alert: AlertEventDto) {
        val risk = alert.riskLevel.uppercase()
        if (risk != "HIGH" && risk != "MEDIUM") return
        if (alert.status.uppercase() == "ACKNOWLEDGED") return
        if (!notifiedAlertIds.add(alert.id)) return

        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val riskLabel = if (risk == "HIGH") "【高危诈骗预警】" else "【疑似风险预警】"
        val channelLabel = alertChannelDisplay(alert.channel)
        val source = alert.sourceApp?.takeIf { it.isNotBlank() } ?: channelLabel

        val notification = NotificationCompat.Builder(
            appContext,
            FamilyGuardService.CHANNEL_HIGH_RISK_ALERT,
        )
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("$riskLabel $source")
            .setContentText(alert.summary)
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    buildString {
                        append(alert.summary)
                        if (!alert.aiReason.isNullOrBlank()) {
                            append("\nAI 判因：").append(alert.aiReason)
                        }
                    },
                ),
            )
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(buildOpenFamilyPendingIntent(alert.id.hashCode()))
            .build()

        manager.notify(ALERT_NOTIFICATION_BASE + (alert.id.hashCode() and 0x0FFF), notification)
    }

    override fun notifyNewBill(bill: BillOrderDto) {
        if (bill.status.uppercase() != "PENDING") return
        if (!notifiedBillIds.add(bill.id)) return

        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val typeLabel = billTypeLabel(bill.billType)
        val amount = BillAmountParser.formatCentsToYuan(bill.amountCents)

        val notification = NotificationCompat.Builder(appContext, CHANNEL_FAMILY_UPDATES)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("长辈发来新代缴账单：$typeLabel ¥$amount")
            .setContentText("户号：${bill.accountNo}，点此查看并一键复制户号")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(NotificationCompat.DEFAULT_SOUND or NotificationCompat.DEFAULT_VIBRATE)
            .setAutoCancel(true)
            .setContentIntent(buildOpenFamilyPendingIntent(bill.id.hashCode()))
            .build()

        manager.notify(BILL_NOTIFICATION_BASE + (bill.id.hashCode() and 0x0FFF), notification)
    }

    override fun notifyBindSuccess(elderNickname: String) {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val notification = NotificationCompat.Builder(appContext, CHANNEL_FAMILY_UPDATES)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("长辈设备绑定成功")
            .setContentText("“$elderNickname”已加入家庭看护，正在实时守护中")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(buildOpenFamilyPendingIntent(9901))
            .build()

        manager.notify(BIND_NOTIFICATION_ID, notification)
    }

    private fun ensureChannels() {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val highAlertChannel = NotificationChannel(
            FamilyGuardService.CHANNEL_HIGH_RISK_ALERT,
            "高危反诈紧急预警",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "长辈触发高/中危疑似诈骗事件时的高优先级响铃与震动提醒"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 600)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val updatesChannel = NotificationChannel(
            CHANNEL_FAMILY_UPDATES,
            "代缴账单与绑定提醒",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "长辈提交生活缴费单或完成看护绑定时的实时提醒"
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(highAlertChannel)
        manager.createNotificationChannel(updatesChannel)
    }

    private fun buildOpenFamilyPendingIntent(requestCode: Int): PendingIntent {
        val intent = Intent(appContext, FamilyMainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        const val CHANNEL_FAMILY_UPDATES = "family_biz_updates"
        private const val ALERT_NOTIFICATION_BASE = 3000
        private const val BILL_NOTIFICATION_BASE = 5000
        private const val BIND_NOTIFICATION_ID = 7001
    }
}

fun alertChannelDisplay(channel: String): String = when (channel.uppercase()) {
    "SMS" -> "短信监测"
    "CALL" -> "来电监测"
    "SCREEN" -> "屏幕监测"
    else -> channel
}
