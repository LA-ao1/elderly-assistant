package com.elderly.assistant.fraud

import android.content.Context
import com.elderly.assistant.core.network.ApiResult
import com.elderly.assistant.core.network.ElderlyApiService
import com.elderly.assistant.core.network.FraudRulesPayloadDto
import com.elderly.assistant.core.network.safeApiCall
import com.elderly.assistant.core.storage.SessionStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

enum class FraudRuleSource {
    EMBEDDED_FALLBACK,
    BUNDLED_ASSET,
    LOCAL_CACHE,
    REMOTE_HOT_UPDATE,
}

data class FraudRuleStatus(
    val version: Int,
    val updatedAt: String? = null,
    val source: FraudRuleSource = FraudRuleSource.EMBEDDED_FALLBACK,
    val lastSyncAtMs: Long? = null,
)

/**
 * Manages fraud rule loading, SHA-256 verified hot-update, atomic file persistence,
 * and 6-hour periodic refresh (Ticket 020, spec §3.5.3 & §5.2).
 */
class FraudRuleRepository(
    private val cacheFile: File,
    private val bundledAssetReader: () -> String?,
    private val ruleEngine: LocalFraudRuleEngine,
    private val apiService: ElderlyApiService,
    private val sessionStore: SessionStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val syncMutex = Mutex()

    @Volatile
    private var lastSyncSuccessMs: Long = 0L

    @Volatile
    private var periodicJob: Job? = null

    private val _ruleStatus = MutableStateFlow(
        FraudRuleStatus(
            version = ruleEngine.currentVersion,
            updatedAt = ruleEngine.currentRules.updatedAt,
            source = FraudRuleSource.EMBEDDED_FALLBACK,
        ),
    )
    val ruleStatus: StateFlow<FraudRuleStatus> = _ruleStatus.asStateFlow()

    /**
     * Loads rules with strict precedence:
     * 1. Valid local cache file (`cacheFile`)
     * 2. Bundled asset `assets/rules/default_fraud_rules.json`
     * 3. Embedded fallback defaults
     */
    fun loadInitialRules(): FraudRulesPayloadDto {
        val cached = readAndValidateFile(cacheFile)
        if (cached != null) {
            applyLoadedRules(cached, FraudRuleSource.LOCAL_CACHE)
            return cached
        }

        val assetJson = runCatching { bundledAssetReader() }.getOrNull()
        val fromAsset = assetJson?.let(::parseAndValidateRulesJson)
        if (fromAsset != null) {
            applyLoadedRules(fromAsset, FraudRuleSource.BUNDLED_ASSET)
            return fromAsset
        }

        val fallback = LocalFraudRuleEngine.DEFAULT_EMBEDDED_RULES
        applyLoadedRules(fallback, FraudRuleSource.EMBEDDED_FALLBACK)
        return fallback
    }

    /**
     * Fetches latest rules via `GET /api/v1/rules/latest?version=`.
     * Validates schema, regex compilation, and SHA-256 digest before atomically
     * persisting to disk and hot-reloading [LocalFraudRuleEngine].
     * Any validation or I/O error preserves the previously active rules untouched.
     */
    suspend fun syncLatestRules(force: Boolean = false): Boolean = syncMutex.withLock {
        val now = clock()
        if (!force && lastSyncSuccessMs > 0L && (now - lastSyncSuccessMs) < REFRESH_INTERVAL_MS) {
            return@withLock false
        }

        val currentVersion = ruleEngine.currentVersion
        val apiResult = withContext(ioDispatcher) {
            safeApiCall { apiService.getLatestRules(currentVersion) }
        }

        val response = when (apiResult) {
            is ApiResult.Success -> apiResult.data
            is ApiResult.ApiError,
            is ApiResult.NetworkError,
            -> return@withLock false
        }

        if (!response.hasUpdate) {
            lastSyncSuccessMs = clock()
            _ruleStatus.value = _ruleStatus.value.copy(lastSyncAtMs = lastSyncSuccessMs)
            return@withLock false
        }

        val candidateRules = response.rules ?: return@withLock false
        val expectedSha256 = response.sha256?.trim()?.lowercase().orEmpty()
        if (!SHA256_HEX_REGEX.matches(expectedSha256)) {
            return@withLock false
        }

        if (candidateRules.version != response.version || candidateRules.version <= currentVersion) {
            return@withLock false
        }

        if (!isValidSchema(candidateRules)) {
            return@withLock false
        }

        val canonicalJson = serializeCanonical(candidateRules)
        val actualSha256 = computeSha256Hex(canonicalJson)
        if (actualSha256 != expectedSha256) {
            return@withLock false
        }

        val written = withContext(ioDispatcher) {
            atomicWriteUtf8(cacheFile, canonicalJson)
        }
        if (!written) {
            return@withLock false
        }

        lastSyncSuccessMs = clock()
        applyLoadedRules(
            rules = candidateRules,
            source = FraudRuleSource.REMOTE_HOT_UPDATE,
            syncTimestampMs = lastSyncSuccessMs,
        )
        return@withLock true
    }

    /**
     * Starts startup sync + 6-hour periodic refresh on [scope].
     */
    fun startPeriodicRefresh(
        scope: CoroutineScope,
        shouldAttemptNetworkSync: () -> Boolean = { !sessionStore.activeAuthToken().isNullOrBlank() },
    ) {
        stopPeriodicRefresh()
        periodicJob = scope.launch(ioDispatcher) {
            if (shouldAttemptNetworkSync()) {
                runCatching { syncLatestRules(force = true) }
            }
            while (isActive) {
                delay(REFRESH_INTERVAL_MS)
                if (shouldAttemptNetworkSync()) {
                    runCatching { syncLatestRules(force = true) }
                }
            }
        }
    }

    fun stopPeriodicRefresh() {
        periodicJob?.cancel()
        periodicJob = null
    }

    private fun applyLoadedRules(
        rules: FraudRulesPayloadDto,
        source: FraudRuleSource,
        syncTimestampMs: Long? = _ruleStatus.value.lastSyncAtMs,
    ) {
        ruleEngine.updateRules(rules)
        sessionStore.currentRuleVersion = rules.version
        _ruleStatus.value = FraudRuleStatus(
            version = rules.version,
            updatedAt = rules.updatedAt,
            source = source,
            lastSyncAtMs = syncTimestampMs,
        )
    }

    private fun readAndValidateFile(file: File): FraudRulesPayloadDto? {
        if (!file.exists() || !file.isFile) return null
        val content = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return parseAndValidateRulesJson(content)
    }

    private fun parseAndValidateRulesJson(rawJson: String): FraudRulesPayloadDto? {
        val parsed = runCatching {
            canonicalJsonCodec.decodeFromString(FraudRulesPayloadDto.serializer(), rawJson)
        }.getOrNull() ?: return null
        return parsed.takeIf(::isValidSchema)
    }

    private fun atomicWriteUtf8(target: File, content: String): Boolean {
        val parent = target.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return false
        }
        val tempFile = File(
            parent ?: target.absoluteFile.parentFile,
            "${target.name}.tmp.${System.nanoTime()}",
        )
        return try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tempFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            true
        } catch (_: Throwable) {
            runCatching { tempFile.delete() }
            false
        }
    }

    companion object {
        const val ASSET_PATH = "rules/default_fraud_rules.json"
        const val CACHE_DIR_NAME = "fraud_rules"
        const val CACHE_FILE_NAME = "fraud_rules_active.json"
        const val REFRESH_INTERVAL_MS = 6L * 60L * 60L * 1000L // 6 hours

        private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")

        /**
         * Canonical JSON format matching Node.js `JSON.stringify(FraudRulesPayload)` field order
         * and defaults so SHA-256 verification matches the backend byte-for-byte.
         */
        val canonicalJsonCodec: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

        fun serializeCanonical(rules: FraudRulesPayloadDto): String =
            canonicalJsonCodec.encodeToString(FraudRulesPayloadDto.serializer(), rules)

        fun computeSha256Hex(content: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(content.toByteArray(Charsets.UTF_8))
            return buildString(digest.size * 2) {
                for (byte in digest) {
                    val unsigned = byte.toInt() and 0xFF
                    append(HEX_CHARS[unsigned ushr 4])
                    append(HEX_CHARS[unsigned and 0x0F])
                }
            }
        }

        fun computeRulesSha256(rules: FraudRulesPayloadDto): String =
            computeSha256Hex(serializeCanonical(rules))

        fun isValidSchema(rules: FraudRulesPayloadDto): Boolean {
            if (rules.version < 1) return false
            if (rules.blockedPhonePrefixes.any { it.isBlank() }) return false
            if (rules.blockedPhones.any { it.isBlank() }) return false

            for (rule in rules.keywordRules) {
                if (rule.id.isBlank() || rule.pattern.isBlank() || rule.category.isBlank()) {
                    return false
                }
                if (rule.score !in 1..100) return false
                if (runCatching { Regex(rule.pattern, RegexOption.IGNORE_CASE) }.isFailure) {
                    return false
                }
            }

            for (urlPattern in rules.urlPatterns) {
                if (urlPattern.isBlank()) return false
                if (runCatching { Regex(urlPattern, RegexOption.IGNORE_CASE) }.isFailure) {
                    return false
                }
            }

            return true
        }

        fun defaultCacheFile(context: Context): File =
            File(File(context.filesDir, CACHE_DIR_NAME), CACHE_FILE_NAME)

        fun readBundledAsset(context: Context): String? = runCatching {
            context.assets.open(ASSET_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()

        private val HEX_CHARS = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
        )
    }
}
