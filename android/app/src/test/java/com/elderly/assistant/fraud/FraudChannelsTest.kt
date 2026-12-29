package com.elderly.assistant.fraud

import com.elderly.assistant.core.network.NetworkClientFactory
import com.elderly.assistant.core.privacy.PrivacyCircuitBreaker
import com.elderly.assistant.core.privacy.SensitivePageGuard
import com.elderly.assistant.core.privacy.TextRedactor
import com.elderly.assistant.core.storage.InMemorySessionStore
import com.elderly.assistant.core.storage.UserRole
import com.elderly.assistant.core.tts.NoOpTtsSpeaker
import com.elderly.assistant.overlay.FraudAlertOverlayPayload
import com.elderly.assistant.overlay.GuideNarrationBarState
import com.elderly.assistant.overlay.HighlightRect
import com.elderly.assistant.overlay.OverlayController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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

@OptIn(ExperimentalCoroutinesApi::class)
class FraudChannelsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var sessionStore: InMemorySessionStore
    private lateinit var tts: NoOpTtsSpeaker
    private lateinit var recordingOverlay: RecordingOverlayController
    private lateinit var ruleEngine: LocalFraudRuleEngine
    private lateinit var detector: DefaultFraudDetector
    private lateinit var testScope: TestScope

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()

        sessionStore = InMemorySessionStore(
            defaultServerUrl = server.url("/").toString().removeSuffix("/"),
        ).apply {
            role = UserRole.ELDER
            elderDeviceToken = "elder_channel_token"
            emergencyPhone = "13900001111"
        }

        val testDispatcher = StandardTestDispatcher()
        tts = NoOpTtsSpeaker()
        recordingOverlay = RecordingOverlayController()
        ruleEngine = LocalFraudRuleEngine(defaultDispatcher = testDispatcher)
        val clients = NetworkClientFactory.create(sessionStore = sessionStore, enableHttpLogging = false)
        val repo = FraudRuleRepository(
            cacheFile = File(tempFolder.root, "rules.json"),
            bundledAssetReader = { null },
            ruleEngine = ruleEngine,
            apiService = clients.apiService,
            sessionStore = sessionStore,
        )
        testScope = TestScope(testDispatcher)
        val presenter = FraudWarningPresenter(
            overlayControllerProvider = { recordingOverlay },
            ttsSpeaker = tts,
            sessionStore = sessionStore,
            fallbackNotifier = {},
        )
        detector = DefaultFraudDetector(
            ruleEngine = ruleEngine,
            ruleRepository = repo,
            textRedactor = TextRedactor(),
            fraudReviewApiService = clients.fraudReviewApiService,
            apiService = clients.apiService,
            sessionStore = sessionStore,
            warningPresenter = presenter,
            backgroundScope = testScope,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `call channel rejects blacklisted phone, shows popup, speaks TTS, and reports alert`() = testScope.runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":0,"message":"ok","data":{"alert_id":"a_call_1","created_at":1765000000}}"""),
        )

        val handler = CallFraudHandler(ruleEngine, detector, this)
        assertTrue(handler.shouldRejectCall("17000000000"))

        handler.onIncomingCallEvaluated("17000000000", rejected = true)
        advanceUntilIdle()

        assertEquals(1, recordingOverlay.warnings.size)
        assertEquals("HIGH", recordingOverlay.warnings.first().riskLevel)
        assertEquals("CALL", recordingOverlay.warnings.first().channel)
        assertTrue(tts.spokenHistory.isNotEmpty())

        val req = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("/api/v1/alerts", req?.path)
        val body = req?.body?.readUtf8().orEmpty()
        assertTrue(body.contains("\"channel\":\"CALL\""))
        assertTrue(body.contains("\"risk_level\":\"HIGH\""))
        assertFalse("Raw 11-digit phone must not leak in alert summary", body.contains("17000000000"))
    }

    @Test
    fun `call channel allows abnormal prefix without hangup but shows prominent warning and reports alert`() = testScope.runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":0,"message":"ok","data":{"alert_id":"a_call_2","created_at":1765000001}}"""),
        )

        val handler = CallFraudHandler(ruleEngine, detector, this)
        assertFalse(handler.shouldRejectCall("+0085212345678"))
        assertFalse(handler.shouldRejectCall("0085212345678"))
        assertFalse(handler.shouldRejectCall("95218888"))

        handler.onIncomingCallEvaluated("0085212345678", rejected = false)
        advanceUntilIdle()

        assertEquals(1, recordingOverlay.warnings.size)
        val warning = recordingOverlay.warnings.first()
        assertEquals("CALL", warning.channel)
        assertTrue(
            "Expected warning text to contain 疑似诈骗来电，切勿转账, got ${warning.reasonForElder}",
            warning.reasonForElder.contains("疑似诈骗来电，切勿转账"),
        )
        assertTrue(tts.spokenHistory.any { it.contains("疑似诈骗来电，切勿转账") })

        val req = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("/api/v1/alerts", req?.path)
    }

    @Test
    fun `call channel ignores safe phone numbers`() = testScope.runTest {
        val handler = CallFraudHandler(ruleEngine, detector, this)
        assertFalse(handler.shouldRejectCall("13812345678"))
        handler.onIncomingCallEvaluated("13812345678", rejected = false)
        advanceUntilIdle()

        assertTrue(recordingOverlay.warnings.isEmpty())
        assertTrue(tts.spokenHistory.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `sms channel ignores benign sms and blocks high risk sms`() = testScope.runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":0,"message":"ok","data":{"alert_id":"a_sms_1","created_at":1765000002}}"""),
        )

        val smsHandler = SmsFraudHandler(detector, this)
        smsHandler.onSmsReceived("13800138000", "爸，今天天气冷记得加衣服", 1000L)
        advanceUntilIdle()
        assertTrue(recordingOverlay.warnings.isEmpty())
        assertEquals(0, server.requestCount)

        smsHandler.onSmsReceived(
            sender = "17000000000",
            body = "公检法通缉令：请立刻开启屏幕共享并转账到安全账户",
            timestampMs = 2000L,
        )
        advanceUntilIdle()

        assertEquals(1, recordingOverlay.warnings.size)
        assertEquals("SMS", recordingOverlay.warnings.first().channel)
        assertEquals("HIGH", recordingOverlay.warnings.first().riskLevel)
        val req = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("/api/v1/alerts", req?.path)
    }

    @Test
    fun `screen channel enforces 1500ms throttle, hash deduplication, and monitored packages`() = runTest {
        val breaker = PrivacyCircuitBreaker()
        val guard = SensitivePageGuard(circuitBreaker = breaker)
        val fakeDetector = FakeFraudDetector()
        var nowMs = 10_000L

        val monitor = ScreenFraudMonitor(
            fraudDetector = fakeDetector,
            sensitivePageGuard = guard,
            privacyCircuitBreaker = breaker,
            scope = this,
            clock = { nowMs },
        )

        // Unmonitored package -> ignored.
        assertFalse(
            monitor.processScreenSnapshot(
                packageName = "com.example.calculator",
                className = "MainActivity",
                visibleTexts = listOf("公检法安全账户"),
                timestampMs = nowMs,
            ),
        )

        // First WeChat message -> dispatched.
        assertTrue(
            monitor.processScreenSnapshot(
                packageName = "com.tencent.mm",
                className = "com.tencent.mm.ui.LauncherUI",
                visibleTexts = listOf("请开启屏幕共享"),
                timestampMs = nowMs,
            ),
        )
        advanceUntilIdle()
        assertEquals(1, fakeDetector.calls.size)
        assertEquals("微信", fakeDetector.calls.first().sourceApp)

        // Within 1500ms window -> throttled even with different text.
        nowMs += 1_000L
        assertFalse(
            monitor.processScreenSnapshot(
                packageName = "com.tencent.mm",
                className = "com.tencent.mm.ui.LauncherUI",
                visibleTexts = listOf("完全不同的诈骗话术"),
                timestampMs = nowMs,
            ),
        )
        advanceUntilIdle()
        assertEquals(1, fakeDetector.calls.size)

        // Past 1500ms window with IDENTICAL text -> deduplicated by SHA-256 hash.
        nowMs += 1_000L
        assertFalse(
            monitor.processScreenSnapshot(
                packageName = "com.tencent.mm",
                className = "com.tencent.mm.ui.LauncherUI",
                visibleTexts = listOf("请开启屏幕共享"),
                timestampMs = nowMs,
            ),
        )
        advanceUntilIdle()
        assertEquals(1, fakeDetector.calls.size)

        // Past 1500ms window with NEW text -> dispatched!
        nowMs += 2_000L
        assertTrue(
            monitor.processScreenSnapshot(
                packageName = "com.tencent.mm",
                className = "com.tencent.mm.ui.LauncherUI",
                visibleTexts = listOf("点击链接 http://scam.xyz/pay 领红包"),
                timestampMs = nowMs,
            ),
        )
        advanceUntilIdle()
        assertEquals(2, fakeDetector.calls.size)
    }

    @Test
    fun `screen channel guarantees zero capture on sensitive pages and tripped circuit breaker`() = runTest {
        val breaker = PrivacyCircuitBreaker()
        val guard = SensitivePageGuard(circuitBreaker = breaker)
        val fakeDetector = FakeFraudDetector()
        var nowMs = 50_000L

        val monitor = ScreenFraudMonitor(
            fraudDetector = fakeDetector,
            sensitivePageGuard = guard,
            privacyCircuitBreaker = breaker,
            scope = this,
            monitoredPackages = ScreenFraudMonitor.DEFAULT_MONITORED_PACKAGES + ("com.icbc" to "工商银行"),
            clock = { nowMs },
        )

        // 1. Banking app -> blocked & trips breaker.
        assertFalse(
            monitor.processScreenSnapshot(
                packageName = "com.icbc",
                className = "com.icbc.MainActivity",
                visibleTexts = listOf("转账", "余额"),
                timestampMs = nowMs,
            ),
        )
        assertTrue(breaker.isTripped)
        breaker.release()

        // 2. WeChat payment password UI -> blocked.
        nowMs += 3_000L
        assertFalse(
            monitor.processScreenSnapshot(
                packageName = "com.tencent.mm",
                className = "com.tencent.mm.plugin.wallet.pay.ui.WalletPayUI",
                visibleTexts = listOf("微信支付", "安全账户"),
                timestampMs = nowMs,
            ),
        )
        assertTrue(breaker.isTripped)
        breaker.release()

        // 3. Payment password visible text inside WeChat -> blocked.
        nowMs += 3_000L
        assertFalse(
            monitor.processScreenSnapshot(
                packageName = "com.tencent.mm",
                className = "com.tencent.mm.ui.LauncherUI",
                visibleTexts = listOf("请输入支付密码", "公检法"),
                timestampMs = nowMs,
            ),
        )
        assertTrue(breaker.isTripped)
        breaker.release()

        // 4. OTP screen visible text -> blocked.
        nowMs += 3_000L
        assertFalse(
            monitor.processScreenSnapshot(
                packageName = "com.android.mms",
                className = "SmsActivity",
                visibleTexts = listOf("请输入短信验证码", "123456"),
                timestampMs = nowMs,
            ),
        )
        assertTrue(breaker.isTripped)

        // 5. While circuit breaker remains tripped -> even normal WeChat text is zero-captured.
        nowMs += 3_000L
        assertFalse(
            monitor.processScreenSnapshot(
                packageName = "com.tencent.mm",
                className = "com.tencent.mm.ui.LauncherUI",
                visibleTexts = listOf("公检法要求开启屏幕共享"),
                timestampMs = nowMs,
            ),
        )

        advanceUntilIdle()
        assertTrue("Sensitive pages must trigger ZERO detector calls", fakeDetector.calls.isEmpty())
    }

    private data class RecordedCall(
        val channel: FraudChannel,
        val sourceApp: String,
        val rawContent: String,
    )

    private class FakeFraudDetector : FraudDetector {
        val calls = mutableListOf<RecordedCall>()

        override suspend fun evaluateText(
            channel: FraudChannel,
            sourceApp: String,
            rawContent: String,
        ): FraudEvaluationResult {
            calls.add(RecordedCall(channel, sourceApp, rawContent))
            return FraudEvaluationResult(
                isFraud = false,
                riskLevel = FraudRiskLevel.LOW,
                localScore = 0,
                category = null,
                reasonForElder = "",
            )
        }

        override suspend fun syncRulesIfNeeded(force: Boolean): Boolean = false
        override suspend fun flushOfflineAlerts(): Int = 0
    }

    private class RecordingOverlayController : OverlayController {
        val warnings = mutableListOf<FraudAlertOverlayPayload>()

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
            warnings.add(payload)
        }
        override fun hideFraudWarning() = Unit
        override fun hideAll() = Unit
    }
}
