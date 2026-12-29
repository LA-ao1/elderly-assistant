package com.elderly.assistant.fraud

import com.elderly.assistant.core.network.NetworkClientFactory
import com.elderly.assistant.core.privacy.TextRedactor
import com.elderly.assistant.core.storage.InMemorySessionStore
import com.elderly.assistant.core.storage.UserRole
import com.elderly.assistant.core.tts.NoOpTtsSpeaker
import com.elderly.assistant.overlay.FraudAlertOverlayPayload
import com.elderly.assistant.overlay.GuideNarrationBarState
import com.elderly.assistant.overlay.HighlightRect
import com.elderly.assistant.overlay.OverlayController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

class DefaultFraudDetectorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var sessionStore: InMemorySessionStore
    private lateinit var tts: NoOpTtsSpeaker
    private lateinit var overlay: CapturingOverlayController
    private lateinit var fallbackNotifications: MutableList<FraudAlertOverlayPayload>
    private lateinit var backgroundScope: CoroutineScope

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        sessionStore = InMemorySessionStore(
            defaultServerUrl = server.url("/").toString().removeSuffix("/"),
        ).apply {
            role = UserRole.ELDER
            elderDeviceToken = "elder_tok_016"
            emergencyPhone = "13888889999"
        }
        tts = NoOpTtsSpeaker()
        overlay = CapturingOverlayController()
        fallbackNotifications = mutableListOf()
        backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        backgroundScope.cancel()
        server.shutdown()
    }

    private fun buildDetector(
        useOverlay: Boolean = true,
        cloudTimeoutMs: Long = DefaultFraudDetector.CLOUD_REVIEW_HARD_TIMEOUT_MS,
    ): DefaultFraudDetector {
        val clients = NetworkClientFactory.create(sessionStore = sessionStore, enableHttpLogging = false)
        val ruleEngine = LocalFraudRuleEngine()
        val repo = FraudRuleRepository(
            cacheFile = File(tempFolder.root, "fraud_rules_active.json"),
            bundledAssetReader = { null },
            ruleEngine = ruleEngine,
            apiService = clients.apiService,
            sessionStore = sessionStore,
        )
        val presenter = FraudWarningPresenter(
            overlayControllerProvider = { if (useOverlay) overlay else null },
            ttsSpeaker = tts,
            sessionStore = sessionStore,
            fallbackNotifier = { payload -> fallbackNotifications.add(payload) },
        )
        return DefaultFraudDetector(
            ruleEngine = ruleEngine,
            ruleRepository = repo,
            textRedactor = TextRedactor(),
            fraudReviewApiService = clients.fraudReviewApiService,
            apiService = clients.apiService,
            sessionStore = sessionStore,
            warningPresenter = presenter,
            backgroundScope = backgroundScope,
            cloudReviewTimeoutMs = cloudTimeoutMs,
        )
    }

    @Test
    fun `score below 40 makes zero network calls and shows no warnings`() = runBlocking {
        val detector = buildDetector()
        val result = detector.evaluateText(
            channel = FraudChannel.SCREEN,
            sourceApp = "微信",
            rawContent = "周日一起去公园散步吧",
        )

        assertFalse(result.isFraud)
        assertEquals(FraudRiskLevel.LOW, result.riskLevel)
        assertTrue(result.localScore < 40)
        assertEquals(0, server.requestCount)
        assertTrue(overlay.shown.isEmpty())
        assertTrue(tts.spokenHistory.isEmpty())
    }

    @Test
    fun `score 40 to 79 strictly redacts phone id bank card and otp before calling fraud review`() = runBlocking {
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
                        "reason_for_elder": "对方冒充公检法要求核查账户，切勿转账",
                        "summary_for_family": "检测到冒充公检法话术",
                        "alert_id": "alert_srv_001"
                      }
                    }
                    """.trimIndent(),
                ),
        )

        val rawPhone = "13812345678"
        val rawIdCard = "11010119550101123X"
        val rawBankCard = "6222020200012345678"
        val rawOtp = "849201"
        val rawMessage = "公检法通知：请核对手机号$rawPhone、身份证$rawIdCard、银行卡$rawBankCard，验证码：$rawOtp"

        val detector = buildDetector()
        val result = detector.evaluateText(
            channel = FraudChannel.SMS,
            sourceApp = "短信",
            rawContent = rawMessage,
        )

        val recorded = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("/api/v1/fraud/review", recorded?.path)
        val reqBody = recorded?.body?.readUtf8().orEmpty()

        // CRITICAL RED LINE: zero raw PII leaves the device!
        assertFalse("Raw phone leaked in /fraud/review: $reqBody", reqBody.contains(rawPhone))
        assertFalse("Raw ID card leaked in /fraud/review: $reqBody", reqBody.contains(rawIdCard))
        assertFalse("Raw bank card leaked in /fraud/review: $reqBody", reqBody.contains(rawBankCard))
        assertFalse("Raw OTP leaked in /fraud/review: $reqBody", reqBody.contains(rawOtp))

        assertTrue(reqBody.contains(TextRedactor.PLACEHOLDER_MOBILE))
        assertTrue(reqBody.contains(TextRedactor.PLACEHOLDER_ID_CARD))
        assertTrue(reqBody.contains(TextRedactor.PLACEHOLDER_BANK_CARD))
        assertTrue(reqBody.contains(TextRedactor.PLACEHOLDER_OTP))
        assertTrue(reqBody.contains("公检法"))

        assertTrue(result.isFraud)
        assertEquals(FraudRiskLevel.HIGH, result.riskLevel)
        assertEquals("冒充公检法", result.category)
        assertEquals(1, overlay.shown.size)
        assertEquals("HIGH", overlay.shown.first().riskLevel)
        assertTrue(tts.spokenHistory.isNotEmpty())
    }

    @Test
    fun `score 80 or above immediately blocks locally and reports redacted alert asynchronously`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":0,"message":"ok","data":{"alert_id":"alert_hi_1","created_at":1765000100}}"""),
        )

        val detector = buildDetector()
        val result = detector.evaluateText(
            channel = FraudChannel.SCREEN,
            sourceApp = "微信",
            rawContent = "公检法通缉令：请立即开启屏幕共享，联系13911112222把6222020200012345678转到安全账户",
        )

        assertTrue(result.isFraud)
        assertEquals(FraudRiskLevel.HIGH, result.riskLevel)
        assertTrue(result.localScore >= 80)
        assertEquals(1, overlay.shown.size)
        assertEquals("HIGH", overlay.shown.first().riskLevel)
        assertTrue(tts.spokenHistory.isNotEmpty())

        val recorded = server.takeRequest(3, TimeUnit.SECONDS)
        assertEquals("/api/v1/alerts", recorded?.path)
        val body = recorded?.body?.readUtf8().orEmpty()
        assertFalse(body.contains("13911112222"))
        assertFalse(body.contains("6222020200012345678"))
        assertTrue(body.contains("\"risk_level\":\"HIGH\""))
    }

    @Test
    fun `timeout degrades score 50 plus to MEDIUM warning, enqueues offline alert, and flushes once when online`() = runBlocking {
        // Simulate server hanging longer than review hard timeout.
        server.enqueue(
            MockResponse()
                .setBodyDelay(2, TimeUnit.SECONDS)
                .setResponseCode(200)
                .setBody("""{"code":0,"message":"ok","data":{"is_fraud":true,"risk_level":"HIGH","reason_for_elder":"late"}}"""),
        )

        val detector = buildDetector(cloudTimeoutMs = 250L)
        val result = detector.evaluateText(
            channel = FraudChannel.SMS,
            sourceApp = "短信",
            rawContent = "恭喜中奖请先交手续费，联系13812345678领奖",
        )

        assertTrue(result.isFraud)
        assertEquals(FraudRiskLevel.MEDIUM, result.riskLevel)
        assertTrue(result.localScore >= 50)
        assertEquals(1, overlay.shown.size)
        assertEquals("MEDIUM", overlay.shown.first().riskLevel)
        assertTrue(tts.spokenHistory.isNotEmpty())

        // Offline queue must contain 1 redacted alert.
        val queued = sessionStore.getOfflineAlertQueue()
        assertEquals(1, queued.size)
        assertFalse("Queued offline alert must be redacted", queued.first().summary.contains("13812345678"))
        assertTrue(queued.first().summary.contains(TextRedactor.PLACEHOLDER_MOBILE))

        // Consume the timed-out request from server queue, then enqueue a healthy /api/v1/alerts response.
        server.takeRequest(3, TimeUnit.SECONDS)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":0,"message":"ok","data":{"alert_id":"alert_flushed_1","created_at":1765000200}}"""),
        )

        val flushedCount = detector.flushOfflineAlerts()
        assertEquals(1, flushedCount)
        assertTrue(sessionStore.getOfflineAlertQueue().isEmpty())

        val flushReq = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("/api/v1/alerts", flushReq?.path)
        assertTrue(flushReq?.body?.readUtf8().orEmpty().contains("\"risk_level\":\"MEDIUM\""))

        // Flushing again sends zero duplicates.
        assertEquals(0, detector.flushOfflineAlerts())
    }

    @Test
    fun `network failure with local score between 40 and 49 stays LOW without false alarm`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(502).setBody("""{"code":50201,"message":"upstream down"}"""))

        val detector = buildDetector()
        // kw_relative_emergency scores 45 (in 40..49)
        val result = detector.evaluateText(
            channel = FraudChannel.SCREEN,
            sourceApp = "微信",
            rawContent = "我换了新手机号，明天再聊",
        )

        assertFalse(result.isFraud)
        assertEquals(FraudRiskLevel.LOW, result.riskLevel)
        assertEquals(45, result.localScore)
        assertTrue(overlay.shown.isEmpty())
        assertTrue(sessionStore.getOfflineAlertQueue().isEmpty())
    }

    @Test
    fun `uses high-priority fallback notification when overlayController is null`(): Unit = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":0,"message":"ok","data":{"alert_id":"alert_nf_1","created_at":1765000300}}"""),
        )

        val detector = buildDetector(useOverlay = false)
        val result = detector.evaluateText(
            channel = FraudChannel.SMS,
            sourceApp = "短信",
            rawContent = "公检法通缉令要求立刻开启屏幕共享配合资金清查",
        )

        assertEquals(FraudRiskLevel.HIGH, result.riskLevel)
        assertTrue(overlay.shown.isEmpty())
        assertEquals(1, fallbackNotifications.size)
        assertEquals("HIGH", fallbackNotifications.first().riskLevel)
        assertTrue(tts.spokenHistory.isNotEmpty())
        val req = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("/api/v1/alerts", req?.path)
    }

    private class CapturingOverlayController : OverlayController {
        val shown = mutableListOf<FraudAlertOverlayPayload>()

        override fun showHighlight(rect: HighlightRect, label: String?) = Unit
        override fun hideHighlight() = Unit
        override fun showNarrationBar(
            state: GuideNarrationBarState,
            onReplay: () -> Unit,
            onExit: () -> Unit,
            onCallFamily: () -> Unit,
            onReturnToApp: (() -> Unit)?,
        ) = Unit
        override fun hideNarrationBar() = Unit
        override fun showFraudWarning(
            payload: FraudAlertOverlayPayload,
            onDismissToHome: () -> Unit,
            onCallFamily: () -> Unit,
        ) {
            shown.add(payload)
        }
        override fun hideFraudWarning() = Unit
        override fun hideAll() = Unit
    }
}
