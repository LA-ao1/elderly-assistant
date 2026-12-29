package com.elderly.assistant.elder

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.elderly.assistant.R
import com.elderly.assistant.app.ElderlyApplication
import java.util.Calendar

/**
 * Local [AlarmManager] scheduler for up to 3 daily medication reminders (spec §3.8, ticket 022).
 */
object MedicationAlarmScheduler {

    const val ACTION_MEDICATION_ALARM = "com.elderly.assistant.action.MEDICATION_REMINDER_ALARM"
    const val EXTRA_REMINDER_ID = "extra_reminder_id"
    const val EXTRA_REMINDER_LABEL = "extra_reminder_label"
    const val EXTRA_REMINDER_HOUR = "extra_reminder_hour"
    const val EXTRA_REMINDER_MINUTE = "extra_reminder_minute"
    const val CHANNEL_MEDICATION_ALARM = "elder_medication_alarm"

    fun rescheduleAll(context: Context, reminders: List<MedicationReminder>) {
        // Cancel existing slots first to avoid stale alarms.
        for (slot in 0 until MedicationRepository.MAX_REMINDERS) {
            cancelSlot(context, slot)
        }
        reminders.take(MedicationRepository.MAX_REMINDERS).forEachIndexed { index, reminder ->
            if (reminder.enabled) {
                scheduleSingle(context, index, reminder)
            }
        }
    }

    fun scheduleSingle(
        context: Context,
        slotIndex: Int,
        reminder: MedicationReminder,
        forceTomorrow: Boolean = false,
    ) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val triggerAtMs = computeNextTriggerMillis(
            hour = reminder.hour,
            minute = reminder.minute,
            nowMs = System.currentTimeMillis(),
            forceTomorrow = forceTomorrow,
        )
        val pendingIntent = buildPendingIntent(context, slotIndex, reminder)

        val canScheduleExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            alarmManager.canScheduleExactAlarms()

        runCatching {
            if (canScheduleExact) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMs,
                    pendingIntent,
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMs,
                    pendingIntent,
                )
            }
        }.onFailure {
            runCatching {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMs,
                    pendingIntent,
                )
            }
        }
    }

    fun cancelSlot(context: Context, slotIndex: Int) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, MedicationAlarmReceiver::class.java).apply {
            action = ACTION_MEDICATION_ALARM
        }
        val pi = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_BASE + slotIndex,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (pi != null) {
            alarmManager.cancel(pi)
            pi.cancel()
        }
    }

    internal fun computeNextTriggerMillis(
        hour: Int,
        minute: Int,
        nowMs: Long,
        forceTomorrow: Boolean = false,
    ): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (forceTomorrow || cal.timeInMillis <= nowMs) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun buildPendingIntent(
        context: Context,
        slotIndex: Int,
        reminder: MedicationReminder,
    ): PendingIntent {
        val intent = Intent(context, MedicationAlarmReceiver::class.java).apply {
            action = ACTION_MEDICATION_ALARM
            putExtra(EXTRA_REMINDER_ID, reminder.id)
            putExtra(EXTRA_REMINDER_LABEL, reminder.label)
            putExtra(EXTRA_REMINDER_HOUR, reminder.hour)
            putExtra(EXTRA_REMINDER_MINUTE, reminder.minute)
        }
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_BASE + slotIndex,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private const val REQUEST_CODE_BASE = 2200
}

/**
 * Receives scheduled medication alarms and device boot broadcasts to restore reminders (ticket 022).
 */
class MedicationAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val repo = MedicationRepository(context)
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                MedicationAlarmScheduler.rescheduleAll(context, repo.listReminders())
            }
            MedicationAlarmScheduler.ACTION_MEDICATION_ALARM -> {
                val reminderId = intent.getStringExtra(MedicationAlarmScheduler.EXTRA_REMINDER_ID) ?: return
                val label = intent.getStringExtra(MedicationAlarmScheduler.EXTRA_REMINDER_LABEL) ?: "按时吃药"

                // Schedule next day's occurrence for all enabled reminders.
                val reminders = repo.listReminders()
                val slotIndex = reminders.indexOfFirst { it.id == reminderId }
                if (slotIndex >= 0 && reminders[slotIndex].enabled) {
                    MedicationAlarmScheduler.scheduleSingle(
                        context = context,
                        slotIndex = slotIndex,
                        reminder = reminders[slotIndex],
                        forceTomorrow = true,
                    )
                }

                // Do not duplicate alarm popup/speech if already checked in today.
                if (repo.isCheckedInToday(reminderId)) return

                showMedicationNotification(context, reminderId, label)
                val app = context.applicationContext as? ElderlyApplication
                app?.container?.ttsManager?.speak(
                    "到点啦，请记得${label}，吃完药记得点一下我已吃药",
                    interrupt = true,
                )
            }
        }
    }

    private fun showMedicationNotification(context: Context, reminderId: String, label: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            MedicationAlarmScheduler.CHANNEL_MEDICATION_ALARM,
            "长辈用药准点提醒",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "每日用药时间提醒与语音播报"
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)

        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, LauncherActivity::class.java)
        launchIntent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP

        val contentIntent = PendingIntent.getActivity(
            context,
            reminderId.hashCode(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(
            context,
            MedicationAlarmScheduler.CHANNEL_MEDICATION_ALARM,
        )
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("吃药时间到啦：$label")
            .setContentText("请按时服药，完成后打开助手点“我已吃药”打卡")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()

        manager.notify(2250 + (reminderId.hashCode() and 0xFF), notification)
    }
}
