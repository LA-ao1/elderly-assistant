package com.elderly.assistant.core.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.elderly.assistant.BuildConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * EncryptedSharedPreferences-backed [SessionStore] (Ticket 003 / spec §3.1.1 & §3.1.2).
 */
class EncryptedSessionStore(
    context: Context,
    fileName: String = PREFS_FILE_NAME,
    defaultServerUrl: String = BuildConfig.DEFAULT_SERVER_URL,
) : SessionStore {

    private val json = Json { ignoreUnknownKeys = true }
    private val defaultUrl = InMemorySessionStore.normalizeBaseUrl(defaultServerUrl)

    private val prefs: SharedPreferences = createEncryptedPrefs(context.applicationContext, fileName)

    override var role: UserRole
        get() = prefs.getString(KEY_ROLE, UserRole.UNSET.name)
            ?.let { raw -> runCatching { UserRole.valueOf(raw) }.getOrDefault(UserRole.UNSET) }
            ?: UserRole.UNSET
        set(value) {
            prefs.edit().putString(KEY_ROLE, value.name).apply()
        }

    override var familyToken: String?
        get() = prefs.getString(KEY_FAMILY_TOKEN, null)
        set(value) {
            prefs.edit().putString(KEY_FAMILY_TOKEN, value).apply()
        }

    override var elderDeviceToken: String?
        get() = prefs.getString(KEY_ELDER_TOKEN, null)
        set(value) {
            prefs.edit().putString(KEY_ELDER_TOKEN, value).apply()
        }

    override var familyId: String?
        get() = prefs.getString(KEY_FAMILY_ID, null)
        set(value) {
            prefs.edit().putString(KEY_FAMILY_ID, value).apply()
        }

    override var familyName: String?
        get() = prefs.getString(KEY_FAMILY_NAME, null)
        set(value) {
            prefs.edit().putString(KEY_FAMILY_NAME, value).apply()
        }

    override var elderNickname: String?
        get() = prefs.getString(KEY_ELDER_NICKNAME, null)
        set(value) {
            prefs.edit().putString(KEY_ELDER_NICKNAME, value).apply()
        }

    override var guardPin: String
        get() = prefs.getString(KEY_GUARD_PIN, InMemorySessionStore.DEFAULT_GUARD_PIN)
            ?.takeIf { it.isNotBlank() }
            ?: InMemorySessionStore.DEFAULT_GUARD_PIN
        set(value) {
            prefs.edit().putString(KEY_GUARD_PIN, value).apply()
        }

    override var emergencyPhone: String?
        get() = prefs.getString(KEY_EMERGENCY_PHONE, null)
        set(value) {
            prefs.edit().putString(KEY_EMERGENCY_PHONE, value).apply()
        }

    override var serverBaseUrl: String
        get() = prefs.getString(KEY_SERVER_BASE_URL, defaultUrl)
            ?.takeIf { it.isNotBlank() }
            ?: defaultUrl
        set(value) {
            val normalized = InMemorySessionStore.normalizeBaseUrl(value)
            prefs.edit().putString(KEY_SERVER_BASE_URL, normalized).apply()
        }

    override var adsBlockedCount: Int
        get() = prefs.getInt(KEY_ADS_BLOCKED_COUNT, 0)
        set(value) {
            prefs.edit().putInt(KEY_ADS_BLOCKED_COUNT, value.coerceAtLeast(0)).apply()
        }

    override var pendingAdsBlockedDelta: Int
        get() = prefs.getInt(KEY_PENDING_ADS_DELTA, 0)
        set(value) {
            prefs.edit().putInt(KEY_PENDING_ADS_DELTA, value.coerceAtLeast(0)).apply()
        }

    override var currentRuleVersion: Int
        get() = prefs.getInt(KEY_RULE_VERSION, 0)
        set(value) {
            prefs.edit().putInt(KEY_RULE_VERSION, value.coerceAtLeast(0)).apply()
        }

    override fun getOrCreateDeviceUuid(): String {
        val existing = prefs.getString(KEY_DEVICE_UUID, null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DEVICE_UUID, created).apply()
        return created
    }

    override fun getDeviceUuidOrNull(): String? = prefs.getString(KEY_DEVICE_UUID, null)

    override fun getCachedBillAccount(billType: BillType): String? =
        getAllCachedBillAccounts()[billType]

    override fun saveCachedBillAccount(billType: BillType, accountNo: String) {
        val trimmed = accountNo.trim()
        if (trimmed.isEmpty()) return
        val current = getAllCachedBillAccounts().toMutableMap()
        current[billType] = trimmed
        val serialized = json.encodeToString(current.mapKeys { it.key.name })
        prefs.edit().putString(KEY_CACHED_BILL_ACCOUNTS, serialized).apply()
    }

    override fun getAllCachedBillAccounts(): Map<BillType, String> {
        val raw = prefs.getString(KEY_CACHED_BILL_ACCOUNTS, null) ?: return emptyMap()
        return runCatching {
            val rawMap = json.decodeFromString<Map<String, String>>(raw)
            rawMap.mapNotNull { (k, v) ->
                runCatching { BillType.valueOf(k) to v }.getOrNull()
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    override fun getOfflineAlertQueue(): List<OfflineAlertRecord> {
        val raw = prefs.getString(KEY_OFFLINE_ALERT_QUEUE, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<OfflineAlertRecord>>(raw)
        }.getOrDefault(emptyList())
    }

    override fun enqueueOfflineAlert(alert: OfflineAlertRecord) {
        val current = getOfflineAlertQueue().toMutableList()
        if (current.none { it.id == alert.id }) {
            current.add(alert)
            saveOfflineAlertQueue(current)
        }
    }

    override fun removeOfflineAlerts(ids: Set<String>) {
        if (ids.isEmpty()) return
        val updated = getOfflineAlertQueue().filterNot { it.id in ids }
        saveOfflineAlertQueue(updated)
    }

    override fun clearOfflineAlertQueue() {
        prefs.edit().remove(KEY_OFFLINE_ALERT_QUEUE).apply()
    }

    private fun saveOfflineAlertQueue(items: List<OfflineAlertRecord>) {
        val serialized = json.encodeToString(items)
        prefs.edit().putString(KEY_OFFLINE_ALERT_QUEUE, serialized).apply()
    }

    override fun clearAuth(keepDeviceUuid: Boolean) {
        val editor = prefs.edit()
            .remove(KEY_FAMILY_TOKEN)
            .remove(KEY_ELDER_TOKEN)
            .remove(KEY_FAMILY_ID)
            .remove(KEY_FAMILY_NAME)
            .remove(KEY_ELDER_NICKNAME)
            .remove(KEY_GUARD_PIN)
            .remove(KEY_EMERGENCY_PHONE)
        if (!keepDeviceUuid) {
            editor.remove(KEY_DEVICE_UUID)
        }
        editor.apply()
    }

    override fun resetRole() {
        clearAuth(keepDeviceUuid = true)
        role = UserRole.UNSET
    }

    companion object {
        private const val PREFS_FILE_NAME = "elderly_assistant_secure_session"
        private const val KEY_ROLE = "role"
        private const val KEY_DEVICE_UUID = "device_uuid"
        private const val KEY_FAMILY_TOKEN = "family_token"
        private const val KEY_ELDER_TOKEN = "elder_device_token"
        private const val KEY_FAMILY_ID = "family_id"
        private const val KEY_FAMILY_NAME = "family_name"
        private const val KEY_ELDER_NICKNAME = "elder_nickname"
        private const val KEY_GUARD_PIN = "guard_pin"
        private const val KEY_EMERGENCY_PHONE = "emergency_phone"
        private const val KEY_SERVER_BASE_URL = "server_base_url"
        private const val KEY_ADS_BLOCKED_COUNT = "ads_blocked_count"
        private const val KEY_PENDING_ADS_DELTA = "pending_ads_blocked_delta"
        private const val KEY_RULE_VERSION = "current_rule_version"
        private const val KEY_CACHED_BILL_ACCOUNTS = "cached_bill_accounts"
        private const val KEY_OFFLINE_ALERT_QUEUE = "offline_alert_queue"

        private fun createEncryptedPrefs(context: Context, fileName: String): SharedPreferences {
            return runCatching {
                val masterKey = MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    context,
                    fileName,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                )
            }.getOrElse {
                // Fallback only if Keystore is unavailable on a broken emulator/ROM
                context.getSharedPreferences("${fileName}_fallback", Context.MODE_PRIVATE)
            }
        }
    }
}
