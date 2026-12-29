package com.elderly.assistant.fraud

import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.CreateAlertRequest
import com.elderly.assistant.core.network.ElderlyApiService
import com.elderly.assistant.core.network.FraudReviewRequest
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.privacy.TextRedactor
import com.elderly.assistant.core.storage.OfflineAlertRecord
import com.elderly.assistant.core.storage.SessionStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.UUID

data class FraudDiagnosticSnapshot(
    val channel: FraudChannel,
    val sourceApp: String,
    val localScore: Int,
    val matchedRuleIds: List<String>,
    val riskLevel: FraudRiskLevel,
    val category: String?,
    val redactedPreview: String,
    val evaluatedAtMs: Long,
)

/**
 * Two-stage fraud detection orchestrator (Tickets 015, 016, 020; spec §3.5.2 & §6.1).
 *
 * Stage 1 (offline <100ms on Dispatchers.Default): [LocalFraudRuleEngine]
 * - `< 40`: safe, ignore
 * - `>= 80`: immediate local HIGH warning (overlay + TTS) + async POST /api/v1/alerts (or offline queue)
 * - `40..79`: redact via [TextRedactor] -> POST /api/v1/fraud/review (6s hard timeout)
 *   - On timeout/network failure with `localScore >= 50`: degrade to MEDIUM warning + queue offline alert
 */
class DefaultFraudDetector(
    private val ruleEngine: LocalFraudRuleEngine,
    private val ruleRepository: FraudRuleRepository,
    private val textRedactor: TextRedactor,
    private val fraudReviewApiService: ElderlyApiService,
    private val apiService: ElderlyApiService,
    private val sessionStore: SessionStore,
    private val warningPresenter: FraudWarningPresenter,
    private val backgroundScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val cloudReviewTimeoutMs: Long = CLOUD_REVIEW_HARD_TIMEOUT_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : FraudDetector {

    private val flushMutex = Mutex()

    private val _lastDiagnostic = MutableStateFlow<FraudDiagnosticSnapshot?>(null)
    val lastDiagnostic: StateFlow<FraudDiagnosticSnapshot?> = _lastDiagnostic.asStateFlow()

    override suspend fun evaluateText(
        channel: FraudChannel,
        sourceApp: String,
        rawContent: String,
    ): FraudEvaluationResult = evaluateTextWithSender(
        channel = channel,
        sourceApp = sourceApp,
        rawContent = rawContent,
        senderPhone = null,
    )

    suspend fun evaluateTextWithSender(
        channel: FraudChannel,
        sourceApp: String,
        rawContent: String,
        senderPhone: String? = null,
    ): FraudEvaluationResult {
        val cleaned = rawContent.trim()
        if (cleaned.isEmpty() && senderPhone.isNullOrBlank()) {
            return SAFE_RESULT
        }

        val local = ruleEngine.evaluateText(content = cleaned, senderPhone = senderPhone)
        val maskedContent = textRedactor.redact(cleaned)
        val normalizedSourceApp = sourceApp.ifBlank { defaultSourceApp(channel) }

        val finalResult = when (local.action) {
            LocalTriageAction.IGNORE -> FraudEvaluationResult(
                isFraud = false,
                riskLevel = FraudRiskLevel.LOW,
                localScore = local.score,
                category = null,
                reasonForElder = "",
                matchedRuleIds = local.matchedRuleIds,
            )

            LocalTriageAction.LOCAL_HIGH_BLOCK -> handleLocalHighRisk(
                channel = channel,
                sourceApp = normalizedSourceApp,
                local = local,
                maskedContent = maskedContent,
            )

            LocalTriageAction.CLOUD_REVIEW -> handleCloudReview(
                channel = channel,
                sourceApp = normalizedSourceApp,
                local = local,
                maskedContent = maskedContent,
            )
        }

        _lastDiagnostic.value = FraudDiagnosticSnapshot(
            channel = channel,
            sourceApp = normalizedSourceApp,
            localScore = local.score,
            matchedRuleIds = local.matchedRuleIds,
            riskLevel = finalResult.riskLevel,
            category = finalResult.category,
            redactedPreview = maskedContent.take(120),
            evaluatedAtMs = clock(),
        )

        return finalResult
    }

    /**
     * Reports a direct alert (used by call channel and local high-risk blocks).
     * Never sends unredacted PII; enqueues into [SessionStore] offline queue on failure.
     */
    suspend fun reportAlertOrEnqueue(
        channel: FraudChannel,
        sourceApp: String,
        riskLevel: FraudRiskLevel,
        category: String?,
        rawSummary: String,
    ): Boolean {
        val safeSummary = sanitizeSummary(rawSummary)
        val safeCategory = category?.takeIf(String::isNotBlank) ?: LocalFraudRuleEngine.CATEGORY_DEFAULT
        val normalizedSource = sourceApp.ifBlank { defaultSourceApp(channel) }

        val result = withContext(ioDispatcher) {
            safeApiCall {
                apiService.reportAlert(
                    CreateAlertRequest(
                        channel = channel.name,
                        sourceApp = normalizedSource,
                        riskLevel = riskLevel.name,
                        category = safeCategory,
                        summary = safeSummary,
                    ),
                )
            }
        }

        return when (result) {
            is ApiResult.Success -> true
            is ApiResult.ApiError,
            is ApiResult.NetworkError,
            -> {
                enqueueOfflineAlert(
                    channel = channel,
                    sourceApp = normalizedSource,
                    riskLevel = riskLevel,
                    category = safeCategory,
                    safeSummary = safeSummary,
                )
                false
            }
        }
    }

    /**
     * Shows a blocking/prominent warning overlay (or local notification fallback) + TTS speech.
     */
    fun presentWarning(
        channel: FraudChannel,
        sourceApp: String,
        riskLevel: FraudRiskLevel,
        category: String?,
        reasonForElder: String,
    ) {
        warningPresenter.presentWarning(
            channel = channel,
            sourceApp = sourceApp,
            riskLevel = riskLevel,
            category = category,
            reasonForElder = reasonForElder,
        )
    }

    override suspend fun syncRulesIfNeeded(force: Boolean): Boolean =
        ruleRepository.syncLatestRules(force = force)

    override suspend fun flushOfflineAlerts(): Int = flushMutex.withLock {
        val queued = sessionStore.getOfflineAlertQueue()
        if (queued.isEmpty()) return@withLock 0

        val succeededIds = mutableSetOf<String>()
        for (record in queued) {
            val safeSummary = sanitizeSummary(record.summary)
            val result = withContext(ioDispatcher) {
                safeApiCall {
                    apiService.reportAlert(
                        CreateAlertRequest(
                            channel = record.channel,
                            sourceApp = record.sourceApp,
                            riskLevel = record.riskLevel,
                            category = record.category,
                            summary = safeSummary,
                        ),
                    )
                }
            }

            when (result) {
                is ApiResult.Success -> succeededIds.add(record.id)
                is ApiResult.NetworkError -> break
                is ApiResult.ApiError -> {
                    // Keep in queue for retry (e.g. transient 5xx or 401 before bind completes).
                    if (result.httpStatus != null && result.httpStatus >= 500) {
                        break
                    }
                }
            }
        }

        if (succeededIds.isNotEmpty()) {
            sessionStore.removeOfflineAlerts(succeededIds)
        }
        return@withLock succeededIds.size
    }

    private fun handleLocalHighRisk(
        channel: FraudChannel,
        sourceApp: String,
        local: LocalRuleMatchResult,
        maskedContent: String,
    ): FraudEvaluationResult {
        val category = local.primaryCategory ?: LocalFraudRuleEngine.CATEGORY_DEFAULT
        val reasonForElder = buildLocalHighRiskReason(category)

        // Immediately trigger blocking warning & TTS without waiting for network (spec §3.5.2).
        warningPresenter.presentWarning(
            channel = channel,
            sourceApp = sourceApp,
            riskLevel = FraudRiskLevel.HIGH,
            category = category,
            reasonForElder = reasonForElder,
        )

        val summary = buildRedactedSummary(category = category, maskedContent = maskedContent)
        backgroundScope.launch(ioDispatcher) {
            reportAlertOrEnqueue(
                channel = channel,
                sourceApp = sourceApp,
                riskLevel = FraudRiskLevel.HIGH,
                category = category,
                rawSummary = summary,
            )
        }

        return FraudEvaluationResult(
            isFraud = true,
            riskLevel = FraudRiskLevel.HIGH,
            localScore = local.score,
            category = category,
            reasonForElder = reasonForElder,
            matchedRuleIds = local.matchedRuleIds,
        )
    }

    private suspend fun handleCloudReview(
        channel: FraudChannel,
        sourceApp: String,
        local: LocalRuleMatchResult,
        maskedContent: String,
    ): FraudEvaluationResult {
        val requestContent = maskedContent.ifBlank { "命中反诈规则(${local.matchedRuleIds.joinToString(",")})" }
        val request = FraudReviewRequest(
            channel = channel.name,
            sourceApp = sourceApp,
            maskedContent = requestContent.take(MAX_REVIEW_CONTENT_CHARS),
            localScore = local.score,
            matchedRuleIds = local.matchedRuleIds,
        )

        val apiResult: ApiResult<com.elderly.assistant.core.network.FraudReviewResponse> = try {
            withTimeout(cloudReviewTimeoutMs) {
                withContext(ioDispatcher) {
                    safeApiCall { fraudReviewApiService.reviewFraud(request) }
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            ApiResult.NetworkError(cause = timeout, message = "复核超时")
        }

        return when (apiResult) {
            is ApiResult.Success -> {
                val resp = apiResult.data
                val riskLevel = parseRiskLevel(resp.riskLevel)
                val category = resp.category?.takeIf(String::isNotBlank) ?: local.primaryCategory
                val reason = resp.reasonForElder.takeIf(String::isNotBlank)
                    ?: FraudWarningPresenter.defaultReasonForLevel(riskLevel)

                if (riskLevel == FraudRiskLevel.HIGH || riskLevel == FraudRiskLevel.MEDIUM) {
                    warningPresenter.presentWarning(
                        channel = channel,
                        sourceApp = sourceApp,
                        riskLevel = riskLevel,
                        category = category,
                        reasonForElder = reason,
                    )
                }

                FraudEvaluationResult(
                    isFraud = resp.isFraud || riskLevel != FraudRiskLevel.LOW,
                    riskLevel = riskLevel,
                    localScore = local.score,
                    category = category,
                    reasonForElder = reason,
                    matchedRuleIds = local.matchedRuleIds,
                )
            }

            is ApiResult.ApiError,
            is ApiResult.NetworkError,
            -> handleCloudReviewFailure(
                channel = channel,
                sourceApp = sourceApp,
                local = local,
                maskedContent = requestContent,
            )
        }
    }

    private fun handleCloudReviewFailure(
        channel: FraudChannel,
        sourceApp: String,
        local: LocalRuleMatchResult,
        maskedContent: String,
    ): FraudEvaluationResult {
        if (local.score >= LocalFraudRuleEngine.SCORE_OFFLINE_MEDIUM_THRESHOLD) {
            val category = local.primaryCategory ?: LocalFraudRuleEngine.CATEGORY_DEFAULT
            val reason = OFFLINE_MEDIUM_REASON

            warningPresenter.presentWarning(
                channel = channel,
                sourceApp = sourceApp,
                riskLevel = FraudRiskLevel.MEDIUM,
                category = category,
                reasonForElder = reason,
            )

            enqueueOfflineAlert(
                channel = channel,
                sourceApp = sourceApp,
                riskLevel = FraudRiskLevel.MEDIUM,
                category = category,
                safeSummary = sanitizeSummary(buildRedactedSummary(category, maskedContent)),
            )

            return FraudEvaluationResult(
                isFraud = true,
                riskLevel = FraudRiskLevel.MEDIUM,
                localScore = local.score,
                category = category,
                reasonForElder = reason,
                matchedRuleIds = local.matchedRuleIds,
            )
        }

        return FraudEvaluationResult(
            isFraud = false,
            riskLevel = FraudRiskLevel.LOW,
            localScore = local.score,
            category = local.primaryCategory,
            reasonForElder = "",
            matchedRuleIds = local.matchedRuleIds,
        )
    }

    private fun enqueueOfflineAlert(
        channel: FraudChannel,
        sourceApp: String,
        riskLevel: FraudRiskLevel,
        category: String,
        safeSummary: String,
    ) {
        sessionStore.enqueueOfflineAlert(
            OfflineAlertRecord(
                id = "offline_${UUID.randomUUID()}",
                channel = channel.name,
                sourceApp = sourceApp,
                riskLevel = riskLevel.name,
                category = category,
                summary = safeSummary,
                createdAt = clock(),
            ),
        )
    }

    private fun sanitizeSummary(raw: String): String =
        textRedactor.redact(raw).trim().ifEmpty { "检测到疑似诈骗风险事件" }.take(MAX_ALERT_SUMMARY_CHARS)

    private fun buildRedactedSummary(category: String, maskedContent: String): String {
        val snippet = maskedContent.replace(Regex("\\s+"), " ").trim().take(180)
        return if (snippet.isNotEmpty()) {
            "[$category] $snippet"
        } else {
            "检测到$category 风险"
        }
    }

    private fun buildLocalHighRiskReason(category: String): String =
        "高度疑似【$category】，请切勿转账、切勿开启屏幕共享或向任何人透露验证码和密码"

    private fun parseRiskLevel(raw: String): FraudRiskLevel = when (raw.trim().uppercase()) {
        "HIGH" -> FraudRiskLevel.HIGH
        "MEDIUM" -> FraudRiskLevel.MEDIUM
        else -> FraudRiskLevel.LOW
    }

    private fun defaultSourceApp(channel: FraudChannel): String = when (channel) {
        FraudChannel.SMS -> "短信"
        FraudChannel.CALL -> "来电"
        FraudChannel.SCREEN -> "屏幕文本"
    }

    companion object {
        const val CLOUD_REVIEW_HARD_TIMEOUT_MS = 6_000L
        const val MAX_REVIEW_CONTENT_CHARS = 3_800
        const val MAX_ALERT_SUMMARY_CHARS = 500
        const val OFFLINE_MEDIUM_REASON = "这条信息可能不太安全，建议问问儿女再操作"

        private val SAFE_RESULT = FraudEvaluationResult(
            isFraud = false,
            riskLevel = FraudRiskLevel.LOW,
            localScore = 0,
            category = null,
            reasonForElder = "",
            matchedRuleIds = emptyList(),
        )
    }
}
