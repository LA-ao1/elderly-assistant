package com.elderly.assistant.guide

import com.elderly.assistant.accessibility.ScreenSnapshot
import com.elderly.assistant.accessibility.UiNodeSnapshot
import com.elderly.assistant.core.network.NetworkClientFactory
import com.elderly.assistant.core.privacy.PrivacyCircuitBreaker
import com.elderly.assistant.core.privacy.SensitivePageGuard
import com.elderly.assistant.core.privacy.TextRedactor
import com.elderly.assistant.core.tts.NoOpTtsSpeaker
import com.elderly.assistant.overlay.HighlightRect
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class SomFallbackPipelineTest {

    @Test
    fun nodeSelectorFiltersVisibleSizeCapsAt40AndRedactsPii() {
        val redactor = TextRedactor()
        val selector = SomNodeSelector(redactor)
        val density = 3f // 24dp = 72px

        val nodes = mutableListOf<UiNodeSnapshot>()
        // Invalid nodes that must be filtered out:
        nodes.add(UiNodeSnapshot(text = "隐藏按钮", bounds = HighlightRect(10, 10, 200, 120), isVisibleToUser = false, isClickable = true))
        nodes.add(UiNodeSnapshot(text = "屏外按钮", bounds = HighlightRect(1200, 100, 1400, 200), isClickable = true))
        nodes.add(UiNodeSnapshot(text = "太小按钮", bounds = HighlightRect(10, 10, 50, 50), isClickable = true)) // 40x40 < 72x72
        nodes.add(UiNodeSnapshot(text = "", contentDescription = "", bounds = HighlightRect(10, 10, 200, 200), isClickable = false, isFocusable = false))

        // PII-containing node that MUST be redacted before upload
        nodes.add(
            UiNodeSnapshot(
                text = "联系13812345678 验证码：482910 卡号6222021234567890",
                contentDescription = "身份证11010119900101123X",
                bounds = HighlightRect(20, 100, 500, 220),
                isClickable = true,
            ),
        )

        // Add 50 valid clickable nodes to test the 40-element cap
        for (i in 0 until 50) {
            val row = i / 4
            val col = i % 4
            val left = 20 + col * 250
            val top = 260 + row * 120
            nodes.add(
                UiNodeSnapshot(
                    text = "功能按钮$i",
                    bounds = HighlightRect(left, top, left + 200, top + 90),
                    isClickable = true,
                ),
            )
        }

        val snap = ScreenSnapshot(
            packageName = "com.tencent.mm",
            className = "com.tencent.mm.ui.SettingsUI",
            timestampMs = 1_000L,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            density = density,
            windowHash = 1,
            nodes = nodes,
        )

        val result = selector.select(snap)
        assertEquals(SomNodeSelector.MAX_SOM_ELEMENTS, result.elements.size)
        assertEquals(SomNodeSelector.MAX_SOM_ELEMENTS, result.boundsByMarkId.size)

        val piiElement = result.elements.first()
        assertEquals(1, piiElement.id)
        assertFalse(piiElement.text.contains("13812345678"))
        assertFalse(piiElement.text.contains("482910"))
        assertFalse(piiElement.text.contains("6222021234567890"))
        assertFalse(piiElement.desc.contains("11010119900101123X"))
        assertTrue(piiElement.text.contains(TextRedactor.PLACEHOLDER_MOBILE))
        assertTrue(piiElement.text.contains(TextRedactor.PLACEHOLDER_OTP))
        assertTrue(piiElement.text.contains(TextRedactor.PLACEHOLDER_BANK_CARD))
        assertTrue(piiElement.desc.contains(TextRedactor.PLACEHOLDER_ID_CARD))
        assertEquals(HighlightRect(20, 100, 500, 220), result.boundsByMarkId[1])
    }

    @Test
    fun bitmapAnnotatorScalesLongEdgeTo1080KeepingAspectRatio() {
        val scaledTall = SomBitmapAnnotator.computeScaledSize(1440, 3200, 1080)
        assertEquals(1080, scaledTall.height)
        assertEquals(486, scaledTall.width)

        val scaledSmall = SomBitmapAnnotator.computeScaledSize(720, 1080, 1080)
        assertEquals(720, scaledSmall.width)
        assertEquals(1080, scaledSmall.height)
    }

    @Test
    fun sensitivePagePreCheckHaltsSomBeforeScreenshotOrNetworkCall() = runTest(StandardTestDispatcher()) {
        val server = MockWebServer()
        server.start()
        try {
            var screenshotCalls = 0
            val overlay = RecordingOverlayController()
            val tts = NoOpTtsSpeaker()
            val breaker = PrivacyCircuitBreaker()
            val guard = SensitivePageGuard(circuitBreaker = breaker)
            var lastState: GuideState = GuideState.Idle

            val coordinator = SomFallbackCoordinator(
                apiService = NetworkClientFactory.createForFixedBaseUrl(server.url("/").toString()),
                sensitivePageGuard = guard,
                circuitBreaker = breaker,
                textRedactor = TextRedactor(),
                imageProvider = SomImageProvider { _, _, _ ->
                    screenshotCalls++
                    "ZmFrZQ=="
                },
                overlayController = overlay,
                ttsSpeaker = tts,
                scope = this,
                onStateChanged = { lastState = it },
                onCallFamily = {},
                onExitRequested = {},
            )

            val bankSnapshot = ScreenSnapshot(
                packageName = "com.icbc",
                className = "com.icbc.TransferActivity",
                timestampMs = 1_000L,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                density = 3f,
                windowHash = 9,
                nodes = listOf(UiNodeSnapshot(text = "转账", bounds = HighlightRect(100, 400, 400, 520), isClickable = true)),
            )

            coordinator.startSession("把字体调大一点", bankSnapshot)
            runCurrent()

            assertTrue(lastState is GuideState.StoppedForPrivacy)
            assertEquals(0, screenshotCalls)
            assertEquals(0, server.requestCount)
            assertNull(overlay.currentHighlight)
            assertNull(overlay.currentNarrationState)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun somMultiRoundHighlightsExactBoundsAdvancesAfter1200msAndStopsAt8Rounds() =
        runTest(StandardTestDispatcher()) {
            val server = MockWebServer()
            // Enqueue 10 responses to verify client strictly caps at 8 rounds
            repeat(10) { idx ->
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
                                "mark_id": 1,
                                "narration": "第${idx + 1}步请点这里",
                                "confidence": 0.92
                              }
                            }
                            """.trimIndent(),
                        ),
                )
            }
            server.start()
            try {
                val overlay = RecordingOverlayController()
                val tts = NoOpTtsSpeaker()
                val breaker = PrivacyCircuitBreaker()
                var lastState: GuideState = GuideState.Idle

                val coordinator = SomFallbackCoordinator(
                    apiService = NetworkClientFactory.createForFixedBaseUrl(server.url("/").toString()),
                    sensitivePageGuard = SensitivePageGuard(circuitBreaker = breaker),
                    circuitBreaker = breaker,
                    textRedactor = TextRedactor(),
                    imageProvider = SomImageProvider { _, _, _ -> "ZmFrZV9zb21fanBlZw==" },
                    overlayController = overlay,
                    ttsSpeaker = tts,
                    scope = this,
                    onStateChanged = { lastState = it },
                    onCallFamily = {},
                    onExitRequested = {},
                )

                fun makeScreen(round: Int) = ScreenSnapshot(
                    packageName = "com.tencent.mm",
                    className = "com.tencent.mm.ui.SettingsPage$round",
                    timestampMs = 1_000L + round * 2_000L,
                    screenWidthPx = 1080,
                    screenHeightPx = 2400,
                    density = 3f,
                    windowHash = round,
                    nodes = listOf(
                        UiNodeSnapshot(
                            text = "通用设置$round",
                            bounds = HighlightRect(100, 300 + round * 20, 500, 420 + round * 20),
                            isClickable = true,
                        ),
                    ),
                )

                coordinator.startSession("把微信字体调大一点", makeScreen(1))
                // Wait for real HTTP call on MockWebServer (runs on OkHttp thread)
                for (round in 1..8) {
                    var waited = 0
                    while (server.requestCount < round && waited < 40) {
                        Thread.sleep(25)
                        runCurrent()
                        waited++
                    }
                    runCurrent()
                    assertEquals(round, server.requestCount)
                    assertEquals(HighlightRect(100, 300 + round * 20, 500, 420 + round * 20), overlay.currentHighlight)

                    // Trigger UI change for next round
                    coordinator.onScreenSnapshot(makeScreen(round + 1))
                    advanceTimeBy(1_250L)
                    runCurrent()
                }

                // After round 8 completes and UI changes, coordinator MUST stop at 8 rounds (never call 9th)
                advanceTimeBy(3_000L)
                runCurrent()
                assertEquals(8, server.requestCount)
                assertTrue(lastState is GuideState.Completed)
                assertNull(overlay.currentHighlight)
            } finally {
                server.shutdown()
            }
        }

    @Test
    fun invalidMarkIdAndTimeoutDowngradeSafelyWithoutHighlightingRandomCoords() = runBlocking {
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
                        "mark_id": 999,
                        "narration": "点999号按钮",
                        "confidence": 0.9
                      }
                    }
                    """.trimIndent(),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(600, TimeUnit.MILLISECONDS)
                .setBody("""{"code":0,"message":"ok","data":{"action":"DONE","narration":"完成"}}"""),
        )
        server.start()
        try {
            val overlay = RecordingOverlayController()
            val tts = NoOpTtsSpeaker()
            val breaker = PrivacyCircuitBreaker()
            val coordinator = SomFallbackCoordinator(
                apiService = NetworkClientFactory.createForFixedBaseUrl(server.url("/").toString()),
                sensitivePageGuard = SensitivePageGuard(circuitBreaker = breaker),
                circuitBreaker = breaker,
                textRedactor = TextRedactor(),
                imageProvider = SomImageProvider { _, _, _ -> "ZmFrZQ==" },
                overlayController = overlay,
                ttsSpeaker = tts,
                scope = this,
                onStateChanged = {},
                onCallFamily = {},
                onExitRequested = {},
                apiTimeoutMs = 150L,
            )

            val screen = ScreenSnapshot(
                packageName = "com.tencent.mm",
                className = "com.tencent.mm.ui.TestUI",
                timestampMs = 1_000L,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                density = 3f,
                windowHash = 1,
                nodes = listOf(
                    UiNodeSnapshot(text = "确定", bounds = HighlightRect(100, 300, 400, 420), isClickable = true),
                ),
            )

            // 1. Invalid mark_id = 999 -> CannotHelp safe downgrade
            val invalidOutcome = coordinator.runSingleStep("测试任务", screen)
            assertTrue(invalidOutcome is SomStepOutcome.CannotHelp)
            assertNull(overlay.currentHighlight)

            // 2. Slow server exceeding real wall-clock timeout -> Failed with friendly network-slow message
            val timeoutOutcome = coordinator.runSingleStep("测试超时", screen)
            assertTrue(timeoutOutcome is SomStepOutcome.Failed)
            assertTrue((timeoutOutcome as SomStepOutcome.Failed).narration.contains("网络有点慢"))
        } finally {
            server.shutdown()
        }
    }
}
