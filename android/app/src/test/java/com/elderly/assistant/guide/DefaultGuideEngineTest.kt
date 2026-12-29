package com.elderly.assistant.guide

import com.elderly.assistant.accessibility.ScreenSnapshot
import com.elderly.assistant.accessibility.UiNodeSnapshot
import com.elderly.assistant.core.network.NetworkClientFactory
import com.elderly.assistant.core.privacy.PrivacyCircuitBreaker
import com.elderly.assistant.core.privacy.SensitivePageGuard
import com.elderly.assistant.core.privacy.TextRedactor
import com.elderly.assistant.core.tts.NoOpTtsSpeaker
import com.elderly.assistant.overlay.FraudAlertOverlayPayload
import com.elderly.assistant.overlay.GuideNarrationBarState
import com.elderly.assistant.overlay.HighlightRect
import com.elderly.assistant.overlay.OverlayController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

internal class RecordingOverlayController : OverlayController {
    var currentHighlight: HighlightRect? = null
    var currentHighlightLabel: String? = null
    var currentNarrationState: GuideNarrationBarState? = null
    var currentFraudPayload: FraudAlertOverlayPayload? = null
    var lastOnReturnToApp: (() -> Unit)? = null
    var lastOnReplay: (() -> Unit)? = null
    var lastOnExit: (() -> Unit)? = null
    var lastOnCallFamily: (() -> Unit)? = null
    var highlightShowCount: Int = 0
    var highlightHideCount: Int = 0

    override fun showHighlight(rect: HighlightRect, label: String?) {
        currentHighlight = rect
        currentHighlightLabel = label
        highlightShowCount++
    }

    override fun hideHighlight() {
        currentHighlight = null
        currentHighlightLabel = null
        highlightHideCount++
    }

    override fun showNarrationBar(
        state: GuideNarrationBarState,
        onReplay: () -> Unit,
        onExit: () -> Unit,
        onCallFamily: () -> Unit,
        onReturnToApp: (() -> Unit)?,
    ) {
        currentNarrationState = state
        lastOnReplay = onReplay
        lastOnExit = onExit
        lastOnCallFamily = onCallFamily
        lastOnReturnToApp = onReturnToApp
    }

    override fun hideNarrationBar() {
        currentNarrationState = null
    }

    override fun showFraudWarning(
        payload: FraudAlertOverlayPayload,
        onDismissToHome: () -> Unit,
        onCallFamily: () -> Unit,
    ) {
        currentFraudPayload = payload
    }

    override fun hideFraudWarning() {
        currentFraudPayload = null
    }

    override fun hideAll() {
        hideHighlight()
        hideNarrationBar()
        hideFraudWarning()
    }
}

internal class RecordingSystemActions : GuideSystemActions {
    val launchedPackages = mutableListOf<String>()
    var familyDialCount: Int = 0

    override fun launchApp(packageName: String): Boolean {
        launchedPackages.add(packageName)
        return true
    }

    override fun dialEmergencyFamily(): Boolean {
        familyDialCount++
        return true
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultGuideEngineTest {

    private fun loadPresetRepo(): TeachingScriptRepository {
        val dir = listOf(
            File("src/main/assets/scripts"),
            File("app/src/main/assets/scripts"),
            File("android/app/src/main/assets/scripts"),
        ).first { it.isDirectory }
        val scripts = TeachingScriptRepository.PRESET_SCRIPT_FILES.map { rel ->
            val fileName = rel.substringAfterLast('/')
            TeachingScriptRepository.parseScript(File(dir, fileName).readText(Charsets.UTF_8))
        }
        return TeachingScriptRepository.fromScripts(scripts)
    }

    private fun snapshot(
        pkg: String = "com.tencent.mm",
        cls: String = "com.tencent.mm.ui.LauncherUI",
        timestampMs: Long = 1_000L,
        nodes: List<UiNodeSnapshot> = emptyList(),
    ): ScreenSnapshot = ScreenSnapshot(
        packageName = pkg,
        className = cls,
        timestampMs = timestampMs,
        screenWidthPx = 1080,
        screenHeightPx = 2400,
        density = 3f,
        windowHash = (pkg + cls).hashCode(),
        nodes = nodes,
    )

    private fun createEngine(
        scope: TestScope,
        overlay: RecordingOverlayController = RecordingOverlayController(),
        tts: NoOpTtsSpeaker = NoOpTtsSpeaker(),
        breaker: PrivacyCircuitBreaker = PrivacyCircuitBreaker(),
        actions: RecordingSystemActions = RecordingSystemActions(),
        apiBaseUrl: String = "http://localhost:1/",
        somImageProvider: SomImageProvider = SomImageProvider { _, _, _ -> "ZmFrZV9pbWFnZQ==" },
        clock: () -> Long = { 1_000L },
    ): DefaultGuideEngine {
        val guard = SensitivePageGuard(circuitBreaker = breaker)
        return DefaultGuideEngine(
            scriptRepository = loadPresetRepo(),
            overlayController = overlay,
            ttsSpeaker = tts,
            sensitivePageGuard = guard,
            circuitBreaker = breaker,
            textRedactor = TextRedactor(),
            guideFallbackApiService = NetworkClientFactory.createForFixedBaseUrl(apiBaseUrl),
            somImageProvider = somImageProvider,
            systemActions = actions,
            scope = scope,
            clock = clock,
        )
    }

    @Test
    fun wxScanScriptAdvancesThroughAllStepsAndCompletesOffline() = runTest(StandardTestDispatcher()) {
        val overlay = RecordingOverlayController()
        val tts = NoOpTtsSpeaker()
        val actions = RecordingSystemActions()
        val engine = createEngine(this, overlay = overlay, tts = tts, actions = actions)

        engine.startScript("wx_scan")
        assertEquals(listOf("com.tencent.mm"), actions.launchedPackages)
        assertTrue(engine.state.value is GuideState.RunningScript)
        assertEquals(1, (engine.state.value as GuideState.RunningScript).stepId)

        // Step 1: CONTENT_DESC matches "更多功能按钮"
        val plusRect = HighlightRect(950, 90, 1050, 190)
        engine.onScreenSnapshot(
            snapshot(
                nodes = listOf(
                    UiNodeSnapshot(contentDescription = "更多功能按钮", bounds = plusRect, isClickable = true),
                ),
            ),
        )
        assertEquals(plusRect, overlay.currentHighlight)
        assertFalse(overlay.currentNarrationState!!.dockAtTop)

        // User clicks '+', menu with "扫一扫" appears -> advances to Step 2
        val scanRect = HighlightRect(620, 420, 1020, 560)
        engine.onScreenSnapshot(
            snapshot(
                nodes = listOf(
                    UiNodeSnapshot(text = "发起群聊", bounds = HighlightRect(620, 260, 1020, 400)),
                    UiNodeSnapshot(text = "扫一扫", bounds = scanRect, isClickable = true),
                ),
            ),
        )
        assertEquals(2, (engine.state.value as GuideState.RunningScript).stepId)
        assertEquals(scanRect, overlay.currentHighlight)

        // Camera scanner activity opens -> advances to terminal Step 3
        engine.onScreenSnapshot(snapshot(cls = "com.tencent.mm.plugin.scanner.ui.BaseScanUI"))
        assertTrue(engine.state.value is GuideState.Completed)
        assertNull(overlay.currentHighlight)
        assertTrue(tts.spokenHistory.last().contains("扫码框"))
        advanceUntilIdle()
    }

    @Test
    fun jumpAheadLookaheadSkipsDirectlyToMatchingFutureStep() = runTest(StandardTestDispatcher()) {
        val overlay = RecordingOverlayController()
        val engine = createEngine(this, overlay = overlay)

        engine.startScript("wx_scan")
        // User already opened the dropdown showing "扫一扫" (Step 2) before Step 1 was ever rendered
        val scanRect = HighlightRect(620, 420, 1020, 560)
        engine.onScreenSnapshot(
            snapshot(
                nodes = listOf(
                    UiNodeSnapshot(text = "扫一扫", bounds = scanRect, isClickable = true),
                ),
            ),
        )
        val state = engine.state.value as GuideState.RunningScript
        assertEquals(2, state.stepId)
        assertEquals(scanRect, overlay.currentHighlight)

        // Now jump straight from Step 1 of a fresh session to BaseScanUI (terminal Step 3)
        engine.startScript("wx_scan")
        engine.onScreenSnapshot(snapshot(cls = "com.tencent.mm.plugin.scanner.ui.BaseScanUI"))
        assertTrue(engine.state.value is GuideState.Completed)
        advanceUntilIdle()
    }

    @Test
    fun leavingTargetPackageOver2SecondsShowsReturnToAppDeviation() = runTest(StandardTestDispatcher()) {
        val overlay = RecordingOverlayController()
        val tts = NoOpTtsSpeaker()
        val actions = RecordingSystemActions()
        val engine = createEngine(this, overlay = overlay, tts = tts, actions = actions)

        engine.startScript("wx_scan")
        // Switch away to another app
        engine.onScreenSnapshot(snapshot(pkg = "com.other.browser", timestampMs = 1_000L))
        advanceTimeBy(1_500L)
        runCurrent()
        assertTrue("Should not deviate before 2s", engine.state.value is GuideState.RunningScript)

        // Pass 2s threshold
        advanceTimeBy(600L)
        runCurrent()
        assertTrue(engine.state.value is GuideState.Deviated)
        assertTrue(overlay.currentNarrationState!!.showReturnToAppButton)
        assertNull(overlay.currentHighlight)
        assertNotNull(overlay.lastOnReturnToApp)

        // Tapping [带我回去] relaunches WeChat
        overlay.lastOnReturnToApp?.invoke()
        assertEquals(2, actions.launchedPackages.count { it == "com.tencent.mm" })
        engine.stop()
    }

    @Test
    fun stepTimeoutSpeaksDeviationHintAndPromptsBack() = runTest(StandardTestDispatcher()) {
        val overlay = RecordingOverlayController()
        val tts = NoOpTtsSpeaker()
        val engine = createEngine(this, overlay = overlay, tts = tts)

        engine.startScript("wx_scan")
        advanceTimeBy(15_100L)
        runCurrent()

        assertTrue(tts.spokenHistory.any { it.contains("好像点偏了") })
        assertTrue(overlay.currentNarrationState!!.narration.contains("退回上一步"))
        engine.stop()
    }

    @Test
    fun redPacketEntersPaymentPasswordPageTriggersImmediatePrivacyStopAndNoAutoResume() =
        runTest(StandardTestDispatcher()) {
            val overlay = RecordingOverlayController()
            val tts = NoOpTtsSpeaker()
            val breaker = PrivacyCircuitBreaker()
            val engine = createEngine(this, overlay = overlay, tts = tts, breaker = breaker)

            engine.startScript("wx_red_packet")

            // Step 1 -> Step 2 (in chat)
            val bottomPlusRect = HighlightRect(940, 2180, 1068, 2340)
            engine.onScreenSnapshot(
                snapshot(
                    nodes = listOf(
                        UiNodeSnapshot(contentDescription = "更多功能按钮，已折叠", bounds = bottomPlusRect, isClickable = true),
                    ),
                ),
            )
            assertEquals(2, (engine.state.value as GuideState.RunningScript).stepId)
            // Bottom 25% target -> narration bar MUST shift to top!
            assertTrue(overlay.currentNarrationState!!.dockAtTop)

            // Step 2 -> Step 3 -> Step 4 ("塞钱进红包")
            val sendBtnRect = HighlightRect(180, 1380, 900, 1540)
            engine.onScreenSnapshot(
                snapshot(
                    nodes = listOf(
                        UiNodeSnapshot(text = "塞钱进红包", bounds = sendBtnRect, isClickable = true),
                    ),
                ),
            )
            assertEquals(4, (engine.state.value as GuideState.RunningScript).stepId)
            assertEquals(sendBtnRect, overlay.currentHighlight)

            // Entering WeChat Payment Password page (WalletPayUI + "请输入支付密码")
            engine.onScreenSnapshot(
                snapshot(
                    cls = "com.tencent.mm.plugin.wallet_core.ui.WalletPayUI",
                    nodes = listOf(
                        UiNodeSnapshot(text = "请输入支付密码", bounds = HighlightRect(100, 600, 980, 720)),
                    ),
                ),
            )

            assertTrue(engine.state.value is GuideState.StoppedForPrivacy)
            assertNull("Highlight MUST disappear on payment page", overlay.currentHighlight)
            assertNull("Narration bar MUST disappear on payment page", overlay.currentNarrationState)
            assertTrue(tts.spokenHistory.last().contains("密码"))
            assertTrue(tts.spokenHistory.last().contains("隐私"))

            // Leaving password page back to normal WeChat MUST NOT auto-resume script (Ticket 010)
            breaker.release("com.tencent.mm", "com.tencent.mm.ui.LauncherUI")
            val highlightCountBefore = overlay.highlightShowCount
            engine.onScreenSnapshot(
                snapshot(
                    nodes = listOf(
                        UiNodeSnapshot(text = "塞钱进红包", bounds = sendBtnRect, isClickable = true),
                    ),
                ),
            )
            assertTrue(engine.state.value is GuideState.StoppedForPrivacy)
            assertEquals(highlightCountBefore, overlay.highlightShowCount)
        }

    @Test
    fun regionFallbackActivatesWhenTextAndContentDescMissing() = runTest(StandardTestDispatcher()) {
        val overlay = RecordingOverlayController()
        val engine = createEngine(this, overlay = overlay)

        engine.startScript("wx_scan")
        // No "更多功能按钮" node in tree -> falls back to REGION_FALLBACK [0.85, 0.03, 0.99, 0.11] on 1080x2400
        engine.onScreenSnapshot(
            snapshot(
                nodes = listOf(
                    UiNodeSnapshot(text = "微信", bounds = HighlightRect(40, 80, 200, 160)),
                ),
            ),
        )
        assertEquals(HighlightRect(918, 72, 1069, 264), overlay.currentHighlight)
        engine.stop()
    }

    @Test
    fun hospitalRegisterMissingWebViewNodeTriggersSingleStepSomFallback() = runTest(StandardTestDispatcher()) {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "code": 0,
                      "message": "ok",
                      "data": {
                        "action": "CLICK",
                        "mark_id": 2,
                        "narration": "请点页面中间的预约挂号图标",
                        "confidence": 0.94
                      }
                    }
                    """.trimIndent(),
                ),
        )
        server.start()
        try {
            val overlay = RecordingOverlayController()
            val tts = NoOpTtsSpeaker()
            val engine = createEngine(
                scope = this,
                overlay = overlay,
                tts = tts,
                apiBaseUrl = server.url("/").toString(),
            )

            engine.startScript("hospital_register")
            // Jump-ahead to Step 3 ("医疗健康")
            engine.onScreenSnapshot(
                snapshot(
                    nodes = listOf(
                        UiNodeSnapshot(text = "医疗健康", bounds = HighlightRect(100, 800, 400, 960), isClickable = true),
                    ),
                ),
            )
            assertEquals(3, (engine.state.value as GuideState.RunningScript).stepId)

            // Transition to WebView/MiniProgram page where Step 3 advance condition ("医院挂号") matches,
            // entering Step 4 where "预约挂号" text node is missing and only an unlabeled icon exists (mark_id = 2)
            val unlabeledIconRect = HighlightRect(120, 620, 380, 880)
            engine.onScreenSnapshot(
                snapshot(
                    cls = "com.tencent.mm.plugin.appbrand.ui.AppBrandUI",
                    nodes = listOf(
                        UiNodeSnapshot(text = "医院挂号", bounds = HighlightRect(40, 120, 400, 220)),
                        UiNodeSnapshot(text = "", contentDescription = "", bounds = unlabeledIconRect, isClickable = true),
                    ),
                ),
            )
            assertEquals(4, (engine.state.value as GuideState.RunningScript).stepId)

            // Wait briefly for OkHttp background round-trip to MockWebServer and resume coroutine
            runCurrent()
            var waited = 0
            while (overlay.currentHighlight != unlabeledIconRect && waited < 60) {
                Thread.sleep(25)
                runCurrent()
                waited++
            }

            assertEquals(1, server.requestCount)
            assertEquals(unlabeledIconRect, overlay.currentHighlight)
            assertTrue(tts.spokenHistory.any { it.contains("预约挂号图标") })
            engine.stop()
        } finally {
            server.shutdown()
        }
    }
}
