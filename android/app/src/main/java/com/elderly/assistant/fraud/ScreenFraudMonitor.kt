package com.elderly.assistant.fraud

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.elderly.assistant.accessibility.AccessibilityEventListener
import com.elderly.assistant.accessibility.AccessibilitySnapshotEvent
import com.elderly.assistant.core.privacy.PrivacyCircuitBreaker
import com.elderly.assistant.core.privacy.SensitivePageGuard
import com.elderly.assistant.core.privacy.SensitiveReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.LinkedHashMap

/**
 * Screen-text fraud channel subscribed to [com.elderly.assistant.accessibility.AccessibilityEventBus]
 * (Ticket 015, spec §3.5.1 & §1.3 #2).
 *
 * Safeguards:
 * - Strict zero-capture enforcement via [PrivacyCircuitBreaker] and [SensitivePageGuard]:
 *   banking apps, payment password keyboards/pages, system lock/password screens, and OTP screens
 *   never undergo node traversal or evaluation.
 * - Monitors only high-risk communication & browser packages (WeChat, QQ, SMS, Browsers).
 * - Enforces 1500ms throttling and SHA-256 content hash deduplication.
 * - Skips password input nodes (`node.isPassword == true`).
 */
class ScreenFraudMonitor(
    private val fraudDetector: FraudDetector,
    private val sensitivePageGuard: SensitivePageGuard,
    private val privacyCircuitBreaker: PrivacyCircuitBreaker,
    private val scope: CoroutineScope,
    private val monitoredPackages: Map<String, String> = DEFAULT_MONITORED_PACKAGES,
    private val throttleIntervalMs: Long = DEFAULT_THROTTLE_INTERVAL_MS,
    private val hashTtlMs: Long = DEFAULT_HASH_TTL_MS,
    private val maxHashCacheSize: Int = DEFAULT_MAX_HASH_CACHE_SIZE,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : AccessibilityEventListener {

    private val stateLock = Any()
    private var lastProcessedAtMs: Long = Long.MIN_VALUE
    private val seenContentHashes = object : LinkedHashMap<String, Long>(maxHashCacheSize + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > maxHashCacheSize
    }

    @Volatile
    private var activeEvaluationJob: Job? = null

    override fun onSensitivePageEntered(
        reason: SensitiveReason,
        packageName: String?,
        className: String?,
    ) {
        activeEvaluationJob?.cancel()
        activeEvaluationJob = null
    }

    override fun onAccessibilityEvent(
        event: AccessibilitySnapshotEvent,
        rawEvent: AccessibilityEvent,
        rootNode: AccessibilityNodeInfo?,
        service: AccessibilityService,
    ) {
        // Hard privacy gate BEFORE touching any node or text.
        if (!privacyCircuitBreaker.canScrapeAccessibility()) return

        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }

        val pkg = event.packageName
        if (!isMonitoredPackage(pkg)) return

        val preCheck = sensitivePageGuard.evaluate(
            packageName = pkg,
            activityOrClassName = event.className,
            visibleTexts = emptyList(),
        )
        if (preCheck.isSensitive) {
            sensitivePageGuard.inspectAndUpdateCircuitBreaker(pkg, event.className, emptyList())
            return
        }

        // Throttle BEFORE walking the accessibility tree to avoid CPU spikes.
        val now = clock()
        if (!tryAcquireThrottleWindow(now)) return

        val extractedTexts = mutableListOf<String>()
        if (rootNode != null) {
            collectVisibleNodeTexts(rootNode, extractedTexts, depth = 0)
        }
        if (extractedTexts.isEmpty()) {
            rawEvent.text?.forEach { cs ->
                cs?.toString()?.trim()?.takeIf(String::isNotEmpty)?.let(extractedTexts::add)
            }
            rawEvent.contentDescription?.toString()?.trim()?.takeIf(String::isNotEmpty)?.let(extractedTexts::add)
        }

        evaluateExtractedSnapshot(
            packageName = pkg,
            className = event.className,
            visibleTexts = extractedTexts,
            nowMs = now,
        )
    }

    /**
     * Pure JVM-testable entry point enforcing identical privacy, package, throttle,
     * and SHA-256 hash deduplication rules.
     *
     * @return true if the snapshot was dispatched to [fraudDetector], false if skipped/blocked.
     */
    internal fun processScreenSnapshot(
        packageName: String,
        className: String,
        visibleTexts: List<String>,
        timestampMs: Long = clock(),
    ): Boolean {
        if (!privacyCircuitBreaker.canScrapeAccessibility()) return false
        if (!isMonitoredPackage(packageName)) return false

        val check = sensitivePageGuard.evaluate(
            packageName = packageName,
            activityOrClassName = className,
            visibleTexts = visibleTexts,
        )
        if (check.isSensitive) {
            sensitivePageGuard.inspectAndUpdateCircuitBreaker(packageName, className, visibleTexts)
            return false
        }

        if (!tryAcquireThrottleWindow(timestampMs)) return false

        return evaluateExtractedSnapshot(
            packageName = packageName,
            className = className,
            visibleTexts = visibleTexts,
            nowMs = timestampMs,
        )
    }

    private fun evaluateExtractedSnapshot(
        packageName: String,
        className: String,
        visibleTexts: List<String>,
        nowMs: Long,
    ): Boolean {
        if (!privacyCircuitBreaker.canScrapeAccessibility()) return false

        val cleanedTexts = visibleTexts
            .map { it.trim() }
            .filter(String::isNotEmpty)
            .distinct()

        if (cleanedTexts.isEmpty()) return false

        // Secondary sensitive-page check on the full extracted text (e.g. password/OTP prompt in child nodes).
        val postCheck = sensitivePageGuard.evaluate(
            packageName = packageName,
            activityOrClassName = className,
            visibleTexts = cleanedTexts,
        )
        if (postCheck.isSensitive) {
            sensitivePageGuard.inspectAndUpdateCircuitBreaker(packageName, className, cleanedTexts)
            return false
        }

        val combinedText = cleanedTexts.joinToString(separator = "\n").take(MAX_EXTRACTED_CHARS)
        val contentHash = FraudRuleRepository.computeSha256Hex("${packageName.lowercase()}|$combinedText")

        if (!markHashIfFresh(contentHash, nowMs)) {
            return false
        }

        val sourceApp = monitoredPackages[packageName.lowercase()] ?: packageName
        activeEvaluationJob = scope.launch {
            if (!privacyCircuitBreaker.canScrapeAccessibility()) return@launch
            runCatching {
                fraudDetector.evaluateText(
                    channel = FraudChannel.SCREEN,
                    sourceApp = sourceApp,
                    rawContent = combinedText,
                )
            }
        }
        return true
    }

    private fun isMonitoredPackage(packageName: String): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg.isEmpty() || pkg == SELF_PACKAGE) return false
        return pkg in monitoredPackages
    }

    private fun tryAcquireThrottleWindow(nowMs: Long): Boolean = synchronized(stateLock) {
        if (lastProcessedAtMs != Long.MIN_VALUE && (nowMs - lastProcessedAtMs) < throttleIntervalMs) {
            false
        } else {
            lastProcessedAtMs = nowMs
            true
        }
    }

    private fun markHashIfFresh(hash: String, nowMs: Long): Boolean = synchronized(stateLock) {
        val previous = seenContentHashes[hash]
        if (previous != null && (nowMs - previous) < hashTtlMs) {
            false
        } else {
            seenContentHashes[hash] = nowMs
            true
        }
    }

    private fun collectVisibleNodeTexts(
        node: AccessibilityNodeInfo,
        out: MutableList<String>,
        depth: Int,
    ) {
        if (depth > MAX_TREE_DEPTH || out.size >= MAX_COLLECTED_NODES) return
        if (!privacyCircuitBreaker.canScrapeAccessibility()) return
        if (node.isPassword) return
        if (!node.isVisibleToUser) return

        node.text?.toString()?.trim()?.takeIf(String::isNotEmpty)?.let { text ->
            out.add(text)
        }
        node.contentDescription?.toString()?.trim()?.takeIf(String::isNotEmpty)?.let { desc ->
            if (desc != node.text?.toString()?.trim()) {
                out.add(desc)
            }
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            if (out.size >= MAX_COLLECTED_NODES) break
            val child = node.getChild(i) ?: continue
            try {
                collectVisibleNodeTexts(child, out, depth + 1)
            } finally {
                @Suppress("DEPRECATION")
                runCatching { child.recycle() }
            }
        }
    }

    companion object {
        const val DEFAULT_THROTTLE_INTERVAL_MS = 1_500L
        const val DEFAULT_HASH_TTL_MS = 5L * 60L * 1_000L
        const val DEFAULT_MAX_HASH_CACHE_SIZE = 64
        const val MAX_EXTRACTED_CHARS = 2_000
        private const val MAX_TREE_DEPTH = 24
        private const val MAX_COLLECTED_NODES = 160
        private const val SELF_PACKAGE = "com.elderly.assistant"

        val DEFAULT_MONITORED_PACKAGES: Map<String, String> = mapOf(
            // WeChat & QQ
            "com.tencent.mm" to "微信",
            "com.tencent.mobileqq" to "QQ",
            "com.tencent.tim" to "TIM",
            // SMS / Messaging apps
            "com.android.mms" to "短信",
            "com.google.android.apps.messaging" to "信息",
            "com.samsung.android.messaging" to "信息",
            "com.huawei.messaging" to "信息",
            "com.miui.mms" to "短信",
            "com.coloros.mms" to "信息",
            "com.vivo.mms" to "信息",
            // Browsers
            "com.android.chrome" to "Chrome浏览器",
            "com.android.browser" to "浏览器",
            "com.tencent.mtt" to "QQ浏览器",
            "com.ucmobile" to "UC浏览器",
            "com.baidu.searchbox" to "百度",
            "com.quark.browser" to "夸克浏览器",
            "org.mozilla.firefox" to "Firefox浏览器",
            "com.microsoft.emmx" to "Edge浏览器",
            "com.heytap.browser" to "浏览器",
            "com.vivo.browser" to "浏览器",
            "com.huawei.browser" to "华为浏览器",
            "com.miui.browser" to "小米浏览器",
        )
    }
}
