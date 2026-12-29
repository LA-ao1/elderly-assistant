package com.elderly.assistant.core.storage

import com.elderly.assistant.BuildConfig
import java.util.UUID

/**
 * Abstraction for persistent client session & local configuration storage.
 * Backed by [EncryptedSessionStore] on Android and [InMemorySessionStore] in unit tests.
 */
interface SessionStore {
    var role: UserRole
    var familyToken: String?
    var elderDeviceToken: String?
    var familyId: String?
    var familyName: String?
    var elderNickname: String?
    var guardPin: String
    var emergencyPhone: String?
    var serverBaseUrl: String
    var adsBlockedCount: Int
    var pendingAdsBlockedDelta: Int
    var currentRuleVersion: Int

    /**
     * Returns the stable UUID v4 for this device, generating and persisting one if absent.
     */
    fun getOrCreateDeviceUuid(): String

    /**
     * Returns the current device UUID if already generated, without creating a new one.
     */
    fun getDeviceUuidOrNull(): String?

    /**
     * Returns the active Bearer token matching the current [role].
     */
    fun activeAuthToken(): String? = when (role) {
        UserRole.ELDER -> elderDeviceToken
        UserRole.FAMILY -> familyToken
        UserRole.UNSET -> familyToken ?: elderDeviceToken
    }

    fun isBoundAsElder(): Boolean = role == UserRole.ELDER && !elderDeviceToken.isNullOrBlank()

    fun isLoggedInAsFamily(): Boolean = role == UserRole.FAMILY && !familyToken.isNullOrBlank()

    fun incrementAdsBlocked(delta: Int = 1) {
        if (delta <= 0) return
        adsBlockedCount += delta
        pendingAdsBlockedDelta += delta
    }

    fun consumePendingAdsBlockedDelta(): Int {
        val delta = pendingAdsBlockedDelta
        pendingAdsBlockedDelta = 0
        return delta
    }

    fun getCachedBillAccount(billType: BillType): String?
    fun saveCachedBillAccount(billType: BillType, accountNo: String)
    fun getAllCachedBillAccounts(): Map<BillType, String>

    fun getOfflineAlertQueue(): List<OfflineAlertRecord>
    fun enqueueOfflineAlert(alert: OfflineAlertRecord)
    fun removeOfflineAlerts(ids: Set<String>)
    fun clearOfflineAlertQueue()

    /**
     * Clears auth tokens and family metadata (e.g. on unbind or logout).
     */
    fun clearAuth(keepDeviceUuid: Boolean = true)

    /**
     * Resets role back to [UserRole.UNSET] and clears auth tokens.
     */
    fun resetRole()
}

/**
 * Pure JVM in-memory [SessionStore] for deterministic unit tests.
 */
class InMemorySessionStore(
    defaultServerUrl: String = BuildConfig.DEFAULT_SERVER_URL,
) : SessionStore {
    override var role: UserRole = UserRole.UNSET
    override var familyToken: String? = null
    override var elderDeviceToken: String? = null
    override var familyId: String? = null
    override var familyName: String? = null
    override var elderNickname: String? = null
    override var guardPin: String = DEFAULT_GUARD_PIN
    override var emergencyPhone: String? = null
    override var serverBaseUrl: String = normalizeBaseUrl(defaultServerUrl)
        set(value) {
            field = normalizeBaseUrl(value)
        }
    override var adsBlockedCount: Int = 0
    override var pendingAdsBlockedDelta: Int = 0
    override var currentRuleVersion: Int = 0

    private var deviceUuid: String? = null
    private val billAccounts = mutableMapOf<BillType, String>()
    private val offlineAlerts = mutableListOf<OfflineAlertRecord>()

    override fun getOrCreateDeviceUuid(): String {
        val existing = deviceUuid
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        deviceUuid = created
        return created
    }

    override fun getDeviceUuidOrNull(): String? = deviceUuid

    override fun getCachedBillAccount(billType: BillType): String? = billAccounts[billType]

    override fun saveCachedBillAccount(billType: BillType, accountNo: String) {
        val trimmed = accountNo.trim()
        if (trimmed.isNotEmpty()) {
            billAccounts[billType] = trimmed
        }
    }

    override fun getAllCachedBillAccounts(): Map<BillType, String> = billAccounts.toMap()

    override fun getOfflineAlertQueue(): List<OfflineAlertRecord> = offlineAlerts.toList()

    override fun enqueueOfflineAlert(alert: OfflineAlertRecord) {
        if (offlineAlerts.none { it.id == alert.id }) {
            offlineAlerts.add(alert)
        }
    }

    override fun removeOfflineAlerts(ids: Set<String>) {
        offlineAlerts.removeAll { it.id in ids }
    }

    override fun clearOfflineAlertQueue() {
        offlineAlerts.clear()
    }

    override fun clearAuth(keepDeviceUuid: Boolean) {
        familyToken = null
        elderDeviceToken = null
        familyId = null
        familyName = null
        elderNickname = null
        guardPin = DEFAULT_GUARD_PIN
        emergencyPhone = null
        if (!keepDeviceUuid) {
            deviceUuid = null
        }
    }

    override fun resetRole() {
        clearAuth(keepDeviceUuid = true)
        role = UserRole.UNSET
    }

    companion object {
        const val DEFAULT_GUARD_PIN = "1234"

        fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim().removeSuffix("/")
            return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "http://$trimmed"
            }
        }
    }
}
