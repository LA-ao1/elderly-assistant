package com.elderly.assistant.core.storage

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class UserRole {
    UNSET,
    ELDER,
    FAMILY,
}

@Serializable
enum class BillType {
    ELECTRICITY,
    WATER,
    GAS,
}

@Serializable
data class OfflineAlertRecord(
    val id: String,
    val channel: String,
    @SerialName("source_app") val sourceApp: String,
    @SerialName("risk_level") val riskLevel: String,
    val category: String,
    val summary: String,
    @SerialName("created_at") val createdAt: Long,
)
