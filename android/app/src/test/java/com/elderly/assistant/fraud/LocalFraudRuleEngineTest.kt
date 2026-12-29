package com.elderly.assistant.fraud

import com.elderly.assistant.core.network.FraudKeywordRuleDto
import com.elderly.assistant.core.network.FraudRulesPayloadDto
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalFraudRuleEngineTest {

    private fun loadBundledRulesAsset(): FraudRulesPayloadDto {
        val candidates = listOf(
            File("src/main/assets/rules/default_fraud_rules.json"),
            File("app/src/main/assets/rules/default_fraud_rules.json"),
            File("android/app/src/main/assets/rules/default_fraud_rules.json"),
        )
        val assetFile = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate default_fraud_rules.json from ${File(".").absolutePath}")
        val raw = assetFile.readText(Charsets.UTF_8)
        val parsed = FraudRuleRepository.canonicalJsonCodec.decodeFromString(
            FraudRulesPayloadDto.serializer(),
            raw,
        )
        assertTrue("Bundled default_fraud_rules.json must pass schema validation", FraudRuleRepository.isValidSchema(parsed))
        return parsed
    }

    @Test
    fun `bundled default_fraud_rules json matches spec schema and contains key rules`() {
        val rules = loadBundledRulesAsset()
        assertEquals(1, rules.version)
        assertTrue(rules.blockedPhonePrefixes.containsAll(listOf("00", "+00", "9521")))
        assertTrue(rules.blockedPhones.contains("17000000000"))
        assertTrue(rules.keywordRules.size >= 5)
        assertTrue(rules.urlPatterns.isNotEmpty())
    }

    @Test
    fun `scores benign messages below 40 as IGNORE`() = runTest {
        val engine = LocalFraudRuleEngine(loadBundledRulesAsset())

        val samples = listOf(
            "妈，明天中午我带排骨和水果回来吃饭",
            "社区通知：周六上午九点在广场免费量血压",
            "快递已放到小区菜鸟驿站3号货架，请凭取件码领取",
        )

        for (text in samples) {
            val result = engine.evaluateText(text)
            assertTrue("Expected score < 40 for benign text: $text, got ${result.score}", result.score < 40)
            assertEquals(LocalTriageAction.IGNORE, result.action)
            assertNull(result.primaryCategory)
            assertTrue(result.matchedRuleIds.isEmpty())
        }
    }

    @Test
    fun `scores single medium-high risk pattern in 40 to 79 range as CLOUD_REVIEW`() = runTest {
        val engine = LocalFraudRuleEngine(loadBundledRulesAsset())

        val police = engine.evaluateText("这里是公安部门通知，您的银行卡涉嫌洗钱请配合核查")
        assertTrue(police.score in 40..79)
        assertEquals(LocalTriageAction.CLOUD_REVIEW, police.action)
        assertTrue("kw_police" in police.matchedRuleIds)
        assertEquals("冒充公检法", police.primaryCategory)

        val screenShare = engine.evaluateText("请立即下载会议软件并开启屏幕共享")
        assertTrue(screenShare.score in 40..79)
        assertEquals(LocalTriageAction.CLOUD_REVIEW, screenShare.action)
        assertTrue("kw_screen_share" in screenShare.matchedRuleIds)

        val suspiciousUrl = engine.evaluateText("点击查看补贴详情 http://claim-gift.xyz/check")
        assertTrue(suspiciousUrl.score in 40..79)
        assertEquals(LocalTriageAction.CLOUD_REVIEW, suspiciousUrl.action)
        assertTrue(suspiciousUrl.matchedRuleIds.any { it.startsWith("url_pattern_") })
    }

    @Test
    fun `scores combined high risk signals at 80 or above as LOCAL_HIGH_BLOCK within 100ms`() = runTest {
        val engine = LocalFraudRuleEngine(loadBundledRulesAsset())

        val combined = engine.evaluateText(
            "公检法通知您涉嫌洗钱，请立即开启屏幕共享并把资金转入安全账户，链接 http://safe-check.xyz/pay",
        )
        assertTrue("Expected score >= 80, got ${combined.score}", combined.score >= 80)
        assertEquals(LocalTriageAction.LOCAL_HIGH_BLOCK, combined.action)
        assertTrue("kw_police" in combined.matchedRuleIds)
        assertTrue("kw_screen_share" in combined.matchedRuleIds)
        assertTrue("Evaluation must finish under 100ms, took ${combined.durationMs}ms", combined.durationMs < 100L)
    }

    @Test
    fun `evaluates blacklist phones for reject and abnormal prefixes for warning without reject`() {
        val engine = LocalFraudRuleEngine(loadBundledRulesAsset())

        val blacklisted = engine.evaluatePhone("17000000000")
        assertEquals(PhoneMatchType.BLACKLIST, blacklisted.matchType)
        assertTrue(blacklisted.shouldRejectCall)

        val blacklistedWithCnCode = engine.evaluatePhone("+86 170-0000-0000")
        assertEquals(PhoneMatchType.BLACKLIST, blacklistedWithCnCode.matchType)
        assertTrue(blacklistedWithCnCode.shouldRejectCall)

        val prefix00 = engine.evaluatePhone("0085212345678")
        assertEquals(PhoneMatchType.HIGH_RISK_PREFIX, prefix00.matchType)
        assertFalse(prefix00.shouldRejectCall)
        assertTrue(prefix00.shouldWarn)

        val prefixPlus00 = engine.evaluatePhone("+0085212345678")
        assertEquals(PhoneMatchType.HIGH_RISK_PREFIX, prefixPlus00.matchType)
        assertFalse(prefixPlus00.shouldRejectCall)
        assertEquals("+00", prefixPlus00.matchedPrefix)

        val prefix9521 = engine.evaluatePhone("95218888")
        assertEquals(PhoneMatchType.HIGH_RISK_PREFIX, prefix9521.matchType)
        assertFalse(prefix9521.shouldRejectCall)
        assertEquals("9521", prefix9521.matchedPrefix)

        val normal = engine.evaluatePhone("13812345678")
        assertEquals(PhoneMatchType.SAFE, normal.matchType)
        assertFalse(normal.shouldRejectCall)
        assertFalse(normal.shouldWarn)
    }

    @Test
    fun `hot reloads updated rules atomically`() = runTest {
        val engine = LocalFraudRuleEngine(loadBundledRulesAsset())
        assertEquals(LocalTriageAction.IGNORE, engine.evaluateText("量子保健仪限时补贴").action)

        val v2 = FraudRulesPayloadDto(
            version = 2,
            updatedAt = "2026-12-06T00:00:00Z",
            blockedPhonePrefixes = listOf("00", "+00", "9521"),
            blockedPhones = listOf("17000000000"),
            keywordRules = listOf(
                FraudKeywordRuleDto(
                    id = "kw_quantum",
                    pattern = "量子保健仪|神秘补贴",
                    score = 85,
                    category = "新型保健品诈骗",
                ),
            ),
            urlPatterns = emptyList(),
        )
        engine.updateRules(v2)

        assertEquals(2, engine.currentVersion)
        val after = engine.evaluateText("量子保健仪限时补贴")
        assertEquals(LocalTriageAction.LOCAL_HIGH_BLOCK, after.action)
        assertEquals(85, after.score)
        assertEquals(listOf("kw_quantum"), after.matchedRuleIds)
    }
}
