package com.elderly.assistant.fraud

import com.elderly.assistant.core.network.FraudKeywordRuleDto
import com.elderly.assistant.core.network.FraudRulesPayloadDto
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

enum class LocalTriageAction {
    IGNORE,
    CLOUD_REVIEW,
    LOCAL_HIGH_BLOCK,
}

enum class PhoneMatchType {
    SAFE,
    HIGH_RISK_PREFIX,
    BLACKLIST,
}

data class PhoneRuleMatchResult(
    val matchType: PhoneMatchType,
    val score: Int,
    val matchedRuleId: String? = null,
    val matchedPrefix: String? = null,
    val category: String? = null,
) {
    val shouldRejectCall: Boolean
        get() = matchType == PhoneMatchType.BLACKLIST

    val shouldWarn: Boolean
        get() = matchType != PhoneMatchType.SAFE
}

data class LocalRuleMatchResult(
    val score: Int,
    val action: LocalTriageAction,
    val matchedRuleIds: List<String>,
    val primaryCategory: String?,
    val ruleVersion: Int,
    val durationMs: Long,
)

/**
 * Local offline fraud scoring engine (Tickets 015 & 020, spec §3.5.2 & §6.1).
 *
 * - Evaluates text on [Dispatchers.Default] (<100ms, zero main-thread jank).
 * - Supports lock-free hot-reloading of compiled rules via [AtomicReference].
 * - Thresholds:
 *   - `< 40`: safe, ignore
 *   - `40..79`: redact PII and send to cloud LLM review
 *   - `>= 80`: immediate local high-risk block + async alert report
 */
class LocalFraudRuleEngine(
    initialRules: FraudRulesPayloadDto = DEFAULT_EMBEDDED_RULES,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private data class CompiledKeywordRule(
        val id: String,
        val regex: Regex,
        val score: Int,
        val category: String,
    )

    private data class CompiledUrlRule(
        val id: String,
        val regex: Regex,
    )

    private data class CompiledRules(
        val payload: FraudRulesPayloadDto,
        val normalizedBlockedPhones: Set<String>,
        val normalizedBlockedPrefixes: List<String>,
        val keywordRules: List<CompiledKeywordRule>,
        val urlRules: List<CompiledUrlRule>,
    )

    private val compiledRef = AtomicReference(compileRules(initialRules))

    val currentVersion: Int
        get() = compiledRef.get().payload.version

    val currentRules: FraudRulesPayloadDto
        get() = compiledRef.get().payload

    /**
     * Atomically hot-reloads in-memory rules without blocking ongoing evaluations.
     */
    fun updateRules(newRules: FraudRulesPayloadDto) {
        compiledRef.set(compileRules(newRules))
    }

    /**
     * Fast synchronous phone check for [FraudCallScreeningService.onScreenCall] and SMS sender checks.
     */
    fun evaluatePhone(rawPhoneNumber: String): PhoneRuleMatchResult {
        val normalized = normalizePhone(rawPhoneNumber)
        if (normalized.isEmpty()) {
            return PhoneRuleMatchResult(matchType = PhoneMatchType.SAFE, score = 0)
        }

        val compiled = compiledRef.get()
        val withoutCnCountryCode = stripCnCountryCode(normalized)
        val withoutLeadingPlus = normalized.removePrefix("+")

        val isBlacklisted = normalized in compiled.normalizedBlockedPhones ||
            withoutCnCountryCode in compiled.normalizedBlockedPhones ||
            withoutLeadingPlus in compiled.normalizedBlockedPhones

        if (isBlacklisted) {
            return PhoneRuleMatchResult(
                matchType = PhoneMatchType.BLACKLIST,
                score = BLACKLIST_PHONE_SCORE,
                matchedRuleId = RULE_ID_PHONE_BLACKLIST,
                category = CATEGORY_BLACKLIST_PHONE,
            )
        }

        val matchedPrefix = compiled.normalizedBlockedPrefixes.firstOrNull { prefix ->
            matchesPrefix(normalized, withoutCnCountryCode, prefix)
        }

        if (matchedPrefix != null) {
            return PhoneRuleMatchResult(
                matchType = PhoneMatchType.HIGH_RISK_PREFIX,
                score = HIGH_RISK_PREFIX_SCORE,
                matchedRuleId = "phone_prefix:$matchedPrefix",
                matchedPrefix = matchedPrefix,
                category = CATEGORY_HIGH_RISK_PREFIX,
            )
        }

        return PhoneRuleMatchResult(matchType = PhoneMatchType.SAFE, score = 0)
    }

    /**
     * Evaluates text (and optional sender phone number) on [Dispatchers.Default].
     */
    suspend fun evaluateText(
        content: String,
        senderPhone: String? = null,
    ): LocalRuleMatchResult = withContext(defaultDispatcher) {
        evaluateTextSync(content = content, senderPhone = senderPhone)
    }

    internal fun evaluateTextSync(
        content: String,
        senderPhone: String? = null,
    ): LocalRuleMatchResult {
        val startNs = System.nanoTime()
        val compiled = compiledRef.get()
        val trimmedContent = content.trim()

        var totalScore = 0
        val matchedIds = mutableListOf<String>()
        var topCategory: String? = null
        var topCategoryScore = -1

        fun recordMatch(ruleId: String, score: Int, category: String) {
            totalScore += score
            if (ruleId !in matchedIds) {
                matchedIds.add(ruleId)
            }
            if (score > topCategoryScore) {
                topCategoryScore = score
                topCategory = category
            }
        }

        if (!senderPhone.isNullOrBlank()) {
            val phoneMatch = evaluatePhone(senderPhone)
            when (phoneMatch.matchType) {
                PhoneMatchType.BLACKLIST -> recordMatch(
                    ruleId = phoneMatch.matchedRuleId ?: RULE_ID_PHONE_BLACKLIST,
                    score = BLACKLIST_PHONE_SCORE,
                    category = phoneMatch.category ?: CATEGORY_BLACKLIST_PHONE,
                )
                PhoneMatchType.HIGH_RISK_PREFIX -> recordMatch(
                    ruleId = phoneMatch.matchedRuleId ?: "phone_prefix",
                    score = SMS_PREFIX_BONUS_SCORE,
                    category = phoneMatch.category ?: CATEGORY_HIGH_RISK_PREFIX,
                )
                PhoneMatchType.SAFE -> Unit
            }
        }

        if (trimmedContent.isNotEmpty()) {
            for (rule in compiled.keywordRules) {
                if (rule.regex.containsMatchIn(trimmedContent)) {
                    recordMatch(
                        ruleId = rule.id,
                        score = rule.score,
                        category = rule.category,
                    )
                }
            }

            val matchedUrlRule = compiled.urlRules.firstOrNull { urlRule ->
                urlRule.regex.containsMatchIn(trimmedContent)
            }
            if (matchedUrlRule != null) {
                recordMatch(
                    ruleId = matchedUrlRule.id,
                    score = SUSPICIOUS_URL_SCORE,
                    category = CATEGORY_SUSPICIOUS_URL,
                )
            }
        }

        val cappedScore = totalScore.coerceIn(0, MAX_SCORE)
        val action = when {
            cappedScore >= SCORE_HIGH_RISK_THRESHOLD -> LocalTriageAction.LOCAL_HIGH_BLOCK
            cappedScore >= SCORE_CLOUD_REVIEW_THRESHOLD -> LocalTriageAction.CLOUD_REVIEW
            else -> LocalTriageAction.IGNORE
        }
        val durationMs = (System.nanoTime() - startNs) / 1_000_000L

        return LocalRuleMatchResult(
            score = cappedScore,
            action = action,
            matchedRuleIds = matchedIds,
            primaryCategory = if (cappedScore > 0) topCategory ?: CATEGORY_DEFAULT else null,
            ruleVersion = compiled.payload.version,
            durationMs = durationMs,
        )
    }

    private fun compileRules(payload: FraudRulesPayloadDto): CompiledRules {
        val normalizedPhones = payload.blockedPhones
            .map(::normalizePhone)
            .filter(String::isNotEmpty)
            .flatMap { phone ->
                buildList {
                    add(phone)
                    val stripped = stripCnCountryCode(phone)
                    if (stripped.isNotEmpty()) add(stripped)
                    val noPlus = phone.removePrefix("+")
                    if (noPlus.isNotEmpty()) add(noPlus)
                }
            }
            .toSet()

        // Sort longer prefixes first so "+00" matches before "00" when applicable.
        val normalizedPrefixes = payload.blockedPhonePrefixes
            .map(::normalizePhone)
            .filter(String::isNotEmpty)
            .distinct()
            .sortedByDescending { it.length }

        val keywordRules = payload.keywordRules.mapNotNull { dto ->
            val pattern = dto.pattern.trim()
            if (dto.id.isBlank() || pattern.isEmpty() || dto.score <= 0) return@mapNotNull null
            runCatching {
                CompiledKeywordRule(
                    id = dto.id.trim(),
                    regex = Regex(pattern, RegexOption.IGNORE_CASE),
                    score = dto.score.coerceIn(1, 100),
                    category = dto.category.ifBlank { CATEGORY_DEFAULT },
                )
            }.getOrNull()
        }

        val urlRules = payload.urlPatterns.mapIndexedNotNull { idx, rawPattern ->
            val pattern = rawPattern.trim()
            if (pattern.isEmpty()) return@mapIndexedNotNull null
            runCatching {
                CompiledUrlRule(
                    id = "url_pattern_$idx",
                    regex = Regex(pattern, RegexOption.IGNORE_CASE),
                )
            }.getOrNull()
        }

        return CompiledRules(
            payload = payload,
            normalizedBlockedPhones = normalizedPhones,
            normalizedBlockedPrefixes = normalizedPrefixes,
            keywordRules = keywordRules,
            urlRules = urlRules,
        )
    }

    companion object {
        const val SCORE_CLOUD_REVIEW_THRESHOLD = 40
        const val SCORE_OFFLINE_MEDIUM_THRESHOLD = 50
        const val SCORE_HIGH_RISK_THRESHOLD = 80
        const val MAX_SCORE = 200

        const val BLACKLIST_PHONE_SCORE = 95
        const val HIGH_RISK_PREFIX_SCORE = 65
        const val SMS_PREFIX_BONUS_SCORE = 45
        const val SUSPICIOUS_URL_SCORE = 45

        const val RULE_ID_PHONE_BLACKLIST = "phone_blacklist"

        const val CATEGORY_BLACKLIST_PHONE = "高危黑名单号码"
        const val CATEGORY_HIGH_RISK_PREFIX = "高危异常号段"
        const val CATEGORY_SUSPICIOUS_URL = "可疑钓鱼链接"
        const val CATEGORY_DEFAULT = "疑似诈骗"

        fun normalizePhone(raw: String): String {
            val cleaned = raw.trim().replace(Regex("[\\s\\-()]"), "")
            if (cleaned.isEmpty()) return ""
            val sb = StringBuilder(cleaned.length)
            cleaned.forEachIndexed { index, ch ->
                if (ch.isDigit() || (ch == '+' && index == 0)) {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun stripCnCountryCode(normalized: String): String = when {
            normalized.startsWith("+86") && normalized.length > 3 -> normalized.substring(3)
            normalized.startsWith("86") && normalized.length == 13 -> normalized.substring(2)
            else -> normalized
        }

        private fun matchesPrefix(normalized: String, withoutCnCode: String, prefix: String): Boolean {
            if (normalized.startsWith(prefix)) return true
            if (!prefix.startsWith("+") && withoutCnCode.startsWith(prefix)) return true
            return false
        }

        val DEFAULT_EMBEDDED_RULES = FraudRulesPayloadDto(
            version = 1,
            updatedAt = "2026-12-05T12:00:00Z",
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
                    pattern = "把验证码发我|告诉我验证码|提供银行卡密码|转账到指定账户|安全账户转账",
                    score = 60,
                    category = "窃取验证码与转账",
                ),
            ),
            urlPatterns = listOf(
                """https?://[^\s]*\.(xyz|top|cc|vip|buzz|icu)(/|$)""",
                """https?://\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?/""",
            ),
        )
    }
}
