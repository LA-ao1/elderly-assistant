package com.elderly.assistant.family

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.elderly.assistant.R
import com.elderly.assistant.app.ElderlyApplication

/**
 * Family mode keep-alive Foreground Service (spec §3.7 & review §1.4).
 * Declares `dataSync|specialUse` foregroundServiceType in AndroidManifest.xml.
 * Phase 2 family sync worker registers [FamilyGuardSyncDelegate] on [AppContainer]
 * to drive SSE streaming + 5-second fallback polling inside this service lifecycle.
 */
class FamilyGuardService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureGuardianChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildPersistentNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val app = application as? ElderlyApplication
        app?.container?.familyGuardSyncDelegate?.onGuardServiceStarted(applicationContext, app.container)

        return START_STICKY
    }

    override fun onDestroy() {
        val app = application as? ElderlyApplication
        app?.container?.familyGuardSyncDelegate?.onGuardServiceStopped()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureGuardianChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val guardianChannel = NotificationChannel(
            CHANNEL_GUARDIAN_KEEPALIVE,
            "长辈看护常驻守护",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "保持家人端与服务端实时连接，及时接收长辈安全预警与代缴通知"
            setShowBadge(false)
        }
        val highAlertChannel = NotificationChannel(
            CHANNEL_HIGH_RISK_ALERT,
            "高危反诈紧急预警",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "长辈触发高危疑似诈骗事件时的高优先级响铃与震动提醒"
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(guardianChannel)
        manager.createNotificationChannel(highAlertChannel)
    }

    private fun buildPersistentNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_GUARDIAN_KEEPALIVE)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("长辈看护守护中")
            .setContentText("正在实时监测安全预警与生活缴费提醒")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val CHANNEL_GUARDIAN_KEEPALIVE = "family_guardian_keepalive"
        const val CHANNEL_HIGH_RISK_ALERT = "family_high_risk_alert"
        const val NOTIFICATION_ID = 1001
    }
}
