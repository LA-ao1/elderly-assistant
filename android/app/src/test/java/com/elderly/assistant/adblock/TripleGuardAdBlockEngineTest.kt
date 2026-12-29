package com.elderly.assistant.adblock

import android.graphics.Bitmap
import com.elderly.assistant.accessibility.AccessibilityController
import com.elderly.assistant.accessibility.ScreenSnapshot
import com.elderly.assistant.accessibility.UiNodeSnapshot
import com.elderly.assistant.core.privacy.PrivacyCircuitBreaker
import com.elderly.assistant.core.privacy.SensitivePageGuard
import com.elderly.assistant.core.privacy.SensitiveReason
import com.elderly.assistant.core.storage.InMemorySessionStore
import com.elderly.assistant.guide.RecordingOverlayController
import com.elderly.assistant.overlay.HighlightRect
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeAccessibilityController : AccessibilityController {
    override val isServiceConnected: StateFlow<Boolean> = MutableStateFlow(true)
    val gestureClicks = mutableListOf<Pair<Float, Float>>()

    override fun requestScreenshotIfAllowed(onResult: (Bitmap?) -> Unit) = onResult(null)

    override fun performClickAtIfAllowed(x: Float, y: Float, onResult: ((Boolean) -> Unit)?) {
        gestureClicks.add(x to y)
        onResult?.invoke(true)
    }

    override fun performGlobalBack(): Boolean = true
}

@OptIn(ExperimentalCoroutinesApi::class)
class TripleGuardAdBlockEngineTest {

    private fun makeSnapshot(
        pkg: String,
        cls: String,
        timestampMs: Long,
        nodes: List<UiNodeSnapshot>,
        windowHash: Int = (pkg + cls).hashCode(),
    ): ScreenSnapshot = ScreenSnapshot(
        packageName = pkg,
        className = cls,
        timestampMs = timestampMs,
        screenWidthPx = 1080,
        screenHeightPx = 2400,
        density = 3f,
        windowHash = windowHash,
        nodes = nodes,
    )

    private fun createEngine(
        scope: TestScope,
        overlay: RecordingOverlayController = RecordingOverlayController(),
        sessionStore: InMemorySessionStore = InMemorySessionStore(),
        breaker: PrivacyCircuitBreaker = PrivacyCircuitBreaker(),
        controller: FakeAccessibilityController = FakeAccessibilityController(),
        toasts: MutableList<String> = mutableListOf(),
    ): TripleGuardAdBlockEngine {
        return TripleGuardAdBlockEngine(
            overlayController = overlay,
            sensitivePageGuard = SensitivePageGuard(circuitBreaker = breaker),
            circuitBreaker = breaker,
            sessionStore = sessionStore,
            accessibilityControllerProvider = { controller },
            scope = scope,
            onLightToast = { toasts.add(it) },
        )
    }

    @Test
    fun highConfidenceSplashAdAutoClicksViaActionClickAndIncrementsSessionCounter() =
        runTest(StandardTestDispatcher()) {
            val sessionStore = InMemorySessionStore()
            val toasts = mutableListOf<String>()
            val engine = createEngine(this, sessionStore = sessionStore, toasts = toasts)

            var actionClicked = false
            // Top-right corner small button: 160x80 = 12,800px / (1080*2400=2,592,000) = 0.49% <= 6%
            val skipNode = UiNodeSnapshot(
                text = "跳过 3s",
                bounds = HighlightRect(880, 120, 1040, 200),
                isClickable = true,
                clickAction = {
                    actionClicked = true
                    true
                },
            )

            engine.onForegroundAppChanged("com.video.demo", 1_000L)
            val result = engine.processSnapshot(
                makeSnapshot(
                    pkg = "com.video.demo",
                    cls = "com.video.demo.MainActivity",
                    timestampMs = 2_500L, // 1.5s into 0..6s splash window
                    nodes = listOf(skipNode),
                ),
            )

            assertEquals(AdDispositionAction.AUTO_CLICKED, result.action)
            assertEquals(AdConfidence.HIGH_AUTO_CLICK, result.confidence)
            assertTrue(actionClicked)
            assertFalse(result.usedGestureFallback)
            assertEquals(1, sessionStore.adsBlockedCount)
            assertEquals(1, sessionStore.pendingAdsBlockedDelta)
            assertEquals(listOf(AdBlockPolicy.AUTO_SKIP_TOAST_MESSAGE), toasts)
        }

    @Test
    fun highConfidenceNonClickableNodeFallsBackToDispatchGesture() =
        runTest(StandardTestDispatcher()) {
            val sessionStore = InMemorySessionStore()
            val controller = FakeAccessibilityController()
            val engine = createEngine(this, sessionStore = sessionStore, controller = controller)

            val skipNode = UiNodeSnapshot(
                text = "3秒 跳过",
                bounds = HighlightRect(860, 100, 1040, 180),
                isClickable = false,
            )

            engine.onForegroundAppChanged("com.news.demo", 1_000L)
            val result = engine.processSnapshot(
                makeSnapshot(
                    pkg = "com.news.demo",
                    cls = "com.news.demo.SplashActivity",
                    timestampMs = 1_800L,
                    nodes = listOf(skipNode),
                ),
            )

            assertEquals(AdDispositionAction.AUTO_CLICKED, result.action)
            assertTrue(result.usedGestureFallback)
            assertEquals(1, controller.gestureClicks.size)
            assertEquals(950f, controller.gestureClicks.first().first, 0.5f)
            assertEquals(140f, controller.gestureClicks.first().second, 0.5f)
            assertEquals(1, sessionStore.adsBlockedCount)
        }

    @Test
    fun guard1WhitelistExcludesSelfLauncherSettingsAndDialer() =
        runTest(StandardTestDispatcher()) {
            val sessionStore = InMemorySessionStore()
            val engine = createEngine(this, sessionStore = sessionStore)
            val skipNode = UiNodeSnapshot(
                text = "跳过广告",
                bounds = HighlightRect(880, 120, 1040, 200),
                isClickable = true,
                clickAction = { true },
            )

            val whitelisted = listOf(
                "com.elderly.assistant",
                "com.android.settings",
                "com.miui.home",
                "com.android.dialer",
                "com.eg.android.AlipayGphone",
            )
            for (pkg in whitelisted) {
                engine.onForegroundAppChanged(pkg, 1_000L)
                val res = engine.processSnapshot(
                    makeSnapshot(pkg = pkg, cls = "AdActivity", timestampMs = 1_500L, nodes = listOf(skipNode)),
                )
                assertEquals("Package $pkg must be whitelisted", AdDispositionAction.BLOCKED_BY_WHITELIST, res.action)
            }
            assertEquals(0, sessionStore.adsBlockedCount)
        }

    @Test
    fun guard2BlocksAfter6sWithoutAdClassAndNeverClicksNormalWeChatDialog() =
        runTest(StandardTestDispatcher()) {
            val sessionStore = InMemorySessionStore()
            val overlay = RecordingOverlayController()
            val engine = createEngine(this, overlay = overlay, sessionStore = sessionStore)

            val skipNode = UiNodeSnapshot(
                text = "跳过",
                bounds = HighlightRect(880, 120, 1040, 200),
                isClickable = true,
                clickAction = { true },
            )

            engine.onForegroundAppChanged("com.tencent.mm", 1_000L)
            // After 8s on normal WeChat page -> BLOCKED_BY_WINDOW_GUARD
            val lateResult = engine.processSnapshot(
                makeSnapshot(
                    pkg = "com.tencent.mm",
                    cls = "com.tencent.mm.ui.LauncherUI",
                    timestampMs = 9_000L,
                    nodes = listOf(skipNode),
                ),
            )
            assertEquals(AdDispositionAction.BLOCKED_BY_WINDOW_GUARD, lateResult.action)

            // Normal WeChat AlertDialog with "关闭"/"取消" (no ad cues) -> NEVER clicked or highlighted
            val normalDialogRes = engine.processSnapshot(
                makeSnapshot(
                    pkg = "com.tencent.mm",
                    cls = "android.app.AlertDialog",
                    timestampMs = 12_000L,
                    nodes = listOf(
                        UiNodeSnapshot(text = "确定要删除这条聊天记录吗", bounds = HighlightRect(100, 900, 980, 1100)),
                        UiNodeSnapshot(text = "关闭", bounds = HighlightRect(860, 120, 1020, 200), isClickable = true),
                    ),
                ),
            )
            assertEquals(AdDispositionAction.BLOCKED_BY_WINDOW_GUARD, normalDialogRes.action)
            assertNull(overlay.currentHighlight)
            assertEquals(0, sessionStore.adsBlockedCount)

            // Explicit Ad SDK Activity after 20s -> passes Guard 2 and auto-clicks
            val adSdkRes = engine.processSnapshot(
                makeSnapshot(
                    pkg = "com.video.demo",
                    cls = "com.bytedance.sdk.openadsdk.stub.activity.InterstitialAdActivity",
                    timestampMs = 21_000L,
                    nodes = listOf(skipNode),
                ),
            )
            assertEquals(AdDispositionAction.AUTO_CLICKED, adSdkRes.action)
            assertEquals(1, sessionStore.adsBlockedCount)
        }

    @Test
    fun guard3Enforces3SecondCooldownPerPackageAndWindowHash() =
        runTest(StandardTestDispatcher()) {
            val sessionStore = InMemorySessionStore()
            val engine = createEngine(this, sessionStore = sessionStore)
            val skipNode = UiNodeSnapshot(
                text = "跳过 5s",
                bounds = HighlightRect(880, 120, 1040, 200),
                isClickable = true,
                clickAction = { true },
            )

            engine.onForegroundAppChanged("com.video.demo", 1_000L)
            val first = engine.processSnapshot(
                makeSnapshot("com.video.demo", "SplashAdActivity", 1_500L, listOf(skipNode), windowHash = 77),
            )
            assertEquals(AdDispositionAction.AUTO_CLICKED, first.action)
            assertEquals(1, sessionStore.adsBlockedCount)

            // 1.5s later on same (pkg, windowHash) -> blocked by 3s cooldown
            val second = engine.processSnapshot(
                makeSnapshot("com.video.demo", "SplashAdActivity", 3_000L, listOf(skipNode), windowHash = 77),
            )
            assertEquals(AdDispositionAction.BLOCKED_BY_COOLDOWN, second.action)
            assertEquals(1, sessionStore.adsBlockedCount)

            // 3.1s after first click -> cooldown expired, allowed again
            val third = engine.processSnapshot(
                makeSnapshot("com.video.demo", "SplashAdActivity", 4_600L, listOf(skipNode), windowHash = 77),
            )
            assertEquals(AdDispositionAction.AUTO_CLICKED, third.action)
            assertEquals(2, sessionStore.adsBlockedCount)
        }

    @Test
    fun mediumConfidenceNeverAutoClicksHighlightsFor4SecondsAndLowConfidenceIgnored() =
        runTest(StandardTestDispatcher()) {
            val sessionStore = InMemorySessionStore()
            val overlay = RecordingOverlayController()
            val engine = createEngine(this, overlay = overlay, sessionStore = sessionStore)

            var mediumClicked = false
            val closeIcon = UiNodeSnapshot(
                text = "×",
                bounds = HighlightRect(920, 320, 1000, 400),
                isClickable = true,
                clickAction = {
                    mediumClicked = true
                    true
                },
            )

            engine.onForegroundAppChanged("com.shop.demo", 1_000L)
            val mediumRes = engine.processSnapshot(
                makeSnapshot("com.shop.demo", "PopupAdDialog", 2_000L, listOf(closeIcon)),
            )
            assertEquals(AdDispositionAction.HIGHLIGHTED_ONLY, mediumRes.action)
            assertEquals(AdConfidence.MEDIUM_HIGHLIGHT_ONLY, mediumRes.confidence)
            assertFalse("Medium confidence MUST NEVER auto-click", mediumClicked)
            assertEquals(0, sessionStore.adsBlockedCount)
            assertEquals(closeIcon.bounds, overlay.currentHighlight)
            assertEquals(AdBlockPolicy.MEDIUM_HIGHLIGHT_LABEL, overlay.currentHighlightLabel)

            // Auto-hides after 4 seconds
            advanceTimeBy(4_100L)
            runCurrent()
            assertNull(overlay.currentHighlight)

            // Center-screen "跳过" MUST downgrade to MEDIUM highlight-only (not auto-clicked!)
            val centerSkip = UiNodeSnapshot(
                text = "跳过",
                bounds = HighlightRect(440, 1150, 640, 1250),
                isClickable = true,
                clickAction = { true },
            )
            val centerRes = engine.processSnapshot(
                makeSnapshot("com.shop.demo", "PopupAdDialog", 7_000L, listOf(centerSkip)),
            )
            assertEquals(AdDispositionAction.HIGHLIGHTED_ONLY, centerRes.action)
            assertEquals(0, sessionStore.adsBlockedCount)

            // Normal "取消" / "返回" button -> LOW_IGNORE
            val cancelBtn = UiNodeSnapshot(
                text = "取消",
                bounds = HighlightRect(100, 1800, 400, 1900),
                isClickable = true,
            )
            val lowRes = engine.processSnapshot(
                makeSnapshot("com.shop.demo", "PopupAdDialog", 8_000L, listOf(cancelBtn)),
            )
            assertEquals(AdDispositionAction.IGNORED, lowRes.action)
        }

    @Test
    fun privacyCircuitBreakerCompletelyHaltsAdEngine() = runTest(StandardTestDispatcher()) {
        val sessionStore = InMemorySessionStore()
        val breaker = PrivacyCircuitBreaker()
        val engine = createEngine(this, sessionStore = sessionStore, breaker = breaker)
        val skipNode = UiNodeSnapshot(
            text = "跳过 3s",
            bounds = HighlightRect(880, 120, 1040, 200),
            isClickable = true,
            clickAction = { true },
        )

        breaker.trip(SensitiveReason.PAYMENT_PASSWORD_PAGE, "cls:WalletPayUI", "com.tencent.mm", "WalletPayUI")
        engine.onForegroundAppChanged("com.video.demo", 1_000L)
        val res = engine.processSnapshot(
            makeSnapshot("com.video.demo", "SplashAdActivity", 1_500L, listOf(skipNode)),
        )
        assertEquals(AdDispositionAction.BLOCKED_BY_PRIVACY, res.action)
        assertEquals(0, sessionStore.adsBlockedCount)
    }
}
