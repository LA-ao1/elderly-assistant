package com.elderly.assistant.family

import com.elderly.assistant.core.network.AlertEventDto
import com.elderly.assistant.core.network.BillOrderDto
import com.elderly.assistant.core.network.ElderDeviceDto
import com.elderly.assistant.core.network.FamilyDto
import com.elderly.assistant.core.network.FamilyOverviewResponse
import com.elderly.assistant.core.network.FamilySyncResponse
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class SyncConnectionMode {
    DISCONNECTED,
    SSE_CONNECTED,
    POLLING_FALLBACK,
}

data class FamilyWorkspaceState(
    val connectionMode: SyncConnectionMode = SyncConnectionMode.DISCONNECTED,
    val family: FamilyDto? = null,
    val devices: List<ElderDeviceDto> = emptyList(),
    val alerts: List<AlertEventDto> = emptyList(),
    val bills: List<BillOrderDto> = emptyList(),
    val lastSyncTimestampMs: Long = 0L,
    val lastEventSummary: String? = null,
) {
    val unreadAlertsCount: Int
        get() = alerts.count { it.status.uppercase() != "ACKNOWLEDGED" }

    val pendingBillsCount: Int
        get() = bills.count { it.status.uppercase() == "PENDING" }
}

data class SyncMergeResult(
    val newAlerts: List<AlertEventDto>,
    val newBills: List<BillOrderDto>,
    val newDevices: List<ElderDeviceDto>,
)

/**
 * Thread-safe reactive state store for Family Mode shared between [FamilyGuardService]
 * sync engine and the 3-tab Family Workspace UI (tickets 004, 017, 018, 019).
 */
class FamilySyncStateStore {

    private val _state = MutableStateFlow(FamilyWorkspaceState())
    val state: StateFlow<FamilyWorkspaceState> = _state.asStateFlow()

    fun setConnectionMode(mode: SyncConnectionMode) {
        _state.update { it.copy(connectionMode = mode) }
    }

    fun applyOverview(overview: FamilyOverviewResponse) {
        _state.update { current ->
            current.copy(
                family = overview.family,
                devices = overview.devices.sortedByDescending { it.lastHeartbeat ?: it.createdAt },
            )
        }
    }

    fun replaceAlerts(items: List<AlertEventDto>) {
        _state.update { current ->
            current.copy(alerts = items.sortedByDescending { it.createdAt })
        }
    }

    fun replaceBills(items: List<BillOrderDto>) {
        _state.update { current ->
            current.copy(bills = items.sortedByDescending { it.createdAt })
        }
    }

    /**
     * Merges an incremental `/api/v1/family/sync?since=` response without losing or duplicating items.
     * Returns newly discovered alerts/bills/devices so callers can trigger notifications cleanly.
     */
    fun mergeSyncResponse(response: FamilySyncResponse, notifyOnInitialSeed: Boolean = false): SyncMergeResult {
        var newAlerts = emptyList<AlertEventDto>()
        var newBills = emptyList<BillOrderDto>()
        var newDevices = emptyList<ElderDeviceDto>()

        _state.update { current ->
            val wasSeeded = current.lastSyncTimestampMs > 0L

            val existingAlertIds = current.alerts.map { it.id }.toSet()
            val mergedAlerts = linkedMapOf<String, AlertEventDto>()
            current.alerts.forEach { mergedAlerts[it.id] = it }
            response.alerts.forEach { mergedAlerts[it.id] = it }

            val existingBillIds = current.bills.map { it.id }.toSet()
            val mergedBills = linkedMapOf<String, BillOrderDto>()
            current.bills.forEach { mergedBills[it.id] = it }
            response.bills.forEach { mergedBills[it.id] = it }

            val existingDeviceIds = current.devices.map { it.id }.toSet()
            val mergedDevices = linkedMapOf<String, ElderDeviceDto>()
            current.devices.forEach { mergedDevices[it.id] = it }
            response.devices.forEach { mergedDevices[it.id] = it }

            if (wasSeeded || notifyOnInitialSeed) {
                newAlerts = response.alerts.filter { it.id !in existingAlertIds }
                newBills = response.bills.filter { it.id !in existingBillIds }
                newDevices = response.devices.filter { it.id !in existingDeviceIds }
            }

            current.copy(
                alerts = mergedAlerts.values.sortedByDescending { it.createdAt },
                bills = mergedBills.values.sortedByDescending { it.createdAt },
                devices = mergedDevices.values.sortedByDescending { it.lastHeartbeat ?: it.createdAt },
                lastSyncTimestampMs = maxOf(current.lastSyncTimestampMs, response.serverTime),
            )
        }

        return SyncMergeResult(
            newAlerts = newAlerts,
            newBills = newBills,
            newDevices = newDevices,
        )
    }

    /**
     * Upserts a single alert (e.g. from SSE `NEW_ALERT`). Returns true if it was not yet in store.
     */
    fun upsertAlert(alert: AlertEventDto): Boolean {
        var isNew = false
        _state.update { current ->
            isNew = current.alerts.none { it.id == alert.id }
            val updated = current.alerts
                .filterNot { it.id == alert.id }
                .plus(alert)
                .sortedByDescending { it.createdAt }
            current.copy(
                alerts = updated,
                lastSyncTimestampMs = maxOf(current.lastSyncTimestampMs, alert.createdAt),
                lastEventSummary = "新预警：${alert.category ?: alert.riskLevel}",
            )
        }
        return isNew
    }

    /**
     * Upserts a single bill (e.g. from SSE `NEW_BILL` or local status update). Returns true if new.
     */
    fun upsertBill(bill: BillOrderDto): Boolean {
        var isNew = false
        _state.update { current ->
            isNew = current.bills.none { it.id == bill.id }
            val updated = current.bills
                .filterNot { it.id == bill.id }
                .plus(bill)
                .sortedByDescending { it.createdAt }
            current.copy(
                bills = updated,
                lastSyncTimestampMs = maxOf(current.lastSyncTimestampMs, bill.updatedAt),
                lastEventSummary = "缴费单更新：${bill.billType}",
            )
        }
        return isNew
    }

    fun upsertDevice(device: ElderDeviceDto): Boolean {
        var isNew = false
        _state.update { current ->
            isNew = current.devices.none { it.id == device.id }
            val updated = current.devices
                .filterNot { it.id == device.id }
                .plus(device)
                .sortedByDescending { it.lastHeartbeat ?: it.createdAt }
            current.copy(
                devices = updated,
                lastEventSummary = "绑定设备：${device.elderNickname}",
            )
        }
        return isNew
    }

    fun removeDevice(deviceId: String) {
        _state.update { current ->
            current.copy(devices = current.devices.filterNot { it.id == deviceId })
        }
    }

    fun markAlertAcknowledged(alertId: String) {
        _state.update { current ->
            current.copy(
                alerts = current.alerts.map { alert ->
                    if (alert.id == alertId) alert.copy(status = "ACKNOWLEDGED") else alert
                },
            )
        }
    }

    fun updateGuardPin(newPin: String) {
        _state.update { current ->
            current.copy(family = current.family?.copy(guardPin = newPin))
        }
    }

    fun reset() {
        _state.value = FamilyWorkspaceState()
    }
}
