package com.elderly.assistant.adblock

/**
 * Contracts for the triple-guard ad handling engine (spec §3.4).
 */
enum class AdConfidence {
    HIGH_AUTO_CLICK,
    MEDIUM_HIGHLIGHT_ONLY,
    LOW_IGNORE,
}

interface AdBlockEngine {
    fun onForegroundAppChanged(packageName: String, timestampMs: Long)
    fun resetCooldowns()
}
