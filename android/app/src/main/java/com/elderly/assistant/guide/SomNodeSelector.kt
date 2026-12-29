package com.elderly.assistant.guide

import com.elderly.assistant.accessibility.ScreenSnapshot
import com.elderly.assistant.accessibility.UiNodeSnapshot
import com.elderly.assistant.core.network.SomElementDto
import com.elderly.assistant.core.privacy.TextRedactor
import com.elderly.assistant.overlay.HighlightRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class SomSelectionResult(
    val elements: List<SomElementDto>,
    val boundsByMarkId: Map<Int, HighlightRect>,
)

/**
 * Set-of-Mark (SoM) accessibility node filter & PII redactor (spec §3.3.5 & Ticket 013).
 *
 * Selection rules:
 * 1. Visible to user (`isVisibleToUser == true`)
 * 2. Inside screen bounds with clamped size >= 24dp x 24dp
 * 3. Interactive or meaningful (`isClickable || isFocusable || text/desc non-blank`)
 * 4. Reading-order sorted & spatially deduplicated
 * 5. Capped at 40 elements
 * 6. All text/desc redacted via [TextRedactor] before leaving device
 */
class SomNodeSelector(
    private val textRedactor: TextRedactor,
    private val maxElements: Int = MAX_SOM_ELEMENTS,
    private val minSideDp: Float = MIN_ELEMENT_SIDE_DP,
) {

    fun select(snapshot: ScreenSnapshot): SomSelectionResult {
        if (snapshot.screenWidthPx <= 0 || snapshot.screenHeightPx <= 0) {
            return SomSelectionResult(emptyList(), emptyMap())
        }

        val density = snapshot.density.takeIf { it > 0f } ?: 3f
        val minSidePx = (minSideDp * density).toInt().coerceAtLeast(1)
        val minAreaPx = minSidePx.toLong() * minSidePx.toLong()
        val rowBucketPx = max(1, (24f * density).toInt())

        val candidates = snapshot.nodes.mapNotNull { node ->
            toCandidate(node, snapshot, minSidePx, minAreaPx)
        }.sortedWith(
            compareBy<CandidateNode>(
                { it.clampedBounds.top / rowBucketPx },
                { it.clampedBounds.left },
                { it.clampedBounds.top },
            ),
        )

        val deduped = ArrayList<CandidateNode>(min(candidates.size, maxElements))
        for (candidate in candidates) {
            if (deduped.size >= maxElements) break
            val isDuplicate = deduped.any { existing ->
                isSameSpatialBox(existing.clampedBounds, candidate.clampedBounds) &&
                    existing.redactedText == candidate.redactedText &&
                    existing.redactedDesc == candidate.redactedDesc
            }
            if (!isDuplicate) {
                deduped.add(candidate)
            }
        }

        val elements = ArrayList<SomElementDto>(deduped.size)
        val boundsById = LinkedHashMap<Int, HighlightRect>(deduped.size)
        deduped.forEachIndexed { index, candidate ->
            val markId = index + 1
            val b = candidate.clampedBounds
            elements.add(
                SomElementDto(
                    id = markId,
                    text = candidate.redactedText,
                    desc = candidate.redactedDesc,
                    bounds = listOf(b.left, b.top, b.right, b.bottom),
                ),
            )
            boundsById[markId] = b
        }

        return SomSelectionResult(elements = elements, boundsByMarkId = boundsById)
    }

    private fun toCandidate(
        node: UiNodeSnapshot,
        snapshot: ScreenSnapshot,
        minSidePx: Int,
        minAreaPx: Long,
    ): CandidateNode? {
        if (!node.isVisibleToUser) return null

        val raw = node.bounds
        // Must intersect the screen
        if (raw.right <= 0 || raw.bottom <= 0 ||
            raw.left >= snapshot.screenWidthPx || raw.top >= snapshot.screenHeightPx
        ) {
            return null
        }

        val clamped = HighlightRect(
            left = raw.left.coerceIn(0, snapshot.screenWidthPx),
            top = raw.top.coerceIn(0, snapshot.screenHeightPx),
            right = raw.right.coerceIn(0, snapshot.screenWidthPx),
            bottom = raw.bottom.coerceIn(0, snapshot.screenHeightPx),
        )
        val width = clamped.right - clamped.left
        val height = clamped.bottom - clamped.top
        if (width < minSidePx || height < minSidePx) return null
        if (width.toLong() * height.toLong() < minAreaPx) return null

        val trimmedText = node.text.trim()
        val trimmedDesc = node.contentDescription.trim()
        val hasMeaningfulContent = trimmedText.isNotEmpty() || trimmedDesc.isNotEmpty()
        if (!node.isClickable && !node.isFocusable && !hasMeaningfulContent) {
            return null
        }

        // Skip huge full-screen container wrappers that are not directly meaningful buttons
        val areaRatio = (width.toDouble() * height.toDouble()) / snapshot.screenArea.coerceAtLeast(1L)
        if (areaRatio > 0.85 && !hasMeaningfulContent) {
            return null
        }

        val redactedText = if (trimmedText.isNotEmpty()) textRedactor.redact(trimmedText) else ""
        val redactedDesc = if (trimmedDesc.isNotEmpty()) textRedactor.redact(trimmedDesc) else ""

        return CandidateNode(
            clampedBounds = clamped,
            redactedText = redactedText,
            redactedDesc = redactedDesc,
        )
    }

    private fun isSameSpatialBox(a: HighlightRect, b: HighlightRect): Boolean {
        val tolerance = 8
        return abs(a.left - b.left) <= tolerance &&
            abs(a.top - b.top) <= tolerance &&
            abs(a.right - b.right) <= tolerance &&
            abs(a.bottom - b.bottom) <= tolerance
    }

    private data class CandidateNode(
        val clampedBounds: HighlightRect,
        val redactedText: String,
        val redactedDesc: String,
    )

    companion object {
        const val MAX_SOM_ELEMENTS: Int = 40
        const val MIN_ELEMENT_SIDE_DP: Float = 24f
    }
}
