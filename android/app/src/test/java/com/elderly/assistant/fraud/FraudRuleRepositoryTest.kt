package com.elderly.assistant.fraud

import com.elderly.assistant.core.network.FraudKeywordRuleDto
import com.elderly.assistant.core.network.FraudRulesPayloadDto
import com.elderly.assistant.core.network.NetworkClientFactory
import com.elderly.assistant.core.storage.InMemorySessionStore
import com.elderly.assistant.core.storage.UserRole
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

class FraudRuleRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var sessionStore: InMemorySessionStore
    private lateinit var ruleEngine: LocalFraudRuleEngine
    private lateinit var cacheFile: File
    private var fakeClockMs: Long = 1_765_000_000_000L

    private val v1Rules = FraudRulesPayloadDto(
        version = 1,
        updatedAt = "2026-12-01T00:00:00.000Z",
        blockedPhonePrefixes = listOf("00", "+00", "9521"),
        blockedPhones = listOf("17000000000"),
        keywordRules = listOf(
            FraudKeywordRuleDto(
                id = "kw_police",
                pattern = "公检法|安全账户",
                score = 65,
                category = "冒充公检法",
            ),
        ),
        urlPatterns = listOf("""https?://[^\s]*\.xyz(/|$)"""),
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        sessionStore = InMemorySessionStore(
            defaultServerUrl = server.url("/").toString().removeSuffix("/"),
        ).apply {
            role = UserRole.ELDER
            elderDeviceToken = "elder_token_test"
        }
        ruleEngine = LocalFraudRuleEngine()
        cacheFile = File(tempFolder.root, "fraud_rules/fraud_rules_active.json")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun createRepository(assetJson: String? = FraudRuleRepository.serializeCanonical(v1Rules)): FraudRuleRepository {
        val clients = NetworkClientFactory.create(sessionStore = sessionStore, enableHttpLogging = false)
        return FraudRuleRepository(
            cacheFile = cacheFile,
            bundledAssetReader = { assetJson },
            ruleEngine = ruleEngine,
            apiService = clients.apiService,
            sessionStore = sessionStore,
            clock = { fakeClockMs },
        )
    }

    @Test
    fun `loads bundled asset when cache does not exist and prefers valid cache when present`() {
        val repo = createRepository()
        val initial = repo.loadInitialRules()
        assertEquals(1, initial.version)
        assertEquals(FraudRuleSource.BUNDLED_ASSET, repo.ruleStatus.value.source)
        assertEquals(1, sessionStore.currentRuleVersion)

        // Write a valid v3 cache file and confirm cache takes priority over asset.
        val v3 = v1Rules.copy(version = 3)
        cacheFile.parentFile?.mkdirs()
        cacheFile.writeText(FraudRuleRepository.serializeCanonical(v3), Charsets.UTF_8)

        val loadedFromCache = repo.loadInitialRules()
        assertEquals(3, loadedFromCache.version)
        assertEquals(FraudRuleSource.LOCAL_CACHE, repo.ruleStatus.value.source)
        assertEquals(3, sessionStore.currentRuleVersion)

        // Corrupt cache file -> falls back cleanly to bundled asset.
        cacheFile.writeText("{ broken json !!!", Charsets.UTF_8)
        val fallbackAsset = repo.loadInitialRules()
        assertEquals(1, fallbackAsset.version)
        assertEquals(FraudRuleSource.BUNDLED_ASSET, repo.ruleStatus.value.source)
    }

    @Test
    fun `hot updates atomically when sha256 matches and activates new rule immediately`() = runTest {
        val repo = createRepository()
        repo.loadInitialRules()
        assertEquals(LocalTriageAction.IGNORE, ruleEngine.evaluateText("新骗局口令银发返现").action)

        val v2Rules = FraudRulesPayloadDto(
            version = 2,
            updatedAt = "2026-12-06T08:00:00.000Z",
            blockedPhonePrefixes = listOf("00", "+00", "9521"),
            blockedPhones = listOf("17000000000", "17199998888"),
            keywordRules = listOf(
                FraudKeywordRuleDto(
                    id = "kw_new_v2",
                    pattern = "银发返现|内部养老补贴",
                    score = 85,
                    category = "新型养老返现诈骗",
                ),
            ),
            urlPatterns = listOf("""https?://[^\s]*\.top(/|$)"""),
        )
        val v2Json = FraudRuleRepository.serializeCanonical(v2Rules)
        val v2Sha = FraudRuleRepository.computeSha256Hex(v2Json)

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
                        "has_update": true,
                        "version": 2,
                        "sha256": "$v2Sha",
                        "rules": $v2Json
                      },
                      "request_id": "req_rules_v2"
                    }
                    """.trimIndent(),
                ),
        )

        val updated = repo.syncLatestRules(force = true)
        assertTrue(updated)

        val recorded = server.takeRequest()
        assertEquals("/api/v1/rules/latest?version=1", recorded.path)
        assertEquals("Bearer elder_token_test", recorded.getHeader("Authorization"))

        assertEquals(2, ruleEngine.currentVersion)
        assertEquals(2, sessionStore.currentRuleVersion)
        assertEquals(FraudRuleSource.REMOTE_HOT_UPDATE, repo.ruleStatus.value.source)
        assertTrue(cacheFile.exists())
        assertEquals(v2Json, cacheFile.readText(Charsets.UTF_8))

        // Ensure no temporary files left behind after atomic move.
        val leftoverTemps = cacheFile.parentFile?.listFiles()?.filter { it.name.contains(".tmp.") }.orEmpty()
        assertTrue("Expected zero temp files after atomic rename", leftoverTemps.isEmpty())

        // New rule is immediately active in memory!
        val match = ruleEngine.evaluateText("新骗局口令银发返现")
        assertEquals(LocalTriageAction.LOCAL_HIGH_BLOCK, match.action)
        assertEquals(listOf("kw_new_v2"), match.matchedRuleIds)
    }

    @Test
    fun `rejects update and preserves old rules when sha256 verification fails`() = runTest {
        val repo = createRepository()
        repo.loadInitialRules()

        val v2Rules = v1Rules.copy(
            version = 2,
            keywordRules = listOf(
                FraudKeywordRuleDto(
                    id = "kw_tampered",
                    pattern = "篡改规则",
                    score = 90,
                    category = "篡改",
                ),
            ),
        )
        val v2Json = FraudRuleRepository.serializeCanonical(v2Rules)
        val badSha = "0".repeat(64)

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
                        "has_update": true,
                        "version": 2,
                        "sha256": "$badSha",
                        "rules": $v2Json
                      }
                    }
                    """.trimIndent(),
                ),
        )

        val updated = repo.syncLatestRules(force = true)
        assertFalse(updated)
        assertEquals(1, ruleEngine.currentVersion)
        assertEquals(1, sessionStore.currentRuleVersion)
        assertFalse("Cache file must not be created on sha256 failure", cacheFile.exists())
        // Old v1 rule still works cleanly.
        assertEquals(LocalTriageAction.CLOUD_REVIEW, ruleEngine.evaluateText("安全账户转账").action)
        assertEquals(LocalTriageAction.IGNORE, ruleEngine.evaluateText("篡改规则").action)
    }

    @Test
    fun `rejects update with malformed regex even when sha256 matches and preserves old rules`() = runTest {
        val repo = createRepository()
        repo.loadInitialRules()

        val invalidRegexRules = v1Rules.copy(
            version = 2,
            keywordRules = listOf(
                FraudKeywordRuleDto(
                    id = "kw_broken",
                    pattern = "[unclosed_regex(",
                    score = 80,
                    category = "错误正则",
                ),
            ),
        )
        val json = FraudRuleRepository.serializeCanonical(invalidRegexRules)
        val sha = FraudRuleRepository.computeSha256Hex(json)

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
                        "has_update": true,
                        "version": 2,
                        "sha256": "$sha",
                        "rules": $json
                      }
                    }
                    """.trimIndent(),
                ),
        )

        val updated = repo.syncLatestRules(force = true)
        assertFalse(updated)
        assertEquals(1, ruleEngine.currentVersion)
        assertFalse(cacheFile.exists())
    }

    @Test
    fun `canonical json sha256 matches backend Node JSON stringify digest byte-for-byte`() {
        val backendSeedV1 = FraudRulesPayloadDto(
            version = 1,
            updatedAt = "2026-12-01T00:00:00.000Z",
            blockedPhonePrefixes = listOf("00", "+00", "9521", "170", "171"),
            blockedPhones = listOf("17000000000", "0085299998888"),
            keywordRules = listOf(
                FraudKeywordRuleDto(
                    id = "kw_police",
                    pattern = "公检法|通缉令|安全账户|涉嫌洗钱|资金清查|逮捕令",
                    score = 65,
                    category = "冒充公检法",
                ),
                FraudKeywordRuleDto(
                    id = "kw_screen_share",
                    pattern = "屏幕共享|下载会议软件|远程协助转账|开启共享屏幕|云视讯|银联会议",
                    score = 60,
                    category = "诱导屏幕共享",
                ),
                FraudKeywordRuleDto(
                    id = "kw_prize_fee",
                    pattern = "中奖|领红包|先交手续费|保证金|解冻费|刷单返利",
                    score = 50,
                    category = "中奖/刷单诈骗",
                ),
                FraudKeywordRuleDto(
                    id = "kw_kefu_cancel",
                    pattern = "百万保障|自动扣费|关闭免密|取消续费|客服退款",
                    score = 55,
                    category = "冒充客服关闭扣费",
                ),
                FraudKeywordRuleDto(
                    id = "kw_invest",
                    pattern = "高额回报|稳赚不赔|内部消息|养老投资|原始股|大师带单",
                    score = 50,
                    category = "虚假养老投资",
                ),
                FraudKeywordRuleDto(
                    id = "kw_relative_emergency",
                    pattern = "出车祸|急需用钱|手术费|换了新手机号|别告诉家里人",
                    score = 45,
                    category = "冒充亲友借钱",
                ),
                FraudKeywordRuleDto(
                    id = "kw_otp_steal",
                    pattern = "把验证码发我|告诉我验证码|提供银行卡密码|转账到指定账户",
                    score = 60,
                    category = "窃取验证码与转账",
                ),
            ),
            urlPatterns = listOf(
                """https?://[^\s]*\.(xyz|top|cc|vip|buzz|icu)(/|$)""",
                """https?://\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?/""",
            ),
        )

        val actualSha = FraudRuleRepository.computeRulesSha256(backendSeedV1)
        assertEquals("dc073bdbba75ab3b8ecac066260c34154a2165a7300de4346d5d9c89fe5fb848", actualSha)
    }

    @Test
    fun `respects 6-hour refresh interval unless forced`() = runTest {
        val repo = createRepository()
        repo.loadInitialRules()

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":0,"message":"ok","data":{"has_update":false,"version":1}}"""),
        )

        assertFalse(repo.syncLatestRules(force = false))
        assertEquals(1, server.requestCount)

        // 1 hour later with force=false -> skipped (no network request).
        fakeClockMs += 60L * 60L * 1_000L
        assertFalse(repo.syncLatestRules(force = false))
        assertEquals(1, server.requestCount)

        // 6 hours later -> performs next sync.
        fakeClockMs += FraudRuleRepository.REFRESH_INTERVAL_MS
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":0,"message":"ok","data":{"has_update":false,"version":1}}"""),
        )
        assertFalse(repo.syncLatestRules(force = false))
        assertEquals(2, server.requestCount)
    }
}
