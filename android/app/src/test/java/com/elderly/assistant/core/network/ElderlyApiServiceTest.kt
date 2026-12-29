package com.elderly.assistant.core.network

import com.elderly.assistant.core.storage.InMemorySessionStore
import com.elderly.assistant.core.storage.UserRole
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ElderlyApiServiceTest {

    private lateinit var server: MockWebServer
    private lateinit var sessionStore: InMemorySessionStore
    private lateinit var clients: NetworkClients

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        sessionStore = InMemorySessionStore(defaultServerUrl = server.url("/").toString().removeSuffix("/"))
        clients = NetworkClientFactory.create(sessionStore = sessionStore, enableHttpLogging = false)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `injects Bearer auth header and parses heartbeat envelope`() = runTest {
        sessionStore.role = UserRole.ELDER
        sessionStore.elderDeviceToken = "elder_token_xyz"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "code": 0,
                      "message": "ok",
                      "data": {
                        "server_time": 1765000000000,
                        "latest_rule_version": 3,
                        "pending_bills_count": 2
                      },
                      "request_id": "req_001"
                    }
                    """.trimIndent(),
                ),
        )

        val result = safeApiCall {
            clients.apiService.sendHeartbeat(HeartbeatRequest(adsBlockedDelta = 5))
        }

        val recorded = server.takeRequest()
        assertEquals("/api/v1/elder/heartbeat", recorded.path)
        assertEquals("Bearer elder_token_xyz", recorded.getHeader("Authorization"))
        assertTrue(recorded.body.readUtf8().contains("\"ads_blocked_delta\":5"))

        assertTrue(result is ApiResult.Success)
        val success = result as ApiResult.Success
        assertEquals(1765000000000L, success.data.serverTime)
        assertEquals(3, success.data.latestRuleVersion)
        assertEquals(2, success.data.pendingBillsCount)
        assertEquals("req_001", success.requestId)
    }

    @Test
    fun `parses fraud review and bill creation exact snake_case fields`() = runTest {
        sessionStore.role = UserRole.ELDER
        sessionStore.elderDeviceToken = "elder_tok"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "code": 0,
                      "message": "ok",
                      "data": {
                        "is_fraud": true,
                        "risk_level": "HIGH",
                        "category": "冒充公检法",
                        "reason_for_elder": "对方要求转入安全账户，高度疑似诈骗",
                        "alert_id": "alert_123"
                      },
                      "request_id": "req_002"
                    }
                    """.trimIndent(),
                ),
        )

        val review = safeApiCall {
            clients.fraudReviewApiService.reviewFraud(
                FraudReviewRequest(
                    channel = "SMS",
                    sourceApp = "短信",
                    maskedContent = "公检法要求联系[手机号已脱敏]",
                    localScore = 65,
                    matchedRuleIds = listOf("kw_police"),
                ),
            )
        }

        val req = server.takeRequest()
        assertEquals("/api/v1/fraud/review", req.path)
        val reqBody = req.body.readUtf8()
        assertTrue(reqBody.contains("\"masked_content\""))
        assertTrue(reqBody.contains("\"local_score\":65"))
        assertTrue(reqBody.contains("\"matched_rule_ids\":[\"kw_police\"]"))

        assertTrue(review is ApiResult.Success)
        val data = (review as ApiResult.Success).data
        assertTrue(data.isFraud)
        assertEquals("HIGH", data.riskLevel)
        assertEquals("alert_123", data.alertId)
    }

    @Test
    fun `maps non-zero business error code and HTTP error envelope cleanly`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(409)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "code": 40901,
                      "message": "Bill is already PAID",
                      "data": null,
                      "request_id": "req_409"
                    }
                    """.trimIndent(),
                ),
        )

        val result = safeApiCall {
            clients.apiService.updateBillStatus(
                billId = "bill_1",
                body = UpdateBillStatusRequest(status = "PAID", familyNote = "已缴"),
            )
        }

        assertTrue(result is ApiResult.ApiError)
        val err = result as ApiResult.ApiError
        assertEquals(ApiErrorCode.CONFLICT, err.code)
        assertEquals(409, err.httpStatus)
        assertEquals("req_409", err.requestId)
    }

    @Test
    fun `FamilySseClient streams NEW_ALERT and HEARTBEAT events with auth header`() = runTest {
        sessionStore.role = UserRole.FAMILY
        sessionStore.familyToken = "family_jwt_abc"

        val ssePayload = buildString {
            append("event: NEW_ALERT\n")
            append("data: {\"id\":\"a1\",\"risk_level\":\"HIGH\"}\n\n")
            append("event: HEARTBEAT\n")
            append("data: {\"ts\":1765000000}\n\n")
        }

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(ssePayload),
        )

        val events = clients.sseClient.observeEvents().take(3).toList()

        val recorded = server.takeRequest()
        assertEquals("/api/v1/family/events/stream", recorded.path)
        assertEquals("Bearer family_jwt_abc", recorded.getHeader("Authorization"))

        assertEquals(FamilySseEvent.Connected, events[0])
        assertTrue(events[1] is FamilySseEvent.NewAlert)
        assertTrue((events[1] as FamilySseEvent.NewAlert).rawJson.contains("\"risk_level\":\"HIGH\""))
        assertTrue(events[2] is FamilySseEvent.Heartbeat)
    }
}
