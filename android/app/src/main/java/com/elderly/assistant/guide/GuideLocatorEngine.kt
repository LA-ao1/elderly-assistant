package com.elderly.assistant.guide

import com.elderly.assistant.accessibility.ScreenSnapshot
import com.elderly.assistant.accessibility.UiNodeSnapshot
import com.elderly.assistant.overlay.HighlightRect

data class LocatorMatchResult(
    val rect: HighlightRect,
    val isRegionFallback: Boolean,
    val matchedNode: UiNodeSnapshot? = null,
)

/**
 * Multi-strategy accessibility node matcher supporting CONTENT_DESC, TEXT, VIEW_ID, and REGION_FALLBACK
 * in declaration priority order (spec §3.3.2 & §3.3.4).
 */
object NodeLocatorMatcher {

    fun match(
        locators: List<ElementLocator>,
        snapshot: ScreenSnapshot,
        allowRegionFallback: Boolean = true,
    ): LocatorMatchResult? {
        for (locator in locators) {
            when (locator.type.uppercase()) {
                "CONTENT_DESC" -> {
                    val value = locator.value ?: continue
                    val node = findMatchingNode(snapshot.nodes, locator.match, value) { it.contentDescription }
                    if (node != null) {
                        return LocatorMatchResult(
                            rect = clampToScreen(node.bounds, snapshot),
                            isRegionFallback = false,
                            matchedNode = node,
                        )
                    }
                }

                "TEXT" -> {
                    val value = locator.value ?: continue
                    val node = findMatchingNode(snapshot.nodes, locator.match, value) { it.text }
                    if (node != null) {
                        return LocatorMatchResult(
                            rect = clampToScreen(node.bounds, snapshot),
                            isRegionFallback = false,
                            matchedNode = node,
                        )
                    }
                }

                "VIEW_ID" -> {
                    val value = locator.value ?: continue
                    val node = findMatchingNode(snapshot.nodes, locator.match, value) { it.viewIdResourceName }
                    if (node != null) {
                        return LocatorMatchResult(
                            rect = clampToScreen(node.bounds, snapshot),
                            isRegionFallback = false,
                            matchedNode = node,
                        )
                    }
                }

                "REGION_FALLBACK" -> {
                    if (!allowRegionFallback) continue
                    val ratio = locator.rectRatio
                    if (ratio != null && ratio.size == 4 &&
                        snapshot.screenWidthPx > 0 && snapshot.screenHeightPx > 0
                    ) {
                        val rect = HighlightRect(
                            left = (ratio[0].coerceIn(0f, 1f) * snapshot.screenWidthPx).toInt(),
                            top = (ratio[1].coerceIn(0f, 1f) * snapshot.screenHeightPx).toInt(),
                            right = (ratio[2].coerceIn(0f, 1f) * snapshot.screenWidthPx).toInt(),
                            bottom = (ratio[3].coerceIn(0f, 1f) * snapshot.screenHeightPx).toInt(),
                        )
                        if (rect.right > rect.left && rect.bottom > rect.top) {
                            return LocatorMatchResult(
                                rect = rect,
                                isRegionFallback = true,
                                matchedNode = null,
                            )
                        }
                    }
                }
            }
        }
        return null
    }

    private fun findMatchingNode(
        nodes: List<UiNodeSnapshot>,
        matchMode: String,
        targetValue: String,
        selector: (UiNodeSnapshot) -> String,
    ): UiNodeSnapshot? {
        val candidates = nodes.filter { node ->
            if (!node.isVisibleToUser) return@filter false
            if (node.width <= 0 || node.height <= 0) return@filter false
            val field = selector(node).trim()
            if (field.isEmpty()) return@filter false
            matchesText(field, targetValue.trim(), matchMode)
        }
        if (candidates.isEmpty()) return null
        // Prefer clickable/enabled nodes when multiple nodes share the same text.
        return candidates.firstOrNull { it.isClickable && it.isEnabled }
            ?: candidates.firstOrNull { it.isEnabled }
            ?: candidates.first()
    }

    private fun matchesText(actual: String, expected: String, matchMode: String): Boolean {
        return when (matchMode.uppercase()) {
            "EXACT" -> actual.equals(expected, ignoreCase = true)
            "REGEX" -> runCatching {
                Regex(expected, RegexOption.IGNORE_CASE).containsMatchIn(actual)
            }.getOrDefault(false)
            else -> actual.contains(expected, ignoreCase = true)
        }
    }

    private fun clampToScreen(rect: HighlightRect, snapshot: ScreenSnapshot): HighlightRect {
        if (snapshot.screenWidthPx <= 0 || snapshot.screenHeightPx <= 0) return rect
        return HighlightRect(
            left = rect.left.coerceIn(0, snapshot.screenWidthPx),
            top = rect.top.coerceIn(0, snapshot.screenHeightPx),
            right = rect.right.coerceIn(0, snapshot.screenWidthPx),
            bottom = rect.bottom.coerceIn(0, snapshot.screenHeightPx),
        )
    }
}

/**
 * Evaluates step [AdvanceCondition] against the current [ScreenSnapshot].
 */
object AdvanceConditionEvaluator {

    fun isSatisfied(condition: AdvanceCondition?, snapshot: ScreenSnapshot): Boolean {
        if (condition == null || condition.values.isEmpty()) return false
        return when (condition.type.uppercase()) {
            "ANY_TEXT_APPEAR" -> {
                val visibleTexts = snapshot.collectVisibleTexts()
                condition.values.any { expected ->
                    val target = expected.trim()
                    target.isNotEmpty() && visibleTexts.any { text ->
                        text.contains(target, ignoreCase = true)
                    }
                }
            }

            "WINDOW_CLASS_CONTAINS" -> {
                val cls = snapshot.className
                cls.isNotBlank() && condition.values.any { expected ->
                    expected.isNotBlank() && cls.contains(expected.trim(), ignoreCase = true)
                }
            }

            "PACKAGE_EQUALS" -> {
                val pkg = snapshot.packageName
                pkg.isNotBlank() && condition.values.any { expected ->
                    pkg.equals(expected.trim(), ignoreCase = true)
                }
            }

            else -> false
        }
    }
}
