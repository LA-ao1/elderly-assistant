package com.elderly.assistant.guide

import android.content.Context
import kotlinx.serialization.json.Json

/**
 * Loads and validates preset offline [TeachingScript] assets from `assets/scripts/`.
 */
class TeachingScriptRepository(
    private val scriptsById: Map<String, TeachingScript>,
) {
    fun findById(scriptId: String): TeachingScript? = scriptsById[scriptId]

    fun getAllScripts(): List<TeachingScript> = scriptsById.values.toList()

    fun findByKeyword(utterance: String): TeachingScript? {
        val normalized = utterance.trim().lowercase()
        if (normalized.isEmpty()) return null
        return scriptsById.values.firstOrNull { script ->
            script.keywords.any { kw -> kw.isNotBlank() && normalized.contains(kw.lowercase()) }
        }
    }

    companion object {
        const val SCRIPT_WX_SCAN = "wx_scan"
        const val SCRIPT_WX_RED_PACKET = "wx_red_packet"
        const val SCRIPT_WX_VIDEO_CALL = "wx_video_call"
        const val SCRIPT_HOSPITAL_REGISTER = "hospital_register"

        val PRESET_SCRIPT_FILES: List<String> = listOf(
            "scripts/wx_scan.json",
            "scripts/wx_red_packet.json",
            "scripts/wx_video_call.json",
            "scripts/hospital_register.json",
        )

        private val ALLOWED_LOCATOR_TYPES = setOf("TEXT", "CONTENT_DESC", "VIEW_ID", "REGION_FALLBACK")
        private val ALLOWED_MATCH_MODES = setOf("EXACT", "CONTAINS", "REGEX")
        private val ALLOWED_ADVANCE_TYPES = setOf(
            "ANY_TEXT_APPEAR",
            "WINDOW_CLASS_CONTAINS",
            "PACKAGE_EQUALS",
        )

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        fun parseScript(rawJson: String): TeachingScript {
            return json.decodeFromString<TeachingScript>(rawJson)
        }

        /**
         * Validates a [TeachingScript] against docs/spec.md §3.3.2 schema constraints.
         * Returns an empty list when valid, or a list of concrete validation errors.
         */
        fun validateScript(script: TeachingScript): List<String> = buildList {
            if (script.scriptId.isBlank()) add("script_id must not be blank")
            if (script.title.isBlank()) add("title must not be blank")
            if (script.targetPackage.isBlank()) add("target_package must not be blank")
            if (script.steps.isEmpty()) {
                add("steps must not be empty")
                return@buildList
            }

            val seenStepIds = HashSet<Int>()
            var hasTerminal = false
            for (step in script.steps) {
                if (!seenStepIds.add(step.stepId)) {
                    add("duplicate step_id: ${step.stepId}")
                }
                if (step.narration.isBlank()) {
                    add("step ${step.stepId}: narration must not be blank")
                }
                if (step.timeoutMs <= 0L) {
                    add("step ${step.stepId}: timeout_ms must be > 0")
                }
                if (step.isTerminal) {
                    hasTerminal = true
                } else if (step.locators.isEmpty()) {
                    add("step ${step.stepId}: non-terminal step must declare at least one locator")
                }

                for (locator in step.locators) {
                    val type = locator.type.uppercase()
                    if (type !in ALLOWED_LOCATOR_TYPES) {
                        add("step ${step.stepId}: unsupported locator type '${locator.type}'")
                    }
                    if (locator.match.uppercase() !in ALLOWED_MATCH_MODES) {
                        add("step ${step.stepId}: unsupported match mode '${locator.match}'")
                    }
                    if (type == "REGION_FALLBACK") {
                        val ratio = locator.rectRatio
                        if (ratio == null || ratio.size != 4) {
                            add("step ${step.stepId}: REGION_FALLBACK requires 4 rect_ratio values")
                        } else {
                            val (l, t, r, b) = ratio
                            if (l !in 0f..1f || t !in 0f..1f || r !in 0f..1f || b !in 0f..1f || l >= r || t >= b) {
                                add("step ${step.stepId}: invalid rect_ratio $ratio")
                            }
                        }
                    } else if (locator.value.isNullOrBlank()) {
                        add("step ${step.stepId}: locator type '$type' requires non-blank value")
                    }
                }

                step.advanceCondition?.let { condition ->
                    if (condition.type.uppercase() !in ALLOWED_ADVANCE_TYPES) {
                        add("step ${step.stepId}: unsupported advance_condition type '${condition.type}'")
                    }
                    if (condition.values.isEmpty()) {
                        add("step ${step.stepId}: advance_condition values must not be empty")
                    }
                }
            }

            if (!hasTerminal) {
                add("script '${script.scriptId}' must contain at least one terminal step")
            }
        }

        fun fromAssets(context: Context): TeachingScriptRepository {
            val loaded = LinkedHashMap<String, TeachingScript>()
            for (assetPath in PRESET_SCRIPT_FILES) {
                val parsed = runCatching {
                    context.assets.open(assetPath).bufferedReader().use { reader ->
                        parseScript(reader.readText())
                    }
                }.getOrNull() ?: continue
                if (validateScript(parsed).isEmpty()) {
                    loaded[parsed.scriptId] = parsed
                }
            }
            return TeachingScriptRepository(loaded)
        }

        fun fromScripts(scripts: Collection<TeachingScript>): TeachingScriptRepository {
            return TeachingScriptRepository(scripts.associateBy { it.scriptId })
        }
    }
}
