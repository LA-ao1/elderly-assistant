package com.elderly.assistant.integration

import android.graphics.Bitmap
import com.elderly.assistant.accessibility.AccessibilityController
import com.elderly.assistant.accessibility.ScreenSnapshot
import com.elderly.assistant.accessibility.UiNodeSnapshot
import com.elderly.assistant.adblock.AdBlockPolicy
import com.elderly.assistant.adblock.AdConfidence
import com.elderly.assistant.adblock.AdDispositionAction
import com.elderly.assistant.adblock.TripleGuardAdBlockEngine
import com.elderly.assistant.app.LauncherComponentController
import com.elderly.assistant.app.RoleRouteDestination
import com.elderly.assistant.app.RoleSelectionCoordinator
import com.elderly.assistant.core.network.AlertEventDto
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.BillOrderDto
import com.elderly.assistant.core.network.BindCodeRequest
import com.elderly.assistant.core.network.CreateBillRequest
import com.elderly.assistant.core.network.ElderBindRequest
import com.elderly.assistant.core.network.FamilySseEvent
import com.elderly.assistant.core.network.HeartbeatRequest
import com.elderly.assistant.core.network.NetworkClientFactory
import com.elderly.assistant.core.network.NetworkClients
import com.elderly.assistant.core.network.RegisterRequest
import com.elderly.assistant.core.network.UpdateBillStatusRequest
import com.elderly.assistant.core.network.UpdateGuardPinRequest
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.privacy.PrivacyCircuitBreaker
import com.elderly.assistant.core.privacy.SensitivePageGuard
import com.elderly.assistant.core.privacy.TextRedactor
import com.elderly.assistant.core.storage.InMemorySessionStore
import com.elderly.assistant.core.storage.UserRole
import com.elderly.assistant.core.tts.NoOpTtsSpeaker
import com.elderly.assistant.core.ui.QrCodeHelper
import com.elderly.assistant.elder.BillAmountParser
import com.elderly.assistant.elder.ElderGuardPinManager
import com.elderly.assistant.elder.PaidBillTransitionTracker
import com.elderly.assistant.elder.PinVerifyResult
import com.elderly.assistant.family.FamilyEventNotifier
import com.elderly.assistant.family.FamilySyncEngine
import com.elderly.assistant.family.FamilySyncStateStore
import com.elderly.assistant.family.SyncConnectionMode
import com.elderly.assistant.fraud.CallFraudHandler
import com.elderly.assistant.fraud.DefaultFraudDetector
import com.elderly.assistant.fraud.FraudChannel
import com.elderly.assistant.fraud.FraudFallbackNotifier
import com.elderly.assistant.fraud.FraudRiskLevel
import com.elderly.assistant.fraud.FraudRuleRepository
import com.elderly.assistant.fraud.FraudWarningPresenter
import com.elderly.assistant.fraud.LocalFraudRuleEngine
import com.elderly.assistant.guide.DefaultGuideEngine
import com.elderly.assistant.guide.GuideState
import com.elderly.assistant.guide.GuideSystemActions
import com.elderly.assistant.guide.SomFallbackCoordinator
import com.elderly.assistant.guide.SomImageProvider
import com.elderly.assistant.guide.SomNodeSelector
import com.elderly.assistant.guide.SomStepOutcome
import com.elderly.assistant.guide.TeachingScriptRepository
import com.elderly.assistant.overlay.FraudAlertOverlayPayload
import com.elderly.assistant.overlay.GuideNarrationBarState
import com.elderly.assistant.overlay.HighlightRect
import com.elderly.assistant.overlay.OverlayController
import com.elderly.assistant.voice.VoiceIntentResolver
import com.elderly.assistant.voice.VoiceIntentResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * Full-stack cross-platform End-to-End Acceptance & Fault Injection Suite
 * (Ticket 023 + docs/spec.md §8 all 5 DoD scenarios + §6.2 degradation matrix).
 *
 * Launches the REAL compiled Node.js + SQLite backend (`server/dist/index.js`) on an ephemeral
 * localhost port backed by an isolated temporary SQLite database, wires REAL Android networking,
 * SSE, anti-fraud, rule hot-update, voice intent, teaching script, SoM, adblock, and bill engines,
 * and cleans up the server process and temporary DB directory unconditionally in [tearDownServer].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FullStackE2EIntegrationTest {

    companion object {
        private var serverProcess: Process? = null
        private var tempDir: File? = null
        private lateinit var liveServerBaseUrl: String

        @JvmStatic
        @BeforeClass
        fun startLiveNodeServer() {
            val distEntry = locateServerDistEntry()
            val port = ServerSocket(0).use { it.localPort }
            val dir = Files.createTempDirectory("elderly-fullstack-e2e-").toFile()
            tempDir = dir
            val dbFile = File(dir, "elderly-e2e.db")

            val pb = ProcessBuilder("node", distEntry.absolutePath).apply {
                directory(distEntry.parentFile?.parentFile)
                redirectErrorStream(true)
                environment()["PORT"] = port.toString()
                environment()["HOST"] = "127.0.0.1"
                environment()["DB_PATH"] = dbFile.absolutePath
                environment()["JWT_SECRET"] = "fullstack-e2e-test-jwt-secret-min-32-chars"
                environment()["LLM_API_KEY"] = ""
                environment()["VLM_API_KEY"] = ""
                environment()["ASR_API_KEY"] = ""
                environment()["SSE_HEARTBEAT_MS"] = "25000"
            }

            val proc = pb.start()
            serverProcess = proc

            // Drain process stdout on a daemon thread so output buffers never block Node.js.
            val serverLogs = StringBuilder()
            Thread {
                runCatching {
                    proc.inputStream.bufferedReader().forEachLine { line ->
                        synchronized(serverLogs) {
                            if (serverLogs.length < 8_192) {
                                serverLogs.appendLine(line)
                            }
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }

            liveServerBaseUrl = "http://127.0.0.1:$port"
            val healthClient = OkHttpClient.Builder()
                .connectTimeout(1, TimeUnit.SECONDS)
                .readTimeout(1, TimeUnit.SECONDS)
                .build()

            val deadline = System.currentTimeMillis() + 12_000L
            var ready = false
            while (System.currentTimeMillis() < deadline && proc.isAlive) {
                val ok = runCatching {
                    healthClient.newCall(
                        Request.Builder().url("$liveServerBaseUrl/api/v1/health").get().build(),
                    ).execute().use { resp -> resp.isSuccessful }
                }.getOrDefault(false)
                if (ok) {
                    ready = true
                    break
                }
                Thread.sleep(100)
            }
            healthClient.dispatcher.executorService.shutdown()
            healthClient.connectionPool.evictAll()

            if (!ready) {
                proc.destroyForcibly()
                val logSnapshot = synchronized(serverLogs) { serverLogs.toString() }
                throw IllegalStateException(
                    "Failed to start live Node.js server at $liveServerBaseUrl (alive=${proc.isAlive}). Logs:\n$logSnapshot",
                )
            }
        }

        @JvmStatic
        @AfterClass
        fun tearDownServer() {
            runCatching {
                serverProcess?.destroyForcibly()
                serverProcess?.waitFor(5, TimeUnit.SECONDS)
            }
            serverProcess = null
            runCatching {
                tempDir?.deleteRecursively()
            }
            tempDir = null
        }

        private fun locateServerDistEntry(): File {
            val candidates = listOf(
                File("../../server/dist/index.js"),
                File("../server/dist/index.js"),
                File("server/dist/index.js"),
            ).map { it.canonicalFile }
            return candidates.firstOrNull { it.isFile }
                ?: error(
                    "Compiled server entry not found (checked: ${candidates.joinToString()}). " +
                        "Run `cd server && npm run build` before running FullStackE2EIntegrationTest.",
                )
        }

        private fun locateAssetsDir(): File {
            return listOf(
                File("src/main/assets"),
                File("app/src/main/assets"),
                File("android/app/src/main/assets"),
            ).first { it.isDirectory }
        }
    }

    // ==================== Shared Test Doubles & Helpers ====================

    private class InMemoryLauncherController : LauncherComponentController {
        private var enabled: Boolean = false
        override fun enableLauncher() {
            enabled = true
        }

        override fun disableLauncher() {
            enabled = false
        }

        override fun isLauncherEnabled(): Boolean = enabled
    }

    private class RecordingFamilyNotifier : FamilyEventNotifier {
        val alerts: MutableList<AlertEventDto> = Collections.synchronizedList(mutableListOf())
        val bills: MutableList<BillOrderDto> = Collections.synchronizedList(mutableListOf())
        val bindNicknames: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun notifyAlert(alert: AlertEventDto) {
            alerts.add(alert)
        }

        override fun notifyNewBill(bill: BillOrderDto) {
            bills.add(bill)
        }

        override fun notifyBindSuccess(elderNickname: String) {
            bindNicknames.add(elderNickname)
        }
    }

    private class E2ERecordingOverlayController : OverlayController {
        var currentHighlight: HighlightRect? = null
        var currentHighlightLabel: String? = null
        var currentNarrationState: GuideNarrationBarState? = null
        var currentFraudPayload: FraudAlertOverlayPayload? = null
        var lastOnReturnToApp: (() -> Unit)? = null
        val fraudPayloads: MutableList<FraudAlertOverlayPayload> = Collections.synchronizedList(mutableListOf())
        var highlightShowCount: Int = 0

        override fun showHighlight(rect: HighlightRect, label: String?) {
            currentHighlight = rect
            currentHighlightLabel = label
            highlightShowCount++
        }

        override fun hideHighlight() {
            currentHighlight = null
            currentHighlightLabel = null
        }

        override fun showNarrationBar(
            state: GuideNarrationBarState,
            onReplay: () -> Unit,
            onExit: () -> Unit,
            onCallFamily: () -> Unit,
            onReturnToApp: (() -> Unit)?,
        ) {
            currentNarrationState = state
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
            fraudPayloads.add(payload)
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

    private data class BoundPair(
        val familySession: InMemorySessionStore,
        val familyClients: NetworkClients,
        val elderSession: InMemorySessionStore,
        val elderClients: NetworkClients,
        val familyId: String,
    ) {
        fun close() {
            familyClients.okHttpClient.dispatcher.executorService.shutdown()
            familyClients.okHttpClient.connectionPool.evictAll()
            elderClients.okHttpClient.dispatcher.executorService.shutdown()
            elderClients.okHttpClient.connectionPool.evictAll()
        }
    }

    private suspend fun registerAndBindPair(
        phone: String,
        familyName: String,
        elderNickname: String,
    ): BoundPair {
        val familySession = InMemorySessionStore(defaultServerUrl = liveServerBaseUrl).apply {
            role = UserRole.FAMILY
        }
        val familyClients = NetworkClientFactory.create(familySession, enableHttpLogging = false)

        val regRes = safeApiCall {
            familyClients.apiService.register(
                RegisterRequest(
                    phone = phone,
                    password = "Password123!",
                    nickname = "女儿",
                    familyName = familyName,
                ),
            )
        }
        assertTrue("Family register failed: $regRes", regRes is ApiResult.Success)
        val regData = (regRes as ApiResult.Success).data
        familySession.familyToken = regData.familyToken
        familySession.familyId = regData.family.id
        familySession.familyName = regData.family.name
        familySession.guardPin = regData.family.guardPin

        val codeRes = safeApiCall {
            familyClients.apiService.createBindCode(BindCodeRequest(elderNickname = elderNickname))
        }
        assertTrue("Create bind code failed: $codeRes", codeRes is ApiResult.Success)
        val qrPayload = (codeRes as ApiResult.Success).data.qrPayload
        val extractedCode = QrCodeHelper.extractBindCode(qrPayload)
        assertNotNull("QrCodeHelper must parse server qr_payload", extractedCode)

        val elderSession = InMemorySessionStore(defaultServerUrl = liveServerBaseUrl).apply {
            role = UserRole.ELDER
        }
        val elderClients = NetworkClientFactory.create(elderSession, enableHttpLogging = false)

        val bindRes = safeApiCall {
            elderClients.apiService.bindElderDevice(
                ElderBindRequest(
                    code = extractedCode!!,
                    deviceUuid = elderSession.getOrCreateDeviceUuid(),
                    deviceModel = "Xiaomi 14 E2E",
                ),
            )
        }
        assertTrue("Elder bind failed: $bindRes", bindRes is ApiResult.Success)
        val bindData = (bindRes as ApiResult.Success).data
        elderSession.elderDeviceToken = bindData.elderDeviceToken
        elderSession.familyId = bindData.familyId
        elderSession.familyName = bindData.familyName
        elderSession.guardPin = bindData.guardPin
        elderSession.emergencyPhone = bindData.emergencyPhone

        return BoundPair(
            familySession = familySession,
            familyClients = familyClients,
            elderSession = elderSession,
            elderClients = elderClients,
            familyId = regData.family.id,
        )
    }

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        pollMs: Long = 40L,
        condition: () -> Boolean,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            delay(pollMs)
        }
        return condition()
    }

    private fun loadAllPresetScripts(): TeachingScriptRepository {
        val scriptsDir = File(locateAssetsDir(), "scripts")
        val scripts = TeachingScriptRepository.PRESET_SCRIPT_FILES.map { rel ->
            TeachingScriptRepository.parseScript(
                File(scriptsDir, rel.substringAfterLast('/')).readText(Charsets.UTF_8),
            )
        }
        return TeachingScriptRepository.fromScripts(scripts)
    }

    private fun readBundledFraudRulesJson(): String =
        File(locateAssetsDir(), "rules/default_fraud_rules.json").readText(Charsets.UTF_8)

    private fun snapshot(
        pkg: String = "com.tencent.mm",
        cls: String = "com.tencent.mm.ui.LauncherUI",
        timestampMs: Long = 1_000L,
        windowHash: Int = (pkg + cls).hashCode(),
        nodes: List<UiNodeSnapshot> = emptyList(),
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

    // ==================== Scenario 1 (Spec §8 用例 1) ====================

    @Test
    fun scenario1_careBindingLiveSseLauncherRedLineAndGuardPin(): Unit = runBlocking {
        val familyLauncher = InMemoryLauncherController()
        val elderLauncher = InMemoryLauncherController()
        val familySession = InMemorySessionStore(defaultServerUrl = liveServerBaseUrl)
        val elderSession = InMemorySessionStore(defaultServerUrl = liveServerBaseUrl)

        val familyRouter = RoleSelectionCoordinator(familySession, familyLauncher)
        val elderRouter = RoleSelectionCoordinator(elderSession, elderLauncher)

        // Red line: UNSET & FAMILY must NEVER enable LauncherActivity
        assertEquals(RoleRouteDestination.ROLE_SELECTOR, familyRouter.resolveStartupDestination())
        assertFalse(familyLauncher.isLauncherEnabled())
        familyRouter.selectFamilyRole()
        assertFalse("FAMILY device MUST keep LauncherActivity DISABLED", familyLauncher.isLauncherEnabled())
        assertEquals(RoleRouteDestination.FAMILY_HOME, familyRouter.resolveStartupDestination())
        assertFalse(familyLauncher.isLauncherEnabled())

        val familyClients = NetworkClientFactory.create(familySession, enableHttpLogging = false)
        val elderClients = NetworkClientFactory.create(elderSession, enableHttpLogging = false)
        val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val stateStore = FamilySyncStateStore()
        val notifier = RecordingFamilyNotifier()
        val syncEngine = FamilySyncEngine(
            sseEventsProvider = { familyClients.sseClient.observeEvents() },
            apiServiceProvider = { familyClients.apiService },
            stateStore = stateStore,
            notifier = notifier,
        )

        try {
            // 1. Family registers on LIVE server
            val reg = safeApiCall {
                familyClients.apiService.register(
                    RegisterRequest(
                        phone = "13811110001",
                        password = "Password123!",
                        nickname = "大女儿",
                        familyName = "用例1张阿姨家",
                    ),
                )
            } as ApiResult.Success
            familySession.familyToken = reg.data.familyToken
            familySession.familyId = reg.data.family.id
            familySession.guardPin = reg.data.family.guardPin
            assertEquals("1234", reg.data.family.guardPin)

            // 2. Start Family live SSE sync engine and wait for SSE_CONNECTED
            syncEngine.start(syncScope)
            assertTrue(
                "Family SSE should connect to live server",
                awaitCondition { stateStore.state.value.connectionMode == SyncConnectionMode.SSE_CONNECTED },
            )

            // 3. Family generates bind code + QR payload
            val codeResp = safeApiCall {
                familyClients.apiService.createBindCode(BindCodeRequest(elderNickname = "张阿姨"))
            } as ApiResult.Success
            val bindCode = QrCodeHelper.extractBindCode(codeResp.data.qrPayload)
            assertNotNull(bindCode)

            // 4. Elder selects ELDER role (enabling LauncherActivity) and binds via scanned code
            val elderUuid = elderRouter.selectElderRole()
            assertTrue("ELDER role MUST enable LauncherActivity", elderLauncher.isLauncherEnabled())

            val bindResp = safeApiCall {
                elderClients.apiService.bindElderDevice(
                    ElderBindRequest(
                        code = bindCode!!,
                        deviceUuid = elderUuid,
                        deviceModel = "Redmi Note 13",
                    ),
                )
            } as ApiResult.Success
            elderSession.elderDeviceToken = bindResp.data.elderDeviceToken
            elderSession.familyId = bindResp.data.familyId
            elderSession.familyName = bindResp.data.familyName
            elderSession.guardPin = bindResp.data.guardPin
            elderSession.emergencyPhone = bindResp.data.emergencyPhone
            assertEquals("13811110001", elderSession.emergencyPhone)

            // 5. Family receives live SSE BIND_SUCCESS within 5s & refreshes device roster
            assertTrue(
                "Family should receive BIND_SUCCESS over live SSE",
                awaitCondition {
                    notifier.bindNicknames.contains("张阿姨") &&
                        stateStore.state.value.devices.any { it.id == elderUuid }
                },
            )

            // 6. Family updates guard PIN -> Elder validates 3-strike 60s lockout & new PIN
            val pinUpdate = safeApiCall {
                familyClients.apiService.updateGuardPin(UpdateGuardPinRequest(guardPin = "7890"))
            } as ApiResult.Success
            assertEquals("7890", pinUpdate.data.guardPin)
            elderSession.guardPin = pinUpdate.data.guardPin

            var nowMs = 10_000L
            val pinManager = ElderGuardPinManager(sessionStore = elderSession, clock = { nowMs })
            assertEquals(PinVerifyResult.WrongPin(2), pinManager.verify("1234"))
            assertEquals(PinVerifyResult.WrongPin(1), pinManager.verify("0000"))
            assertTrue(pinManager.verify("9999") is PinVerifyResult.LockedOut)
            assertTrue(pinManager.verify("7890") is PinVerifyResult.LockedOut)
            nowMs += 61_000L
            assertEquals(PinVerifyResult.Success, pinManager.verify("7890"))

            // 7. Resetting Elder role disables LauncherActivity again
            elderRouter.resetRole()
            assertFalse(elderLauncher.isLauncherEnabled())
        } finally {
            syncEngine.stop()
            syncScope.cancel()
            familyClients.okHttpClient.dispatcher.executorService.shutdown()
            familyClients.okHttpClient.connectionPool.evictAll()
            elderClients.okHttpClient.dispatcher.executorService.shutdown()
            elderClients.okHttpClient.connectionPool.evictAll()
        }
    }

    // ==================== Scenario 2 (Spec §8 用例 2) ====================

    @Test
    fun scenario2_fourPresetScriptsOfflineDeviationAndRedPacketPrivacyCircuitBreaker() =
        runTest(StandardTestDispatcher()) {
            val overlay = E2ERecordingOverlayController()
            val tts = NoOpTtsSpeaker()
            val breaker = PrivacyCircuitBreaker()
            val guard = SensitivePageGuard(circuitBreaker = breaker)
            val launchedApps = mutableListOf<String>()
            val actions = object : GuideSystemActions {
                override fun launchApp(packageName: String): Boolean {
                    launchedApps.add(packageName)
                    return true
                }

                override fun dialEmergencyFamily(): Boolean = true
            }

            // Unreachable API URL proves 100% offline execution of all 4 preset scripts.
            val engine = DefaultGuideEngine(
                scriptRepository = loadAllPresetScripts(),
                overlayController = overlay,
                ttsSpeaker = tts,
                sensitivePageGuard = guard,
                circuitBreaker = breaker,
                textRedactor = TextRedactor(),
                guideFallbackApiService = NetworkClientFactory.createForFixedBaseUrl("http://127.0.0.1:1/"),
                somImageProvider = SomImageProvider { _, _, _ -> null },
                systemActions = actions,
                scope = this,
            )

            // 1. wx_scan offline full completion
            engine.startScript("wx_scan")
            engine.onScreenSnapshot(
                snapshot(nodes = listOf(UiNodeSnapshot(contentDescription = "更多功能按钮", bounds = HighlightRect(950, 90, 1050, 190), isClickable = true))),
            )
            assertEquals(HighlightRect(950, 90, 1050, 190), overlay.currentHighlight)
            engine.onScreenSnapshot(
                snapshot(nodes = listOf(UiNodeSnapshot(text = "扫一扫", bounds = HighlightRect(620, 420, 1020, 560), isClickable = true))),
            )
            engine.onScreenSnapshot(snapshot(cls = "com.tencent.mm.plugin.scanner.ui.BaseScanUI"))
            assertTrue(engine.state.value is GuideState.Completed)

            // 2. wx_video_call & hospital_register offline start + highlight
            engine.startScript("wx_video_call")
            assertTrue(engine.state.value is GuideState.RunningScript)
            engine.startScript("hospital_register")
            assertTrue(engine.state.value is GuideState.RunningScript)

            // 3. Deviation correction (>2s leaving target package -> [带我回去])
            engine.onScreenSnapshot(snapshot(pkg = "com.other.news", timestampMs = 2_000L))
            advanceTimeBy(2_200L)
            runCurrent()
            assertTrue(engine.state.value is GuideState.Deviated)
            assertTrue(overlay.currentNarrationState!!.showReturnToAppButton)
            val beforeReturnCount = launchedApps.count { it == "com.tencent.mm" }
            overlay.lastOnReturnToApp?.invoke()
            assertEquals(beforeReturnCount + 1, launchedApps.count { it == "com.tencent.mm" })

            // 4. wx_red_packet -> bottom 25% narration bar avoidance -> payment password page privacy stop
            engine.startScript("wx_red_packet")
            val bottomPlus = HighlightRect(940, 2180, 1068, 2340)
            engine.onScreenSnapshot(
                snapshot(nodes = listOf(UiNodeSnapshot(contentDescription = "更多功能按钮，已折叠", bounds = bottomPlus, isClickable = true))),
            )
            assertTrue("Bottom 25% target MUST dock narration bar at top", overlay.currentNarrationState!!.dockAtTop)

            engine.onScreenSnapshot(
                snapshot(
                    cls = "com.tencent.mm.plugin.wallet_core.ui.WalletPayUI",
                    nodes = listOf(UiNodeSnapshot(text = "请输入支付密码", bounds = HighlightRect(100, 600, 980, 720))),
                ),
            )
            assertTrue(engine.state.value is GuideState.StoppedForPrivacy)
            assertNull(overlay.currentHighlight)
            assertNull(overlay.currentNarrationState)
            assertTrue(tts.spokenHistory.last().contains("密码"))

            // Leaving payment password page MUST NOT auto-resume
            breaker.release("com.tencent.mm", "com.tencent.mm.ui.LauncherUI")
            val showCountAfterStop = overlay.highlightShowCount
            engine.onScreenSnapshot(
                snapshot(nodes = listOf(UiNodeSnapshot(text = "塞钱进红包", bounds = HighlightRect(180, 1380, 900, 1540), isClickable = true))),
            )
            assertTrue(engine.state.value is GuideState.StoppedForPrivacy)
            assertEquals(showCountAfterStop, overlay.highlightShowCount)
            advanceUntilIdle()
        }

    // ==================== Scenario 3 (Spec §8 用例 3) ====================

    @Test
    fun scenario3_unpresetVoiceIntentToLiveSomFallback8RoundCapAndRedaction(): Unit = runBlocking {
        val pair = registerAndBindPair(
            phone = "13811110003",
            familyName = "用例3家庭",
            elderNickname = "李大爷",
        )
        try {
            // 1. Real VoiceIntentResolver against LIVE server: offline preset vs online FALLBACK
            val resolver = VoiceIntentResolver(pair.elderClients.apiService)
            val offlineRes = resolver.resolve("帮我微信扫一扫")
            assertEquals(VoiceIntentResult.MatchedScript("wx_scan", "帮我微信扫一扫"), offlineRes)

            val fallbackRes = resolver.resolve("帮我把微信字体调大一点")
            assertTrue("Unpreset utterance must route to FALLBACK: $fallbackRes", fallbackRes is VoiceIntentResult.FallbackGoal)
            val taskGoal = (fallbackRes as VoiceIntentResult.FallbackGoal).taskGoal

            // 2. PII Redaction verification on SomNodeSelector
            val redactor = TextRedactor()
            val piiSnap = snapshot(
                cls = "com.tencent.mm.ui.SettingsUI",
                nodes = listOf(
                    UiNodeSnapshot(
                        text = "设置 13812345678 验证码：998877 银行卡6222021234567890",
                        contentDescription = "身份证11010119550101123X",
                        bounds = HighlightRect(80, 300, 960, 440),
                        isClickable = true,
                    ),
                ),
            )
            val somSelection = SomNodeSelector(redactor).select(piiSnap)
            assertEquals(1, somSelection.elements.size)
            val sanitized = somSelection.elements.first()
            assertFalse(sanitized.text.contains("13812345678"))
            assertFalse(sanitized.text.contains("998877"))
            assertFalse(sanitized.text.contains("6222021234567890"))
            assertFalse(sanitized.desc.contains("11010119550101123X"))

            // 3. Live multi-step SoM execution against REAL Node.js `/api/v1/guide/fallback`
            val overlay = E2ERecordingOverlayController()
            val tts = NoOpTtsSpeaker()
            val breaker = PrivacyCircuitBreaker()
            val guard = SensitivePageGuard(circuitBreaker = breaker)
            var lastState: GuideState = GuideState.Idle
            val somScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

            try {
                val coordinator = SomFallbackCoordinator(
                    apiService = pair.elderClients.guideFallbackApiService,
                    sensitivePageGuard = guard,
                    circuitBreaker = breaker,
                    textRedactor = redactor,
                    imageProvider = SomImageProvider { _, _, _ -> "ZmFrZV9saXZlX3NvbV9qcGVn" },
                    overlayController = overlay,
                    ttsSpeaker = tts,
                    scope = somScope,
                    onStateChanged = { lastState = it },
                    onCallFamily = {},
                    onExitRequested = {},
                )

                val step1Rect = HighlightRect(80, 300, 960, 440)
                val step1Outcome = coordinator.runSingleStep(
                    taskGoal = taskGoal,
                    snapshot = snapshot(
                        cls = "com.tencent.mm.ui.SettingsUI",
                        nodes = listOf(
                            UiNodeSnapshot(text = "通用设置", bounds = step1Rect, isClickable = true),
                            UiNodeSnapshot(text = "返回", bounds = HighlightRect(20, 80, 140, 180), isClickable = true),
                        ),
                    ),
                )
                assertTrue("Step 1 live SoM should succeed: $step1Outcome", step1Outcome is SomStepOutcome.Highlighted)
                assertEquals(step1Rect, (step1Outcome as SomStepOutcome.Highlighted).rect)
                assertTrue(step1Outcome.narration.isNotBlank())

                val step2Rect = HighlightRect(80, 480, 960, 620)
                val step2Outcome = coordinator.runSingleStep(
                    taskGoal = taskGoal,
                    snapshot = snapshot(
                        cls = "com.tencent.mm.ui.GeneralSettingsUI",
                        nodes = listOf(
                            UiNodeSnapshot(text = "字体大小", bounds = step2Rect, isClickable = true),
                        ),
                    ),
                )
                assertTrue("Step 2 live SoM should succeed: $step2Outcome", step2Outcome is SomStepOutcome.Highlighted)
                assertEquals(step2Rect, (step2Outcome as SomStepOutcome.Highlighted).rect)
                assertTrue(step2Outcome.narration.isNotBlank())

                // Sensitive page pre-check MUST block SoM before screenshot/network
                var bankScreenshotCalls = 0
                val sensitiveCoordinator = SomFallbackCoordinator(
                    apiService = pair.elderClients.guideFallbackApiService,
                    sensitivePageGuard = guard,
                    circuitBreaker = breaker,
                    textRedactor = redactor,
                    imageProvider = SomImageProvider { _, _, _ ->
                        bankScreenshotCalls++
                        "ZmFrZQ=="
                    },
                    overlayController = overlay,
                    ttsSpeaker = tts,
                    scope = somScope,
                    onStateChanged = { lastState = it },
                    onCallFamily = {},
                    onExitRequested = {},
                )
                sensitiveCoordinator.startSession(
                    taskGoal,
                    snapshot(pkg = "com.icbc", cls = "com.icbc.TransferActivity"),
                )
                assertTrue(lastState is GuideState.StoppedForPrivacy)
                assertEquals(0, bankScreenshotCalls)
            } finally {
                somScope.cancel()
            }
        } finally {
            pair.close()
        }

        // 4. Verify strict 8-round anti-infinite-loop cap using live server
        runTest(StandardTestDispatcher()) {
            val pairCap = registerAndBindPair(
                phone = "13811110033",
                familyName = "用例3防死循环家",
                elderNickname = "赵爷爷",
            )
            try {
                val overlay = E2ERecordingOverlayController()
                val breaker = PrivacyCircuitBreaker()
                var lastState: GuideState = GuideState.Idle
                var callCount = 0

                val coordinator = SomFallbackCoordinator(
                    apiService = pairCap.elderClients.guideFallbackApiService,
                    sensitivePageGuard = SensitivePageGuard(circuitBreaker = breaker),
                    circuitBreaker = breaker,
                    textRedactor = TextRedactor(),
                    imageProvider = SomImageProvider { _, _, _ ->
                        callCount++
                        "ZmFrZV9qcGVn"
                    },
                    overlayController = overlay,
                    ttsSpeaker = NoOpTtsSpeaker(),
                    scope = this,
                    onStateChanged = { lastState = it },
                    onCallFamily = {},
                    onExitRequested = {},
                )

                fun roundScreen(round: Int) = snapshot(
                    cls = "com.tencent.mm.ui.FontStep$round",
                    timestampMs = 1_000L + round * 2_000L,
                    windowHash = 100 + round,
                    nodes = listOf(
                        UiNodeSnapshot(
                            text = "字体选项$round",
                            bounds = HighlightRect(100, 300 + round * 10, 600, 420 + round * 10),
                            isClickable = true,
                        ),
                    ),
                )

                coordinator.startSession("把微信字体调大", roundScreen(1))
                for (round in 1..8) {
                    var waited = 0
                    while (callCount < round && waited < 100) {
                        Thread.sleep(25)
                        runCurrent()
                        waited++
                    }
                    assertEquals(round, callCount)
                    val expectedRect = HighlightRect(100, 300 + round * 10, 600, 420 + round * 10)
                    waited = 0
                    while (overlay.currentHighlight != expectedRect &&
                        lastState !is GuideState.Completed &&
                        waited < 100
                    ) {
                        Thread.sleep(25)
                        runCurrent()
                        waited++
                    }
                    if (round < 8) {
                        assertEquals(expectedRect, overlay.currentHighlight)
                    } else {
                        assertTrue(
                            "Round 8 must either highlight or complete via server DONE guard",
                            overlay.currentHighlight == expectedRect || lastState is GuideState.Completed,
                        )
                    }
                    coordinator.onScreenSnapshot(roundScreen(round + 1))
                    advanceTimeBy(1_250L)
                    runCurrent()
                }
                advanceTimeBy(2_500L)
                runCurrent()
                assertEquals("SoM MUST stop strictly at 8 rounds", 8, callCount)
                assertTrue(lastState is GuideState.Completed)
                assertNull(overlay.currentHighlight)
            } finally {
                pairCap.close()
            }
        }
    }

    // ==================== Scenario 4 (Spec §8 用例 4) ====================

    @Test
    fun scenario4_tripleGuardAdBlockThreeChannelFraudLiveSseAndSha256RuleHotUpdate(): Unit = runBlocking {
        val pair = registerAndBindPair(
            phone = "13811110004",
            familyName = "用例4反诈家",
            elderNickname = "陈奶奶",
        )
        val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fraudScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val stateStore = FamilySyncStateStore()
        val notifier = RecordingFamilyNotifier()
        val syncEngine = FamilySyncEngine(
            sseEventsProvider = { pair.familyClients.sseClient.observeEvents() },
            apiServiceProvider = { pair.familyClients.apiService },
            stateStore = stateStore,
            notifier = notifier,
        )
        val ruleCacheDir = Files.createTempDirectory("elderly-rules-e2e-").toFile()

        try {
            // 1. Start Family live SSE stream
            syncEngine.start(syncScope)
            assertTrue(
                awaitCondition { stateStore.state.value.connectionMode == SyncConnectionMode.SSE_CONNECTED },
            )

            // 2. Triple-Guard AdBlock: High auto-click, Medium highlight-only, Normal WeChat zero misclick
            val overlay = E2ERecordingOverlayController()
            val breaker = PrivacyCircuitBreaker()
            val adEngine = TripleGuardAdBlockEngine(
                overlayController = overlay,
                sensitivePageGuard = SensitivePageGuard(circuitBreaker = breaker),
                circuitBreaker = breaker,
                sessionStore = pair.elderSession,
                accessibilityControllerProvider = { FakeAccessibilityController() },
                scope = fraudScope,
            )

            adEngine.onForegroundAppChanged("com.video.demo", 1_000L)
            val highAdRes = adEngine.processSnapshot(
                snapshot(
                    pkg = "com.video.demo",
                    cls = "com.video.demo.SplashActivity",
                    timestampMs = 1_400L,
                    nodes = listOf(
                        UiNodeSnapshot(text = "跳过 3s", bounds = HighlightRect(880, 120, 1040, 200), isClickable = true, clickAction = { true }),
                    ),
                ),
            )
            assertEquals(AdDispositionAction.AUTO_CLICKED, highAdRes.action)
            assertEquals(1, pair.elderSession.adsBlockedCount)

            // Report ad delta via live heartbeat and verify Family overview reflects it
            val delta = pair.elderSession.consumePendingAdsBlockedDelta()
            val hbRes = safeApiCall { pair.elderClients.apiService.sendHeartbeat(HeartbeatRequest(delta)) }
            assertTrue(hbRes is ApiResult.Success)
            val overview = safeApiCall { pair.familyClients.apiService.getFamilyOverview() } as ApiResult.Success
            assertEquals(1, overview.data.devices.first().adsBlockedCount)

            // Medium confidence isolated '×' -> highlight only, NEVER auto-click
            adEngine.onForegroundAppChanged("com.shop.demo", 1_000L)
            var mediumClicked = false
            val medAdRes = adEngine.processSnapshot(
                snapshot(
                    pkg = "com.shop.demo",
                    cls = "PopupAdDialog",
                    timestampMs = 1_500L,
                    nodes = listOf(
                        UiNodeSnapshot(text = "×", bounds = HighlightRect(920, 320, 1000, 400), isClickable = true, clickAction = { mediumClicked = true; true }),
                    ),
                ),
            )
            assertEquals(AdDispositionAction.HIGHLIGHTED_ONLY, medAdRes.action)
            assertEquals(AdConfidence.MEDIUM_HIGHLIGHT_ONLY, medAdRes.confidence)
            assertFalse(mediumClicked)
            assertEquals(AdBlockPolicy.MEDIUM_HIGHLIGHT_LABEL, overlay.currentHighlightLabel)

            // Normal WeChat dialog >6s -> blocked by Guard 2
            adEngine.onForegroundAppChanged("com.tencent.mm", 1_000L)
            val wechatRes = adEngine.processSnapshot(
                snapshot(
                    pkg = "com.tencent.mm",
                    cls = "android.app.AlertDialog",
                    timestampMs = 10_000L,
                    nodes = listOf(
                        UiNodeSnapshot(text = "确定删除消息吗", bounds = HighlightRect(100, 900, 980, 1100)),
                        UiNodeSnapshot(text = "关闭", bounds = HighlightRect(860, 120, 1020, 200), isClickable = true),
                    ),
                ),
            )
            assertEquals(AdDispositionAction.BLOCKED_BY_WINDOW_GUARD, wechatRes.action)

            // 3. Three-channel Anti-Fraud + Redacted Live Cloud Review + Live SSE NEW_ALERT
            val ruleEngine = LocalFraudRuleEngine()
            val cacheFile = File(ruleCacheDir, "fraud_rules_active.json")
            val ruleRepository = FraudRuleRepository(
                cacheFile = cacheFile,
                bundledAssetReader = { readBundledFraudRulesJson() },
                ruleEngine = ruleEngine,
                apiService = pair.elderClients.apiService,
                sessionStore = pair.elderSession,
            )
            ruleRepository.loadInitialRules()
            assertEquals(1, ruleEngine.currentVersion)

            val tts = NoOpTtsSpeaker()
            val presenter = FraudWarningPresenter(
                overlayControllerProvider = { overlay },
                ttsSpeaker = tts,
                sessionStore = pair.elderSession,
                fallbackNotifier = FraudFallbackNotifier {},
            )
            val detector = DefaultFraudDetector(
                ruleEngine = ruleEngine,
                ruleRepository = ruleRepository,
                textRedactor = TextRedactor(),
                fraudReviewApiService = pair.elderClients.fraudReviewApiService,
                apiService = pair.elderClients.apiService,
                sessionStore = pair.elderSession,
                warningPresenter = presenter,
                backgroundScope = fraudScope,
            )

            // 3a. Call channel blacklist rejection + alert report
            val callHandler = CallFraudHandler(ruleEngine, detector, fraudScope)
            assertTrue(callHandler.shouldRejectCall("0085299998888"))
            callHandler.onIncomingCallEvaluated("0085299998888", rejected = true)

            // 3b. SMS channel medium local score (65) -> PII redacted -> LIVE /api/v1/fraud/review -> SSE NEW_ALERT
            val smsResult = detector.evaluateTextWithSender(
                channel = FraudChannel.SMS,
                sourceApp = "短信",
                rawContent = "公检法通知：您涉嫌洗钱请转入安全账户，回电13899998888，验证码：665544",
                senderPhone = "10690001",
            )
            assertTrue(smsResult.isFraud)
            assertEquals(FraudRiskLevel.HIGH, smsResult.riskLevel)
            assertNotNull(overlay.currentFraudPayload)

            // 3c. Screen channel high local score (>=80) -> instant overlay + async POST /alerts
            val screenResult = detector.evaluateText(
                channel = FraudChannel.SCREEN,
                sourceApp = "com.tencent.mm",
                rawContent = "请立刻下载会议软件开启屏幕共享，公检法要求资金清查到安全账户",
            )
            assertEquals(FraudRiskLevel.HIGH, screenResult.riskLevel)

            // Verify Family receives real-time SSE NEW_ALERTs within 5 seconds AND zero raw PII leaked
            assertTrue(
                "Family must receive SMS/CALL/SCREEN alerts via live SSE",
                awaitCondition {
                    val alerts = stateStore.state.value.alerts
                    alerts.any { it.channel == "SMS" } &&
                        alerts.any { it.channel == "CALL" } &&
                        alerts.any { it.channel == "SCREEN" }
                },
            )
            val smsAlert = stateStore.state.value.alerts.first { it.channel == "SMS" }
            assertFalse("Raw phone MUST NOT reach backend/family", smsAlert.summary.contains("13899998888"))
            assertFalse("Raw OTP MUST NOT reach backend/family", smsAlert.summary.contains("665544"))

            // Acknowledge alert from Family side
            val ackRes = safeApiCall { pair.familyClients.apiService.acknowledgeAlert(smsAlert.id) }
            assertTrue(ackRes is ApiResult.Success)

            // 4. Publish v2 rules to LIVE server -> Elder SHA-256 atomic hot-update -> immediate detection
            val v2PayloadJson = """
                {
                  "blocked_phone_prefixes": ["00", "9521"],
                  "blocked_phones": ["17099998888"],
                  "keyword_rules": [
                    {
                      "id": "kw_hot_v2",
                      "pattern": "神秘量子养老补贴|领取百亿养老金",
                      "score": 85,
                      "category": "虚假量子养老补贴"
                    }
                  ],
                  "url_patterns": ["https?://[^\\s]*\\.xyz(/|$)"]
                }
            """.trimIndent()
            val publishReq = Request.Builder()
                .url("$liveServerBaseUrl/api/v1/rules")
                .header("Authorization", "Bearer ${pair.familySession.familyToken}")
                .post(v2PayloadJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            pair.familyClients.okHttpClient.newCall(publishReq).execute().use { resp ->
                assertTrue("Publish v2 rules failed: HTTP ${resp.code}", resp.isSuccessful)
            }

            val updated = detector.syncRulesIfNeeded(force = true)
            assertTrue("SHA-256 verified hot-update from live Node.js server MUST succeed", updated)
            assertEquals(2, ruleEngine.currentVersion)
            assertTrue(cacheFile.isFile)

            // New v2 keyword now immediately triggers local HIGH block
            val v2Match = detector.evaluateText(
                channel = FraudChannel.SMS,
                sourceApp = "短信",
                rawContent = "点击立即领取神秘量子养老补贴，限时有效",
            )
            assertEquals(FraudRiskLevel.HIGH, v2Match.riskLevel)
            assertEquals("虚假量子养老补贴", v2Match.category)

            // 5. Corrupted v3 rule package rollback (bad SHA-256 must NOT overwrite v2)
            val corruptServer = MockWebServer()
            corruptServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                          "code": 0,
                          "message": "ok",
                          "data": {
                            "has_update": true,
                            "version": 3,
                            "sha256": "0000000000000000000000000000000000000000000000000000000000000000",
                            "rules": {
                              "version": 3,
                              "updated_at": "2026-12-29T00:00:00.000Z",
                              "blocked_phone_prefixes": [],
                              "blocked_phones": [],
                              "keyword_rules": [],
                              "url_patterns": []
                            }
                          }
                        }
                        """.trimIndent(),
                    ),
            )
            corruptServer.start()
            try {
                val corruptRepo = FraudRuleRepository(
                    cacheFile = cacheFile,
                    bundledAssetReader = { readBundledFraudRulesJson() },
                    ruleEngine = ruleEngine,
                    apiService = NetworkClientFactory.createForFixedBaseUrl(corruptServer.url("/").toString()),
                    sessionStore = pair.elderSession,
                )
                assertFalse("Tampered SHA-256 v3 package MUST be rejected", corruptRepo.syncLatestRules(force = true))
                assertEquals("Active rules MUST stay rolled back to v2", 2, ruleEngine.currentVersion)
                // Reloading from disk cache still yields intact v2
                val reloaded = corruptRepo.loadInitialRules()
                assertEquals(2, reloaded.version)
            } finally {
                corruptServer.shutdown()
            }
        } finally {
            syncEngine.stop()
            syncScope.cancel()
            fraudScope.cancel()
            ruleCacheDir.deleteRecursively()
            pair.close()
        }
    }

    // ==================== Scenario 5 (Spec §8 用例 5) ====================

    @Test
    fun scenario5_utilityBillLifecycleLiveSsePaidTtsAndConflict40901(): Unit = runBlocking {
        val pair = registerAndBindPair(
            phone = "13811110005",
            familyName = "用例5缴费家",
            elderNickname = "周奶奶",
        )
        val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val stateStore = FamilySyncStateStore()
        val notifier = RecordingFamilyNotifier()
        val syncEngine = FamilySyncEngine(
            sseEventsProvider = { pair.familyClients.sseClient.observeEvents() },
            apiServiceProvider = { pair.familyClients.apiService },
            stateStore = stateStore,
            notifier = notifier,
        )

        try {
            syncEngine.start(syncScope)
            assertTrue(
                awaitCondition { stateStore.state.value.connectionMode == SyncConnectionMode.SSE_CONNECTED },
            )

            // 1. Exact integer-cent amount validation (zero float rounding drift)
            val cents = BillAmountParser.parseYuanToCents("158.50")
            assertEquals(15850, cents)
            assertNull(BillAmountParser.parseYuanToCents("0"))
            assertNull(BillAmountParser.parseYuanToCents("-10"))
            assertNull(BillAmountParser.parseYuanToCents("10000.00"))

            // 2. Elder creates electricity bill on LIVE server
            val createRes = safeApiCall {
                pair.elderClients.apiService.createBill(
                    CreateBillRequest(
                        billType = "ELECTRICITY",
                        accountNo = "E90012345",
                        amountCents = cents!!,
                        elderNote = "本月电费单",
                    ),
                )
            } as ApiResult.Success
            val bill = createRes.data.bill
            assertEquals("PENDING", bill.status)

            // 3. Family receives live SSE NEW_BILL within 5 seconds
            assertTrue(
                "Family must receive NEW_BILL over live SSE",
                awaitCondition {
                    notifier.bills.any { it.id == bill.id } &&
                        stateStore.state.value.bills.any { it.id == bill.id && it.status == "PENDING" }
                },
            )

            // 4. Elder seeds PaidBillTransitionTracker with initial PENDING list
            val paidTracker = PaidBillTransitionTracker()
            val tts = NoOpTtsSpeaker()
            val initialElderBills = (safeApiCall { pair.elderClients.apiService.listBills() } as ApiResult.Success).data.items
            assertEquals(emptyList<String>(), paidTracker.recordAndFindNewPaidAnnouncements(initialElderBills))

            // 5. Family marks bill PAID
            val payRes = safeApiCall {
                pair.familyClients.apiService.updateBillStatus(
                    billId = bill.id,
                    body = UpdateBillStatusRequest(status = "PAID", familyNote = "女儿已代缴"),
                )
            } as ApiResult.Success
            assertEquals("PAID", payRes.data.bill.status)

            // 6. Elder syncs bills -> triggers exact TTS announcement ONCE
            val updatedElderBills = (safeApiCall { pair.elderClients.apiService.listBills() } as ApiResult.Success).data.items
            val announcements = paidTracker.recordAndFindNewPaidAnnouncements(updatedElderBills)
            assertEquals(listOf("您的电费儿女已经帮您缴好啦"), announcements)
            announcements.forEach { tts.speak(it, interrupt = false) }
            assertEquals(1, tts.spokenHistory.size)

            // Re-polling does NOT repeat TTS announcement
            assertEquals(emptyList<String>(), paidTracker.recordAndFindNewPaidAnnouncements(updatedElderBills))

            // 7. Re-marking PAID bill strictly returns 40901 conflict
            val repeatRes = safeApiCall {
                pair.familyClients.apiService.updateBillStatus(
                    billId = bill.id,
                    body = UpdateBillStatusRequest(status = "PAID"),
                )
            }
            assertTrue("Duplicate PAID transition must fail with ApiError: $repeatRes", repeatRes is ApiResult.ApiError)
            assertEquals(40901, (repeatRes as ApiResult.ApiError).code)
        } finally {
            syncEngine.stop()
            syncScope.cancel()
            pair.close()
        }
    }

    // ==================== Scenario 6 (Fault Injection / Spec §6.2) ====================

    @Test
    fun scenario6_faultInjectionOfflineFallbackAi50201AndSseToPollingRecovery(): Unit = runBlocking {
        val pair = registerAndBindPair(
            phone = "13811110006",
            familyName = "用例6故障注入家",
            elderNickname = "孙爷爷",
        )
        val faultScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cacheDir = Files.createTempDirectory("elderly-fault-rules-").toFile()

        try {
            // ---- 6.1 Total Network Outage -> Local Fraud Block + Offline Queue -> Reconnect Flush ----
            pair.elderSession.serverBaseUrl = "http://127.0.0.1:1"
            val ruleEngine = LocalFraudRuleEngine()
            val ruleRepo = FraudRuleRepository(
                cacheFile = File(cacheDir, "rules.json"),
                bundledAssetReader = { readBundledFraudRulesJson() },
                ruleEngine = ruleEngine,
                apiService = pair.elderClients.apiService,
                sessionStore = pair.elderSession,
            )
            ruleRepo.loadInitialRules()

            val overlay = E2ERecordingOverlayController()
            val tts = NoOpTtsSpeaker()
            val detector = DefaultFraudDetector(
                ruleEngine = ruleEngine,
                ruleRepository = ruleRepo,
                textRedactor = TextRedactor(),
                fraudReviewApiService = pair.elderClients.fraudReviewApiService,
                apiService = pair.elderClients.apiService,
                sessionStore = pair.elderSession,
                warningPresenter = FraudWarningPresenter(
                    overlayControllerProvider = { overlay },
                    ttsSpeaker = tts,
                    sessionStore = pair.elderSession,
                    fallbackNotifier = FraudFallbackNotifier {},
                ),
                backgroundScope = faultScope,
                cloudReviewTimeoutMs = 800L,
            )

            // Medium score (65) while totally offline -> degrades to MEDIUM warning + queues offline alert
            val offlineMed = detector.evaluateText(
                channel = FraudChannel.SMS,
                sourceApp = "短信",
                rawContent = "公检法要求您把资金转到安全账户",
            )
            assertEquals(FraudRiskLevel.MEDIUM, offlineMed.riskLevel)
            assertTrue(pair.elderSession.getOfflineAlertQueue().size >= 1)

            // High score (>=80) while totally offline -> instant HIGH warning + queues offline alert
            val offlineHigh = detector.evaluateText(
                channel = FraudChannel.SCREEN,
                sourceApp = "微信",
                rawContent = "公检法通缉令请开启屏幕共享并转账到安全账户",
            )
            assertEquals(FraudRiskLevel.HIGH, offlineHigh.riskLevel)
            assertTrue(
                "Offline high-risk alert must enqueue when network is down",
                awaitCondition { pair.elderSession.getOfflineAlertQueue().size >= 2 },
            )

            // Network recovers -> flushOfflineAlerts uploads queued alerts to LIVE server and drains queue
            pair.elderSession.serverBaseUrl = liveServerBaseUrl
            val flushed = detector.flushOfflineAlerts()
            assertTrue("Expected >=2 flushed offline alerts, got $flushed", flushed >= 2)
            assertTrue(pair.elderSession.getOfflineAlertQueue().isEmpty())

            // ---- 6.2 AI Upstream 50201 / Timeout Degradation ----
            val aiFaultServer = MockWebServer()
            // 1) Fraud review returns 50201
            aiFaultServer.enqueue(
                MockResponse()
                    .setResponseCode(502)
                    .setBody("""{"code":50201,"message":"上游 AI 服务异常","data":null}"""),
            )
            // 2) Guide fallback returns 50201
            aiFaultServer.enqueue(
                MockResponse()
                    .setResponseCode(502)
                    .setBody("""{"code":50201,"message":"视觉模型服务超时","data":null}"""),
            )
            // 3) Guide fallback stalls past hard timeout
            aiFaultServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBodyDelay(500, TimeUnit.MILLISECONDS)
                    .setBody("""{"code":0,"message":"ok","data":{"action":"DONE","narration":"完成"}}"""),
            )
            aiFaultServer.start()

            try {
                val faultApi = NetworkClientFactory.createForFixedBaseUrl(aiFaultServer.url("/").toString())
                val aiFaultDetector = DefaultFraudDetector(
                    ruleEngine = ruleEngine,
                    ruleRepository = ruleRepo,
                    textRedactor = TextRedactor(),
                    fraudReviewApiService = faultApi,
                    apiService = pair.elderClients.apiService,
                    sessionStore = pair.elderSession,
                    warningPresenter = FraudWarningPresenter(
                        overlayControllerProvider = { overlay },
                        ttsSpeaker = tts,
                        sessionStore = pair.elderSession,
                        fallbackNotifier = FraudFallbackNotifier {},
                    ),
                    backgroundScope = faultScope,
                )
                val degradedFraud = aiFaultDetector.evaluateText(
                    channel = FraudChannel.SMS,
                    sourceApp = "短信",
                    rawContent = "您的微信百万保障即将自动扣费请联系客服退款",
                )
                assertEquals(FraudRiskLevel.MEDIUM, degradedFraud.riskLevel)

                val breaker = PrivacyCircuitBreaker()
                val somCoordinator = SomFallbackCoordinator(
                    apiService = faultApi,
                    sensitivePageGuard = SensitivePageGuard(circuitBreaker = breaker),
                    circuitBreaker = breaker,
                    textRedactor = TextRedactor(),
                    imageProvider = SomImageProvider { _, _, _ -> "ZmFrZQ==" },
                    overlayController = overlay,
                    ttsSpeaker = tts,
                    scope = faultScope,
                    onStateChanged = {},
                    onCallFamily = {},
                    onExitRequested = {},
                    apiTimeoutMs = 150L,
                )
                val testScreen = snapshot(
                    nodes = listOf(UiNodeSnapshot(text = "设置", bounds = HighlightRect(80, 300, 400, 420), isClickable = true)),
                )
                val res502 = somCoordinator.runSingleStep("调整字体", testScreen)
                assertTrue("50201 must degrade cleanly to Failed: $res502", res502 is SomStepOutcome.Failed)

                val resTimeout = somCoordinator.runSingleStep("调整字体", testScreen)
                assertTrue("Upstream timeout must degrade cleanly to Failed: $resTimeout", resTimeout is SomStepOutcome.Failed)
                assertTrue((resTimeout as SomStepOutcome.Failed).narration.contains("网络有点慢"))
            } finally {
                aiFaultServer.shutdown()
            }

            // ---- 6.3 SSE Disconnect -> Automatic Short-Polling Catch-Up Against LIVE Server ----
            val sseChannel = MutableSharedFlow<FamilySseEvent>(replay = 0, extraBufferCapacity = 8)
            val fallbackStateStore = FamilySyncStateStore()
            val fallbackNotifier = RecordingFamilyNotifier()
            val fallbackEngine = FamilySyncEngine(
                sseEventsProvider = { sseChannel as Flow<FamilySseEvent> },
                apiServiceProvider = { pair.familyClients.apiService },
                stateStore = fallbackStateStore,
                notifier = fallbackNotifier,
                pollIntervalMs = 200L, // Accelerated in test; production default is 5000ms
                initialBackoffMs = 5_000L,
            )

            // Verify production default poll interval matches spec §6.2 (5 seconds)
            assertEquals(5_000L, FamilySyncEngine.DEFAULT_POLL_INTERVAL_MS)

            val pollScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                fallbackEngine.start(pollScope)
                delay(150)
                sseChannel.emit(FamilySseEvent.Connected)
                assertTrue(
                    awaitCondition { fallbackStateStore.state.value.connectionMode == SyncConnectionMode.SSE_CONNECTED },
                )

                // Inject SSE disconnect -> engine switches immediately to POLLING_FALLBACK
                sseChannel.emit(FamilySseEvent.Disconnected(RuntimeException("simulated network drop")))
                assertTrue(
                    awaitCondition { fallbackStateStore.state.value.connectionMode == SyncConnectionMode.POLLING_FALLBACK },
                )

                // While SSE is disconnected, Elder sends a NEW high-risk alert & NEW bill to LIVE server
                val missedAlertOk = detector.reportAlertOrEnqueue(
                    channel = FraudChannel.CALL,
                    sourceApp = "来电",
                    riskLevel = FraudRiskLevel.HIGH,
                    category = "断线期间来电预警",
                    rawSummary = "SSE 断线窗口产生的测试高危预警",
                )
                assertTrue(missedAlertOk)

                val missedBillRes = safeApiCall {
                    pair.elderClients.apiService.createBill(
                        CreateBillRequest(
                            billType = "GAS",
                            accountNo = "G777888",
                            amountCents = 8800,
                            elderNote = "SSE断线窗口燃气费",
                        ),
                    )
                } as ApiResult.Success

                // Short-polling fallback catches up both missed items from LIVE `/api/v1/family/sync`
                assertTrue(
                    "Polling fallback MUST catch up both missed alert and missed bill",
                    awaitCondition(timeoutMs = 5_000L) {
                        fallbackNotifier.alerts.any { it.category == "断线期间来电预警" } &&
                            fallbackNotifier.bills.any { it.id == missedBillRes.data.bill.id }
                    },
                )
            } finally {
                fallbackEngine.stop()
                pollScope.cancel()
            }
        } finally {
            faultScope.cancel()
            cacheDir.deleteRecursively()
            pair.close()
        }
    }
}
