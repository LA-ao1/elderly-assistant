package com.elderly.assistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import com.elderly.assistant.overlay.HighlightRect
import java.util.Objects

/**
 * Lightweight immutable snapshot of an [AccessibilityNodeInfo] for pure-Kotlin matching,
 * SoM candidate selection, and ad-block classification.
 */
data class UiNodeSnapshot(
    val text: String = "",
    val contentDescription: String = "",
    val viewIdResourceName: String = "",
    val className: String = "",
    val bounds: HighlightRect,
    val isVisibleToUser: Boolean = true,
    val isClickable: Boolean = false,
    val isFocusable: Boolean = false,
    val isScrollable: Boolean = false,
    val isEnabled: Boolean = true,
    val clickAction: (() -> Boolean)? = null,
) {
    val width: Int
        get() = (bounds.right - bounds.left).coerceAtLeast(0)

    val height: Int
        get() = (bounds.bottom - bounds.top).coerceAtLeast(0)

    val area: Long
        get() = width.toLong() * height.toLong()

    val centerX: Float
        get() = (bounds.left + bounds.right) / 2f

    val centerY: Float
        get() = (bounds.top + bounds.bottom) / 2f

    fun primaryLabel(): String = when {
        text.isNotBlank() -> text.trim()
        contentDescription.isNotBlank() -> contentDescription.trim()
        else -> ""
    }
}

/**
 * Immutable snapshot of the active foreground window extracted from an accessibility event.
 */
data class ScreenSnapshot(
    val packageName: String,
    val className: String,
    val timestampMs: Long,
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val density: Float,
    val windowHash: Int,
    val nodes: List<UiNodeSnapshot>,
) {
    val screenArea: Long
        get() = screenWidthPx.toLong() * screenHeightPx.toLong()

    fun collectVisibleTexts(): List<String> = buildList {
        for (node in nodes) {
            if (!node.isVisibleToUser) continue
            if (node.text.isNotBlank()) add(node.text.trim())
            if (node.contentDescription.isNotBlank()) add(node.contentDescription.trim())
        }
    }

    /**
     * Compact structural signature for detecting meaningful UI transitions (e.g. SoM auto-advance).
     */
    fun contentFingerprint(): Int {
        var acc = Objects.hash(packageName, className, nodes.size)
        val limit = minOf(nodes.size, 32)
        for (i in 0 until limit) {
            val n = nodes[i]
            acc = 31 * acc + Objects.hash(
                n.text.take(24),
                n.contentDescription.take(24),
                n.bounds.left / 16,
                n.bounds.top / 16,
            )
        }
        return acc
    }
}

/**
 * Extracts bounded [ScreenSnapshot] trees from live Android [AccessibilityNodeInfo] instances.
 */
object AccessibilityNodeExtractor {

    private const val MAX_DEPTH = 30
    private const val MAX_NODES = 400

    fun extract(
        event: AccessibilitySnapshotEvent,
        rootNode: AccessibilityNodeInfo?,
        service: AccessibilityService,
    ): ScreenSnapshot {
        val (screenWidth, screenHeight, density) = resolveDisplayMetrics(service)
        val nodes = ArrayList<UiNodeSnapshot>(64)
        val windowId = rootNode?.windowId ?: 0

        if (rootNode != null) {
            traverse(rootNode, depth = 0, out = nodes)
        }

        val resolvedPackage = event.packageName.ifBlank {
            rootNode?.packageName?.toString().orEmpty()
        }
        val windowHash = Objects.hash(resolvedPackage, event.className, windowId)

        return ScreenSnapshot(
            packageName = resolvedPackage,
            className = event.className,
            timestampMs = event.timestampMs,
            screenWidthPx = screenWidth,
            screenHeightPx = screenHeight,
            density = density,
            windowHash = windowHash,
            nodes = nodes,
        )
    }

    private fun traverse(
        node: AccessibilityNodeInfo,
        depth: Int,
        out: MutableList<UiNodeSnapshot>,
    ) {
        if (depth > MAX_DEPTH || out.size >= MAX_NODES) return

        val rect = Rect()
        runCatching { node.getBoundsInScreen(rect) }
        val highlightRect = HighlightRect(
            left = rect.left,
            top = rect.top,
            right = rect.right,
            bottom = rect.bottom,
        )
        val isClickable = runCatching { node.isClickable }.getOrDefault(false)
        val clickAction: (() -> Boolean)? = if (isClickable) {
            {
                runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    .getOrDefault(false)
            }
        } else {
            null
        }

        out.add(
            UiNodeSnapshot(
                text = node.text?.toString().orEmpty(),
                contentDescription = node.contentDescription?.toString().orEmpty(),
                viewIdResourceName = node.viewIdResourceName.orEmpty(),
                className = node.className?.toString().orEmpty(),
                bounds = highlightRect,
                isVisibleToUser = runCatching { node.isVisibleToUser }.getOrDefault(true),
                isClickable = isClickable,
                isFocusable = runCatching { node.isFocusable }.getOrDefault(false),
                isScrollable = runCatching { node.isScrollable }.getOrDefault(false),
                isEnabled = runCatching { node.isEnabled }.getOrDefault(true),
                clickAction = clickAction,
            ),
        )

        val childCount = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until childCount) {
            if (out.size >= MAX_NODES) break
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            traverse(child, depth + 1, out)
        }
    }

    private fun resolveDisplayMetrics(service: AccessibilityService): Triple<Int, Int, Float> {
        val dm = service.resources.displayMetrics
        val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val bounds = runCatching { wm?.currentWindowMetrics?.bounds }.getOrNull()
        val width = bounds?.width()?.takeIf { it > 0 } ?: dm.widthPixels.coerceAtLeast(1080)
        val height = bounds?.height()?.takeIf { it > 0 } ?: dm.heightPixels.coerceAtLeast(1920)
        val density = dm.density.takeIf { it > 0f } ?: 3f
        return Triple(width, height, density)
    }
}
