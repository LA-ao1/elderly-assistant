package com.elderly.assistant.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// ==================== Health ====================

@Serializable
data class HealthData(
    val status: String = "ok",
    @SerialName("server_time") val serverTime: Long = 0L,
    val version: String? = null,
)

// ==================== Auth & Family Bind ====================

@Serializable
data class RegisterRequest(
    val phone: String,
    val password: String,
    val nickname: String,
    @SerialName("family_name") val familyName: String,
)

@Serializable
data class LoginRequest(
    val phone: String,
    val password: String,
)

@Serializable
data class FamilyUserDto(
    val id: String,
    @SerialName("family_id") val familyId: String,
    val phone: String,
    val nickname: String,
    @SerialName("created_at") val createdAt: Long = 0L,
)

@Serializable
data class FamilyDto(
    val id: String,
    val name: String,
    @SerialName("guard_pin") val guardPin: String = "1234",
    @SerialName("created_at") val createdAt: Long = 0L,
)

@Serializable
data class AuthResponse(
    @SerialName("family_token") val familyToken: String,
    val user: FamilyUserDto,
    val family: FamilyDto,
)

@Serializable
data class BindCodeRequest(
    @SerialName("elder_nickname") val elderNickname: String,
)

@Serializable
data class BindCodeResponse(
    val code: String,
    @SerialName("qr_payload") val qrPayload: String,
    @SerialName("expires_at") val expiresAt: Long,
)

@Serializable
data class ElderBindRequest(
    val code: String,
    @SerialName("device_uuid") val deviceUuid: String,
    @SerialName("device_model") val deviceModel: String,
)

@Serializable
data class ElderBindResponse(
    @SerialName("elder_device_token") val elderDeviceToken: String,
    @SerialName("family_id") val familyId: String,
    @SerialName("family_name") val familyName: String,
    @SerialName("guard_pin") val guardPin: String,
    @SerialName("emergency_phone") val emergencyPhone: String? = null,
)

@Serializable
data class HeartbeatRequest(
    @SerialName("ads_blocked_delta") val adsBlockedDelta: Int = 0,
)

@Serializable
data class HeartbeatResponse(
    @SerialName("server_time") val serverTime: Long,
    @SerialName("latest_rule_version") val latestRuleVersion: Int = 0,
    @SerialName("pending_bills_count") val pendingBillsCount: Int = 0,
)

@Serializable
data class ElderDeviceDto(
    val id: String,
    @SerialName("family_id") val familyId: String,
    @SerialName("elder_nickname") val elderNickname: String = "长辈",
    @SerialName("device_model") val deviceModel: String? = null,
    @SerialName("last_heartbeat") val lastHeartbeat: Long? = null,
    @SerialName("ads_blocked_cnt") val adsBlockedCount: Int = 0,
    @SerialName("created_at") val createdAt: Long = 0L,
)

@Serializable
data class FamilyOverviewResponse(
    val family: FamilyDto,
    val devices: List<ElderDeviceDto> = emptyList(),
    @SerialName("unread_alerts_count") val unreadAlertsCount: Int = 0,
    @SerialName("pending_bills_count") val pendingBillsCount: Int = 0,
)

@Serializable
data class UpdateGuardPinRequest(
    @SerialName("guard_pin") val guardPin: String,
)

@Serializable
data class UpdateGuardPinResponse(
    @SerialName("guard_pin") val guardPin: String,
)

@Serializable
data class DeleteDeviceResponse(
    val id: String,
    val deleted: Boolean = true,
)

// ==================== Fraud Protection & Rule Hot-Update ====================

@Serializable
data class FraudKeywordRuleDto(
    val id: String,
    val pattern: String,
    val score: Int,
    val category: String,
)

@Serializable
data class FraudRulesPayloadDto(
    val version: Int,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("blocked_phone_prefixes") val blockedPhonePrefixes: List<String> = emptyList(),
    @SerialName("blocked_phones") val blockedPhones: List<String> = emptyList(),
    @SerialName("keyword_rules") val keywordRules: List<FraudKeywordRuleDto> = emptyList(),
    @SerialName("url_patterns") val urlPatterns: List<String> = emptyList(),
)

@Serializable
data class LatestRulesResponse(
    @SerialName("has_update") val hasUpdate: Boolean,
    val version: Int,
    val sha256: String? = null,
    val rules: FraudRulesPayloadDto? = null,
)

@Serializable
data class FraudReviewRequest(
    val channel: String, // SMS | CALL | SCREEN
    @SerialName("source_app") val sourceApp: String,
    @SerialName("masked_content") val maskedContent: String,
    @SerialName("local_score") val localScore: Int,
    @SerialName("matched_rule_ids") val matchedRuleIds: List<String> = emptyList(),
)

@Serializable
data class FraudReviewResponse(
    @SerialName("is_fraud") val isFraud: Boolean,
    @SerialName("risk_level") val riskLevel: String, // LOW | MEDIUM | HIGH
    val category: String? = null,
    @SerialName("reason_for_elder") val reasonForElder: String = "",
    @SerialName("summary_for_family") val summaryForFamily: String? = null,
    @SerialName("alert_id") val alertId: String? = null,
)

@Serializable
data class CreateAlertRequest(
    val channel: String, // SMS | CALL | SCREEN
    @SerialName("source_app") val sourceApp: String,
    @SerialName("risk_level") val riskLevel: String, // LOW | MEDIUM | HIGH
    val category: String? = null,
    val summary: String,
)

@Serializable
data class CreateAlertResponse(
    @SerialName("alert_id") val alertId: String,
    @SerialName("created_at") val createdAt: Long,
)

@Serializable
data class AlertEventDto(
    val id: String,
    @SerialName("family_id") val familyId: String,
    @SerialName("device_id") val deviceId: String,
    val channel: String,
    @SerialName("source_app") val sourceApp: String? = null,
    @SerialName("risk_level") val riskLevel: String,
    val category: String? = null,
    val summary: String,
    @SerialName("ai_reason") val aiReason: String? = null,
    val status: String, // UNREAD | ACKNOWLEDGED
    @SerialName("created_at") val createdAt: Long,
)

@Serializable
data class AlertListResponse(
    val items: List<AlertEventDto> = emptyList(),
)

@Serializable
data class AckAlertResponse(
    val id: String,
    val status: String,
)

// ==================== Utility Bills ====================

@Serializable
data class CreateBillRequest(
    @SerialName("bill_type") val billType: String, // ELECTRICITY | WATER | GAS
    @SerialName("account_no") val accountNo: String,
    @SerialName("amount_cents") val amountCents: Int,
    @SerialName("elder_note") val elderNote: String? = null,
)

@Serializable
data class UpdateBillStatusRequest(
    val status: String, // PAID | CANCELLED
    @SerialName("family_note") val familyNote: String? = null,
)

@Serializable
data class BillOrderDto(
    val id: String,
    @SerialName("family_id") val familyId: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("bill_type") val billType: String,
    @SerialName("account_no") val accountNo: String,
    @SerialName("amount_cents") val amountCents: Int,
    @SerialName("elder_note") val elderNote: String? = null,
    val status: String, // PENDING | PAID | CANCELLED
    @SerialName("family_note") val familyNote: String? = null,
    @SerialName("handled_by") val handledBy: String? = null,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class BillSingleResponse(
    val bill: BillOrderDto,
)

@Serializable
data class BillListResponse(
    val items: List<BillOrderDto> = emptyList(),
)

// ==================== Voice ASR & Guide AI Gateway ====================

@Serializable
data class AsrRecognizeResponse(
    val text: String,
    @SerialName("duration_ms") val durationMs: Long = 0L,
)

@Serializable
data class GuideIntentRequest(
    val utterance: String,
    @SerialName("available_scripts") val availableScripts: List<String> = emptyList(),
)

@Serializable
data class GuideIntentResponse(
    val mode: String, // SCRIPT | FALLBACK
    @SerialName("script_id") val scriptId: String? = null,
    @SerialName("task_goal") val taskGoal: String,
)

@Serializable
data class SomElementDto(
    val id: Int,
    val text: String = "",
    val desc: String = "",
    val bounds: List<Int> = emptyList(), // [left, top, right, bottom]
)

@Serializable
data class GuideFallbackRequest(
    @SerialName("task_goal") val taskGoal: String,
    @SerialName("step_index") val stepIndex: Int,
    @SerialName("step_history") val stepHistory: List<String> = emptyList(),
    @SerialName("image_base64") val imageBase64: String,
    val elements: List<SomElementDto> = emptyList(),
)

@Serializable
data class GuideFallbackResponse(
    val action: String, // CLICK | SCROLL_DOWN | INPUT | DONE | CANNOT_HELP
    @SerialName("mark_id") val markId: Int? = null,
    val narration: String,
    val confidence: Double = 0.0,
)

// ==================== Family Realtime Sync & News ====================

@Serializable
data class FamilySyncResponse(
    val alerts: List<AlertEventDto> = emptyList(),
    val bills: List<BillOrderDto> = emptyList(),
    val devices: List<ElderDeviceDto> = emptyList(),
    @SerialName("server_time") val serverTime: Long,
)

@Serializable
data class NewsItemDto(
    val id: String,
    val title: String,
    val category: String, // 民生 | 防骗 | 养生
    val summary: String,
    val content: String,
    @SerialName("published_at") val publishedAt: Long,
)

@Serializable
data class NewsListResponse(
    val items: List<NewsItemDto> = emptyList(),
)
