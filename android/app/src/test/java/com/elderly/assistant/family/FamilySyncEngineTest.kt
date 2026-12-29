package com.elderly.assistant.family

import com.elderly.assistant.core.network.AckAlertResponse
import com.elderly.assistant.core.network.AlertEventDto
import com.elderly.assistant.core.network.AlertListResponse
import com.elderly.assistant.core.network.ApiResponse
import com.elderly.assistant.core.network.AsrRecognizeResponse
import com.elderly.assistant.core.network.AuthResponse
import com.elderly.assistant.core.network.BillListResponse
import com.elderly.assistant.core.network.BillOrderDto
import com.elderly.assistant.core.network.BillSingleResponse
import com.elderly.assistant.core.network.BindCodeRequest
import com.elderly.assistant.core.network.BindCodeResponse
import com.elderly.assistant.core.network.CreateAlertRequest
import com.elderly.assistant.core.network.CreateAlertResponse
import com.elderly.assistant.core.network.CreateBillRequest
import com.elderly.assistant.core.network.DeleteDeviceResponse
import com.elderly.assistant.core.network.ElderBindRequest
import com.elderly.assistant.core.network.ElderBindResponse
import com.elderly.assistant.core.network.ElderDeviceDto
import com.elderly.assistant.core.network.ElderlyApiService
import com.elderly.assistant.core.network.FamilyDto
import com.elderly.assistant.core.network.FamilyOverviewResponse
import com.elderly.assistant.core.network.FamilySseEvent
import com.elderly.assistant.core.network.FamilySyncResponse
import com.elderly.assistant.core.network.FraudReviewRequest
import com.elderly.assistant.core.network.FraudReviewResponse
import com.elderly.assistant.core.network.GuideFallbackRequest
import com.elderly.assistant.core.network.GuideFallbackResponse
import com.elderly.assistant.core.network.GuideIntentRequest
import com.elderly.assistant.core.network.GuideIntentResponse
import com.elderly.assistant.core.network.HealthData
import com.elderly.assistant.core.network.HeartbeatRequest
import com.elderly.assistant.core.network.HeartbeatResponse
import com.elderly.assistant.core.network.LatestRulesResponse
import com.elderly.assistant.core.network.LoginRequest
import com.elderly.assistant.core.network.NewsListResponse
import com.elderly.assistant.core.network.RegisterRequest
import com.elderly.assistant.core.network.UpdateBillStatusRequest
import com.elderly.assistant.core.network.UpdateGuardPinRequest
import com.elderly.assistant.core.network.UpdateGuardPinResponse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.MultipartBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class FamilySyncEngineTest {

    private class RecordingNotifier : FamilyEventNotifier {
        val alerts = mutableListOf<AlertEventDto>()
        val bills = mutableListOf<BillOrderDto>()
        val binds = mutableListOf<String>()

        override fun notifyAlert(alert: AlertEventDto) {
            alerts.add(alert)
        }

        override fun notifyNewBill(bill: BillOrderDto) {
            bills.add(bill)
        }

        override fun notifyBindSuccess(elderNickname: String) {
            binds.add(elderNickname)
        }
    }

    private class FakeFamilyApiService(
        private val onSync: (since: Long, callNumber: Int) -> FamilySyncResponse,
    ) : ElderlyApiService {
        val syncCallCount = AtomicInteger(0)

        override suspend fun getFamilyOverview(): ApiResponse<FamilyOverviewResponse> =
            ApiResponse(
                code = 0,
                message = "ok",
                data = FamilyOverviewResponse(
                    family = FamilyDto(id = "f1", name = "测试家", guardPin = "1234"),
                    devices = emptyList(),
                ),
            )

        override suspend fun syncFamily(sinceTimestampMs: Long): ApiResponse<FamilySyncResponse> {
            val n = syncCallCount.incrementAndGet()
            return ApiResponse(
                code = 0,
                message = "ok",
                data = onSync(sinceTimestampMs, n),
            )
        }

        override suspend fun health(): ApiResponse<HealthData> = error("unused")
        override suspend fun register(body: RegisterRequest): ApiResponse<AuthResponse> = error("unused")
        override suspend fun login(body: LoginRequest): ApiResponse<AuthResponse> = error("unused")
        override suspend fun createBindCode(body: BindCodeRequest): ApiResponse<BindCodeResponse> = error("unused")
        override suspend fun bindElderDevice(body: ElderBindRequest): ApiResponse<ElderBindResponse> = error("unused")
        override suspend fun sendHeartbeat(body: HeartbeatRequest): ApiResponse<HeartbeatResponse> = error("unused")
        override suspend fun updateGuardPin(body: UpdateGuardPinRequest): ApiResponse<UpdateGuardPinResponse> = error("unused")
        override suspend fun unbindDevice(deviceId: String): ApiResponse<DeleteDeviceResponse> = error("unused")
        override suspend fun getLatestRules(currentVersion: Int): ApiResponse<LatestRulesResponse> = error("unused")
        override suspend fun reviewFraud(body: FraudReviewRequest): ApiResponse<FraudReviewResponse> = error("unused")
        override suspend fun reportAlert(body: CreateAlertRequest): ApiResponse<CreateAlertResponse> = error("unused")
        override suspend fun listAlerts(status: String?, limit: Int?): ApiResponse<AlertListResponse> = error("unused")
        override suspend fun acknowledgeAlert(alertId: String): ApiResponse<AckAlertResponse> = error("unused")
        override suspend fun createBill(body: CreateBillRequest): ApiResponse<BillSingleResponse> = error("unused")
        override suspend fun listBills(status: String?): ApiResponse<BillListResponse> = error("unused")
        override suspend fun updateBillStatus(billId: String, body: UpdateBillStatusRequest): ApiResponse<BillSingleResponse> = error("unused")
        override suspend fun recognizeSpeech(audio: MultipartBody.Part): ApiResponse<AsrRecognizeResponse> = error("unused")
        override suspend fun resolveGuideIntent(body: GuideIntentRequest): ApiResponse<GuideIntentResponse> = error("unused")
        override suspend fun requestGuideFallback(body: GuideFallbackRequest): ApiResponse<GuideFallbackResponse> = error("unused")
        override suspend fun listNews(category: String?, limit: Int?): ApiResponse<NewsListResponse> = error("unused")
    }

    @Test
    fun stateStore_mergesIncrementalSyncWithoutDuplicates() {
        val store = FamilySyncStateStore()

        val initial = FamilySyncResponse(
            alerts = listOf(
                AlertEventDto(
                    id = "a1",
                    familyId = "f1",
                    deviceId = "d1",
                    channel = "SMS",
                    sourceApp = "短信",
                    riskLevel = "HIGH",
                    category = "冒充公检法",
                    summary = "要求转账到安全账户",
                    aiReason = "典型冒充公检法话术",
                    status = "UNREAD",
                    createdAt = 1000L,
                ),
            ),
            bills = listOf(
                BillOrderDto(
                    id = "b1",
                    familyId = "f1",
                    deviceId = "d1",
                    billType = "ELECTRICITY",
                    accountNo = "123456",
                    amountCents = 10_000,
                    status = "PENDING",
                    createdAt = 1000L,
                    updatedAt = 1000L,
                ),
            ),
            devices = listOf(
                ElderDeviceDto(id = "d1", familyId = "f1", elderNickname = "妈妈", lastHeartbeat = 1000L),
            ),
            serverTime = 1500L,
        )

        val seedMerge = store.mergeSyncResponse(initial, notifyOnInitialSeed = false)
        assertTrue(seedMerge.newAlerts.isEmpty())
        assertEquals(1500L, store.state.value.lastSyncTimestampMs)

        // Second incremental sync updates b1 -> PAID and adds a2 (newer).
        val delta = FamilySyncResponse(
            alerts = listOf(
                initial.alerts.first(), // duplicate id should not re-trigger newAlerts
                initial.alerts.first().copy(id = "a2", createdAt = 2000L, summary = "诱导屏幕共享"),
            ),
            bills = listOf(
                initial.bills.first().copy(status = "PAID", updatedAt = 2200L),
            ),
            devices = emptyList(),
            serverTime = 2500L,
        )

        val merge2 = store.mergeSyncResponse(delta, notifyOnInitialSeed = true)
        assertEquals(listOf("a2"), merge2.newAlerts.map { it.id })
        assertTrue(merge2.newBills.isEmpty())
        assertEquals(listOf("a2", "a1"), store.state.value.alerts.map { it.id })
        assertEquals("PAID", store.state.value.bills.first().status)
        assertEquals(2500L, store.state.value.lastSyncTimestampMs)

        store.markAlertAcknowledged("a2")
        assertEquals("ACKNOWLEDGED", store.state.value.alerts.first { it.id == "a2" }.status)
    }

    @Test
    fun syncEngine_switchesTo5SecondPollingOnSseDisconnectAndMergesUpdates() = runTest {
        val fakeApi = FakeFamilyApiService { _, callNum ->
            if (callNum == 1) {
                FamilySyncResponse(serverTime = 1000L)
            } else {
                FamilySyncResponse(
                    alerts = listOf(
                        AlertEventDto(
                            id = "alert_poll_1",
                            familyId = "f1",
                            deviceId = "d1",
                            channel = "SCREEN",
                            sourceApp = "微信",
                            riskLevel = "HIGH",
                            category = "诱导屏幕共享",
                            summary = "对方要求开启屏幕共享",
                            aiReason = "高危诈骗话术",
                            status = "UNREAD",
                            createdAt = 2000L,
                        ),
                    ),
                    bills = listOf(
                        BillOrderDto(
                            id = "bill_poll_1",
                            familyId = "f1",
                            deviceId = "d1",
                            billType = "WATER",
                            accountNo = "998877",
                            amountCents = 5_500,
                            status = "PENDING",
                            createdAt = 2100L,
                            updatedAt = 2100L,
                        ),
                    ),
                    devices = emptyList(),
                    serverTime = 3000L,
                )
            }
        }

        val store = FamilySyncStateStore()
        val notifier = RecordingNotifier()

        // SSE immediately emits Disconnected to simulate dropped stream.
        val engine = FamilySyncEngine(
            sseEventsProvider = {
                flow {
                    emit(FamilySseEvent.Disconnected(RuntimeException("network drop")))
                }
            },
            apiServiceProvider = { fakeApi },
            stateStore = store,
            notifier = notifier,
            pollIntervalMs = 5_000L,
            initialBackoffMs = 30_000L,
            maxBackoffMs = 30_000L,
        )

        engine.start(backgroundScope)
        runCurrent()

        assertEquals(SyncConnectionMode.POLLING_FALLBACK, store.state.value.connectionMode)
        assertEquals(2, fakeApi.syncCallCount.get())
        assertEquals(1, store.state.value.alerts.size)
        assertEquals("alert_poll_1", store.state.value.alerts.first().id)
        assertEquals(1, store.state.value.bills.size)
        assertEquals("bill_poll_1", store.state.value.bills.first().id)
        assertEquals(1, notifier.alerts.size)
        assertEquals(1, notifier.bills.size)

        // Advance 5 seconds -> next short polling tick runs without duplicate notifications.
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(3, fakeApi.syncCallCount.get())
        assertEquals(1, notifier.alerts.size)
        assertEquals(1, notifier.bills.size)

        engine.stop()
    }

    @Test
    fun syncEngine_handlesSseEventsRealtimeWithoutDuplicateNotifications() = runTest {
        val fakeApi = FakeFamilyApiService { _, _ ->
            FamilySyncResponse(serverTime = 1000L)
        }

        val store = FamilySyncStateStore()
        val notifier = RecordingNotifier()
        val sseStream = MutableSharedFlow<FamilySseEvent>(extraBufferCapacity = 16)

        val engine = FamilySyncEngine(
            sseEventsProvider = { sseStream },
            apiServiceProvider = { fakeApi },
            stateStore = store,
            notifier = notifier,
        )

        engine.start(backgroundScope)
        runCurrent()

        sseStream.emit(FamilySseEvent.Connected)
        runCurrent()
        assertEquals(SyncConnectionMode.SSE_CONNECTED, store.state.value.connectionMode)

        val highAlertJson = """{
            "id":"sse_a1","family_id":"f1","device_id":"d1",
            "channel":"CALL","source_app":"电话","risk_level":"HIGH",
            "category":"境外诈骗来电","summary":"拦截00开头高危来电",
            "ai_reason":"高危黑名单号段","status":"UNREAD","created_at":5000
        }"""
        sseStream.emit(FamilySseEvent.NewAlert(highAlertJson))
        sseStream.emit(FamilySseEvent.NewAlert(highAlertJson)) // duplicate must not double notify
        sseStream.emit(
            FamilySseEvent.NewBill(
                """{
                    "id":"sse_b1","family_id":"f1","device_id":"d1",
                    "bill_type":"GAS","account_no":"G556677","amount_cents":12050,
                    "status":"PENDING","created_at":5100,"updated_at":5100
                }""",
            ),
        )
        sseStream.emit(
            FamilySseEvent.BindSuccess(
                """{"id":"d_new","family_id":"f1","elder_nickname":"外婆","device_model":"Xiaomi 14","created_at":5200}""",
            ),
        )
        runCurrent()

        assertEquals(1, store.state.value.alerts.size)
        assertEquals(1, store.state.value.bills.size)
        assertEquals(1, store.state.value.devices.size)
        assertEquals(1, notifier.alerts.size)
        assertEquals(1, notifier.bills.size)
        assertEquals(listOf("外婆"), notifier.binds)

        // Disconnect -> switches to polling fallback; reconnect -> switches back to SSE_CONNECTED.
        sseStream.emit(FamilySseEvent.Disconnected(null))
        runCurrent()
        assertEquals(SyncConnectionMode.POLLING_FALLBACK, store.state.value.connectionMode)

        sseStream.emit(FamilySseEvent.Connected)
        runCurrent()
        assertEquals(SyncConnectionMode.SSE_CONNECTED, store.state.value.connectionMode)

        engine.stop()
    }
}
