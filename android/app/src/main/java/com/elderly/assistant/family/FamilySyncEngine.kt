package com.elderly.assistant.family

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.elderly.assistant.app.AppContainer
import com.elderly.assistant.core.network.AlertEventDto
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.BillOrderDto
import com.elderly.assistant.core.network.ElderDeviceDto
import com.elderly.assistant.core.network.ElderlyApiService
import com.elderly.assistant.core.network.FamilySseEvent
import com.elderly.assistant.core.network.safeApiCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive

/**
 * Dual-mode Family realtime sync engine (spec §3.7, review §1.4, ticket 017):
 * - Primary: SSE long connection (`GET /api/v1/family/events/stream`)
 * - Fallback: On SSE disconnect, switches immediately to **5-second short polling**
 *   (`GET /api/v1/family/sync?since=`) while reconnecting SSE with exponential backoff
 *   (2s -> 4s -> 8s -> 16s -> max 30s).
 * - Immediately fires high-priority notifications for HIGH/MEDIUM alerts, NEW_BILL, BIND_SUCCESS.
 */
class FamilySyncEngine(
    private val sseEventsProvider: () -> Flow<FamilySseEvent>,
    private val apiServiceProvider: () -> ElderlyApiService,
    val stateStore: FamilySyncStateStore,
    private val notifier: FamilyEventNotifier,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS,
    private val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private var engineJob: Job? = null

    fun start(scope: CoroutineScope) {
        if (engineJob?.isActive == true) return
        engineJob = scope.launch {
            // Initial snapshot sync to hydrate UI and establish `since` baseline.
            performInitialHydration()

            var backoffMs = initialBackoffMs
            var pollingJob: Job? = null

            while (isActive) {
                var connectedInThisAttempt = false
                try {
                    sseEventsProvider().collect { event ->
                        when (event) {
                            is FamilySseEvent.Connected -> {
                                connectedInThisAttempt = true
                                backoffMs = initialBackoffMs
                                pollingJob?.cancel()
                                pollingJob = null
                                stateStore.setConnectionMode(SyncConnectionMode.SSE_CONNECTED)
                                // Catch up any events missed during disconnect window.
                                performIncrementalSync(notifyNewItems = true)
                            }
                            is FamilySseEvent.NewAlert -> handleSseAlert(event.rawJson)
                            is FamilySseEvent.NewBill -> handleSseBill(event.rawJson)
                            is FamilySseEvent.BindSuccess -> handleSseBindSuccess(event.rawJson)
                            is FamilySseEvent.Heartbeat -> Unit
                            is FamilySseEvent.Unknown -> Unit
                            is FamilySseEvent.Disconnected -> {
                                stateStore.setConnectionMode(SyncConnectionMode.POLLING_FALLBACK)
                                if (pollingJob?.isActive != true) {
                                    pollingJob = launchFallbackPoller(this)
                                }
                            }
                        }
                    }
                } catch (ce: CancellationException) {
                    pollingJob?.cancel()
                    throw ce
                } catch (_: Throwable) {
                    // Treated same as SSE disconnect below.
                }

                // SSE stream ended or failed -> ensure 5s short-polling is active during backoff wait.
                stateStore.setConnectionMode(SyncConnectionMode.POLLING_FALLBACK)
                if (pollingJob?.isActive != true) {
                    pollingJob = launchFallbackPoller(this)
                }

                if (connectedInThisAttempt) {
                    backoffMs = initialBackoffMs
                }
                delay(backoffMs)
                backoffMs = (backoffMs * 2L).coerceAtMost(maxBackoffMs)
            }
            pollingJob?.cancel()
        }
    }

    fun stop() {
        engineJob?.cancel()
        engineJob = null
        stateStore.setConnectionMode(SyncConnectionMode.DISCONNECTED)
    }

    private fun launchFallbackPoller(parentScope: CoroutineScope): Job {
        return parentScope.launch {
            while (isActive) {
                performIncrementalSync(notifyNewItems = true)
                delay(pollIntervalMs)
            }
        }
    }

    private suspend fun performInitialHydration() {
        val api = apiServiceProvider()
        when (val ov = safeApiCall { api.getFamilyOverview() }) {
            is ApiResult.Success -> stateStore.applyOverview(ov.data)
            else -> Unit
        }
        performIncrementalSync(notifyNewItems = false)
    }

    internal suspend fun performIncrementalSync(notifyNewItems: Boolean) {
        val since = stateStore.state.value.lastSyncTimestampMs
        val res = safeApiCall { apiServiceProvider().syncFamily(since) }
        if (res is ApiResult.Success) {
            val merged = stateStore.mergeSyncResponse(res.data, notifyOnInitialSeed = notifyNewItems)
            if (notifyNewItems) {
                merged.newAlerts.forEach { alert ->
                    val risk = alert.riskLevel.uppercase()
                    if (risk == "HIGH" || risk == "MEDIUM") {
                        notifier.notifyAlert(alert)
                    }
                }
                merged.newBills.forEach { bill ->
                    if (bill.status.uppercase() == "PENDING") {
                        notifier.notifyNewBill(bill)
                    }
                }
                merged.newDevices.forEach { device ->
                    notifier.notifyBindSuccess(device.elderNickname)
                }
            }
        }
    }

    private fun handleSseAlert(rawJson: String) {
        val alert = parseSseAlert(rawJson) ?: return
        val isNew = stateStore.upsertAlert(alert)
        val risk = alert.riskLevel.uppercase()
        if (isNew && (risk == "HIGH" || risk == "MEDIUM")) {
            notifier.notifyAlert(alert)
        }
    }

    private fun handleSseBill(rawJson: String) {
        val bill = parseSseBill(rawJson) ?: return
        val isNew = stateStore.upsertBill(bill)
        if (isNew && bill.status.uppercase() == "PENDING") {
            notifier.notifyNewBill(bill)
        }
    }

    private suspend fun handleSseBindSuccess(rawJson: String) {
        val parsedDevice = parseSseDevice(rawJson)
        if (parsedDevice != null) {
            stateStore.upsertDevice(parsedDevice)
            notifier.notifyBindSuccess(parsedDevice.elderNickname)
        } else {
            val nickname = runCatching {
                val obj = json.parseToJsonElement(rawJson) as? JsonObject
                obj?.get("elder_nickname")?.jsonPrimitive?.content
            }.getOrNull() ?: "长辈"
            notifier.notifyBindSuccess(nickname)
            // Refresh overview to pick up full device record.
            when (val ov = safeApiCall { apiServiceProvider().getFamilyOverview() }) {
                is ApiResult.Success -> stateStore.applyOverview(ov.data)
                else -> Unit
            }
        }
    }

    internal fun parseSseAlert(rawJson: String): AlertEventDto? {
        return runCatching {
            val element = json.parseToJsonElement(rawJson)
            if (element is JsonObject && element.containsKey("alert")) {
                json.decodeFromJsonElement<AlertEventDto>(element["alert"]!!)
            } else {
                json.decodeFromJsonElement<AlertEventDto>(element)
            }
        }.getOrNull()
    }

    internal fun parseSseBill(rawJson: String): BillOrderDto? {
        return runCatching {
            val element = json.parseToJsonElement(rawJson)
            if (element is JsonObject && element.containsKey("bill")) {
                json.decodeFromJsonElement<BillOrderDto>(element["bill"]!!)
            } else {
                json.decodeFromJsonElement<BillOrderDto>(element)
            }
        }.getOrNull()
    }

    internal fun parseSseDevice(rawJson: String): ElderDeviceDto? {
        return runCatching {
            val element = json.parseToJsonElement(rawJson)
            if (element is JsonObject && element.containsKey("device")) {
                json.decodeFromJsonElement<ElderDeviceDto>(element["device"]!!)
            } else {
                json.decodeFromJsonElement<ElderDeviceDto>(element)
            }
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_POLL_INTERVAL_MS = 5_000L
        const val DEFAULT_INITIAL_BACKOFF_MS = 2_000L
        const val DEFAULT_MAX_BACKOFF_MS = 30_000L
    }
}

/**
 * Default [FamilyGuardSyncDelegate] wired into [AppContainer] by [UiModuleBootstrap].
 * Drives [FamilySyncEngine] inside [FamilyGuardService] and exposes [stateStore] to Family UI.
 */
class DefaultFamilyGuardSyncDelegate(
    val stateStore: FamilySyncStateStore = FamilySyncStateStore(),
) : FamilyGuardSyncDelegate {

    private var scope: CoroutineScope? = null
    private var engine: FamilySyncEngine? = null

    override fun onGuardServiceStarted(context: Context, container: AppContainer) {
        if (!container.sessionStore.isLoggedInAsFamily()) return
        if (engine != null) return

        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val notifier = AndroidFamilyAlertNotifier(context)
        val syncEngine = FamilySyncEngine(
            sseEventsProvider = { container.sseClient.observeEvents() },
            apiServiceProvider = { container.apiService },
            stateStore = stateStore,
            notifier = notifier,
        )
        scope = serviceScope
        engine = syncEngine
        syncEngine.start(serviceScope)
    }

    override fun onGuardServiceStopped() {
        engine?.stop()
        engine = null
        scope = null
    }

    companion object {
        fun startGuardService(context: Context) {
            val intent = Intent(context.applicationContext, FamilyGuardService::class.java)
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }
        }

        fun stopGuardService(context: Context) {
            val intent = Intent(context.applicationContext, FamilyGuardService::class.java)
            runCatching {
                context.applicationContext.stopService(intent)
            }
        }
    }
}
