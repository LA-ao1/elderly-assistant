package com.elderly.assistant.elder

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Simple key-value storage abstraction so local repositories can be cleanly unit-tested on JVM.
 */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

class InMemoryKeyValueStore : KeyValueStore {
    private val map = mutableMapOf<String, String>()
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String) {
        map[key] = value
    }

    override fun remove(key: String) {
        map.remove(key)
    }
}

class SharedPreferencesKeyValueStore(
    context: Context,
    prefsName: String,
) : KeyValueStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

@Serializable
data class MedicationReminder(
    val id: String,
    val label: String,
    val hour: Int,
    val minute: Int,
    val enabled: Boolean = true,
) {
    fun formattedTime(): String =
        "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"
}

@Serializable
data class DailyMedicationCheckIn(
    val dateKey: String,
    val checkedReminderIds: Set<String> = emptySet(),
    val lastCheckedAtMs: Long? = null,
)

sealed class AddReminderResult {
    data class Added(val reminder: MedicationReminder) : AddReminderResult()
    data object LimitReached : AddReminderResult()
    data class InvalidInput(val reason: String) : AddReminderResult()
}

/**
 * Strictly local-only P2 medication reminder & daily check-in repository (spec §3.8, ticket 022).
 * Enforces max 3 fixed daily reminder slots and never uploads medical data to the server.
 */
class MedicationRepository(
    private val store: KeyValueStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    constructor(
        context: Context,
        clock: () -> Long = { System.currentTimeMillis() },
    ) : this(
        store = SharedPreferencesKeyValueStore(context, PREFS_NAME),
        clock = clock,
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun listReminders(): List<MedicationReminder> {
        val raw = store.getString(KEY_REMINDERS) ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<MedicationReminder>>(raw)
        }.getOrDefault(emptyList())
            .sortedWith(compareBy<MedicationReminder> { it.hour }.thenBy { it.minute })
    }

    fun addReminder(label: String, hour: Int, minute: Int): AddReminderResult {
        val current = listReminders()
        if (current.size >= MAX_REMINDERS) {
            return AddReminderResult.LimitReached
        }
        val cleanLabel = label.trim().ifEmpty { "按时吃药" }
        if (hour !in 0..23 || minute !in 0..59) {
            return AddReminderResult.InvalidInput("时间格式不正确")
        }

        val created = MedicationReminder(
            id = "med_${UUID.randomUUID().toString().take(8)}",
            label = cleanLabel,
            hour = hour,
            minute = minute,
            enabled = true,
        )
        saveReminders(current + created)
        return AddReminderResult.Added(created)
    }

    fun toggleReminder(reminderId: String, enabled: Boolean): List<MedicationReminder> {
        val updated = listReminders().map {
            if (it.id == reminderId) it.copy(enabled = enabled) else it
        }
        saveReminders(updated)
        return updated
    }

    fun deleteReminder(reminderId: String): List<MedicationReminder> {
        val updated = listReminders().filterNot { it.id == reminderId }
        saveReminders(updated)
        return updated
    }

    fun getTodayCheckIn(dateKey: String = todayDateKey()): DailyMedicationCheckIn {
        val raw = store.getString(KEY_CHECK_IN) ?: return DailyMedicationCheckIn(dateKey = dateKey)
        val parsed = runCatching {
            json.decodeFromString<DailyMedicationCheckIn>(raw)
        }.getOrNull()
        return if (parsed != null && parsed.dateKey == dateKey) {
            parsed
        } else {
            DailyMedicationCheckIn(dateKey = dateKey)
        }
    }

    fun isCheckedInToday(reminderId: String, dateKey: String = todayDateKey()): Boolean {
        return reminderId in getTodayCheckIn(dateKey).checkedReminderIds
    }

    fun checkIn(reminderId: String, dateKey: String = todayDateKey()): DailyMedicationCheckIn {
        val current = getTodayCheckIn(dateKey)
        val updated = current.copy(
            checkedReminderIds = current.checkedReminderIds + reminderId,
            lastCheckedAtMs = clock(),
        )
        store.putString(KEY_CHECK_IN, json.encodeToString(updated))
        return updated
    }

    fun checkInAllEnabledToday(dateKey: String = todayDateKey()): DailyMedicationCheckIn {
        val enabledIds = listReminders().filter { it.enabled }.map { it.id }.toSet()
        val idsToMark = enabledIds.ifEmpty { setOf(GENERAL_CHECK_IN_ID) }
        val current = getTodayCheckIn(dateKey)
        val updated = current.copy(
            checkedReminderIds = current.checkedReminderIds + idsToMark,
            lastCheckedAtMs = clock(),
        )
        store.putString(KEY_CHECK_IN, json.encodeToString(updated))
        return updated
    }

    fun todayDateKey(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        return fmt.format(Date(clock()))
    }

    private fun saveReminders(list: List<MedicationReminder>) {
        store.putString(KEY_REMINDERS, json.encodeToString(list.take(MAX_REMINDERS)))
    }

    companion object {
        const val MAX_REMINDERS = 3
        const val GENERAL_CHECK_IN_ID = "daily_general"
        private const val PREFS_NAME = "elder_health_local_medication"
        private const val KEY_REMINDERS = "medication_reminders"
        private const val KEY_CHECK_IN = "medication_daily_checkin"
    }
}
