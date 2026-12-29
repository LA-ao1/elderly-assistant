package com.elderly.assistant.core.privacy

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class SensitiveReason {
    BANKING_APP,
    PAYMENT_PASSWORD_PAGE,
    SYSTEM_LOCK_OR_PASSWORD,
    OTP_VERIFICATION_SCREEN,
}

data class SensitiveCheckResult(
    val isSensitive: Boolean,
    val reason: SensitiveReason? = null,
    val matchedRule: String? = null,
) {
    companion object {
        val SAFE = SensitiveCheckResult(isSensitive = false)
    }
}

data class CircuitBreakerState(
    val active: Boolean = false,
    val reason: SensitiveReason? = null,
    val matchedRule: String? = null,
    val packageName: String? = null,
    val activityOrClassName: String? = null,
    val updatedAtMs: Long = 0L,
)

/**
 * Global zero-capture circuit breaker (Ticket 007 / spec §1.3 #2).
 * All accessibility scrapers, screenshotters, and auto-clickers MUST query this state
 * before reading window content, taking screenshots, or dispatching gestures.
 */
class PrivacyCircuitBreaker(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val _state = MutableStateFlow(CircuitBreakerState())
    val state: StateFlow<CircuitBreakerState> = _state.asStateFlow()

    val isTripped: Boolean
        get() = _state.value.active

    fun canScrapeAccessibility(): Boolean = !isTripped

    fun canTakeScreenshot(): Boolean = !isTripped

    fun canAutoClick(): Boolean = !isTripped

    fun trip(
        reason: SensitiveReason,
        matchedRule: String?,
        packageName: String?,
        activityOrClassName: String?,
    ) {
        _state.value = CircuitBreakerState(
            active = true,
            reason = reason,
            matchedRule = matchedRule,
            packageName = packageName,
            activityOrClassName = activityOrClassName,
            updatedAtMs = clock(),
        )
    }

    fun release(packageName: String? = null, activityOrClassName: String? = null) {
        if (_state.value.active || _state.value.packageName != packageName) {
            _state.value = CircuitBreakerState(
                active = false,
                reason = null,
                matchedRule = null,
                packageName = packageName,
                activityOrClassName = activityOrClassName,
                updatedAtMs = clock(),
            )
        }
    }
}

@Serializable
data class SensitivePageConfig(
    val version: Int = 1,
    @SerialName("banking_packages") val bankingPackages: Set<String> = DEFAULT_BANKING_PACKAGES,
    @SerialName("banking_package_prefixes") val bankingPackagePrefixes: Set<String> = DEFAULT_BANKING_PREFIXES,
    @SerialName("banking_package_keywords") val bankingPackageKeywords: Set<String> = DEFAULT_BANKING_KEYWORDS,
    @SerialName("payment_activity_keywords") val paymentActivityKeywords: Set<String> = DEFAULT_PAYMENT_ACTIVITIES,
    @SerialName("payment_text_keywords") val paymentTextKeywords: Set<String> = DEFAULT_PAYMENT_TEXTS,
    @SerialName("system_lock_packages") val systemLockPackages: Set<String> = DEFAULT_SYSTEM_LOCK_PACKAGES,
    @SerialName("system_lock_activity_keywords") val systemLockActivityKeywords: Set<String> = DEFAULT_SYSTEM_LOCK_ACTIVITIES,
    @SerialName("system_lock_text_keywords") val systemLockTextKeywords: Set<String> = DEFAULT_SYSTEM_LOCK_TEXTS,
    @SerialName("otp_activity_keywords") val otpActivityKeywords: Set<String> = DEFAULT_OTP_ACTIVITIES,
    @SerialName("otp_text_keywords") val otpTextKeywords: Set<String> = DEFAULT_OTP_TEXTS,
) {
    fun mergedWithDefaults(): SensitivePageConfig = SensitivePageConfig(
        version = version,
        bankingPackages = DEFAULT_BANKING_PACKAGES + bankingPackages,
        bankingPackagePrefixes = DEFAULT_BANKING_PREFIXES + bankingPackagePrefixes,
        bankingPackageKeywords = DEFAULT_BANKING_KEYWORDS + bankingPackageKeywords,
        paymentActivityKeywords = DEFAULT_PAYMENT_ACTIVITIES + paymentActivityKeywords,
        paymentTextKeywords = DEFAULT_PAYMENT_TEXTS + paymentTextKeywords,
        systemLockPackages = DEFAULT_SYSTEM_LOCK_PACKAGES + systemLockPackages,
        systemLockActivityKeywords = DEFAULT_SYSTEM_LOCK_ACTIVITIES + systemLockActivityKeywords,
        systemLockTextKeywords = DEFAULT_SYSTEM_LOCK_TEXTS + systemLockTextKeywords,
        otpActivityKeywords = DEFAULT_OTP_ACTIVITIES + otpActivityKeywords,
        otpTextKeywords = DEFAULT_OTP_TEXTS + otpTextKeywords,
    )

    companion object {
        val DEFAULT_BANKING_PACKAGES: Set<String> = setOf(
            "com.icbc",
            "com.icbc.im",
            "com.chinamworld.main",
            "com.ccb.loongpay",
            "com.android.bankabc",
            "com.chinamworld.bocmbci",
            "cmb.pb",
            "com.cmbchina.ccd.pluto.cmbActivity",
            "com.bankcomm.Bankcomm",
            "com.yitong.mbank.psbc",
            "com.unionpay",
            "com.pingan.paces.ccms",
            "cn.com.spdb.mobilebank.per",
            "com.ecitic.bank.mobile",
            "cn.com.cmbc.newmbank",
            "com.cebbank.mobile.cemb",
            "com.hxb.mobile.client",
            "com.cib.cibmb",
            "com.cgbchina.xpt",
            "com.mybank.android.phone",
            "com.webank.wemoney",
        )

        val DEFAULT_BANKING_PREFIXES: Set<String> = setOf(
            "com.icbc.",
            "com.ccb.",
            "com.boc.",
            "com.cmbchina.",
            "com.bankcomm.",
            "com.unionpay.",
            "com.cebbank.",
            "com.cib.",
            "cn.com.spdb.",
            "cn.com.cmbc.",
            "com.pingan.bank",
        )

        val DEFAULT_BANKING_KEYWORDS: Set<String> = setOf(
            "mobilebank",
            "mbank",
            "ebank",
            "bankabc",
            "unionpay",
        )

        val DEFAULT_PAYMENT_ACTIVITIES: Set<String> = setOf(
            "WalletPayUI",
            "RemittanceUI",
            "WalletPayPwdUI",
            "WalletCheckPwdUI",
            "WalletPwdConfirmUI",
            "WalletBalanceFetchPwdUI",
            "WalletBindCard",
            "LuckMoneyPayUI",
            "MspAppActivity",
            "H5PayActivity",
            "CashierActivity",
            "FlyBirdWindowActivity",
            "PayPwd",
            "PayPassword",
            "SafeKeyboard",
            "SecurityKeyboard",
            "PasswordKeyboard",
            "TransferConfirm",
            "PaymentConfirm",
        )

        val DEFAULT_PAYMENT_TEXTS: Set<String> = setOf(
            "请输入支付密码",
            "输入支付密码",
            "请输入6位支付密码",
            "确认支付密码",
            "安全键盘",
            "微信支付安全键盘",
            "支付宝安全键盘",
            "指纹支付",
            "面容支付",
        )

        val DEFAULT_SYSTEM_LOCK_PACKAGES: Set<String> = setOf(
            "com.android.keychain",
            "com.android.credentialmanager",
        )

        val DEFAULT_SYSTEM_LOCK_ACTIVITIES: Set<String> = setOf(
            "ChooseLockPassword",
            "ChooseLockPattern",
            "ChooseLockPin",
            "ConfirmLockPassword",
            "ConfirmLockPattern",
            "ConfirmDeviceCredential",
            "BiometricEnroll",
            "FingerprintEnroll",
            "KeyguardBouncer",
            "StatusBarKeyguard",
            "LockScreenPassword",
            "CredentialStorage",
        )

        val DEFAULT_SYSTEM_LOCK_TEXTS: Set<String> = setOf(
            "输入锁屏密码",
            "设置锁屏密码",
            "验证锁屏密码",
            "输入PIN码",
            "绘制解锁图案",
        )

        val DEFAULT_OTP_ACTIVITIES: Set<String> = setOf(
            "SmsVerifyCode",
            "OtpVerifyActivity",
            "VerifyCodeActivity",
            "AuthCodeActivity",
            "CaptchaVerifyActivity",
        )

        val DEFAULT_OTP_TEXTS: Set<String> = setOf(
            "请输入短信验证码",
            "输入短信验证码",
            "输入手机验证码",
            "请输入动态密码",
            "请输入6位验证码",
            "请输入4位验证码",
        )
    }
}

/**
 * Evaluates foreground app package, activity/window class, and visible UI texts against
 * the sensitive page blocklist and updates [PrivacyCircuitBreaker] accordingly.
 */
class SensitivePageGuard(
    config: SensitivePageConfig = SensitivePageConfig(),
    private val circuitBreaker: PrivacyCircuitBreaker = PrivacyCircuitBreaker(),
) {
    private val effectiveConfig: SensitivePageConfig = config.mergedWithDefaults()

    private val bankingPackagesLower = effectiveConfig.bankingPackages.map { it.lowercase() }.toSet()
    private val bankingPrefixesLower = effectiveConfig.bankingPackagePrefixes.map { it.lowercase() }
    private val bankingKeywordsLower = effectiveConfig.bankingPackageKeywords.map { it.lowercase() }
    private val paymentActivitiesLower = effectiveConfig.paymentActivityKeywords.map { it.lowercase() }
    private val paymentTextsLower = effectiveConfig.paymentTextKeywords.map { it.lowercase() }
    private val systemLockPackagesLower = effectiveConfig.systemLockPackages.map { it.lowercase() }.toSet()
    private val systemLockActivitiesLower = effectiveConfig.systemLockActivityKeywords.map { it.lowercase() }
    private val systemLockTextsLower = effectiveConfig.systemLockTextKeywords.map { it.lowercase() }
    private val otpActivitiesLower = effectiveConfig.otpActivityKeywords.map { it.lowercase() }
    private val otpTextsLower = effectiveConfig.otpTextKeywords.map { it.lowercase() }

    val breaker: PrivacyCircuitBreaker
        get() = circuitBreaker

    /**
     * Pure check without mutating circuit breaker state.
     */
    fun evaluate(
        packageName: String?,
        activityOrClassName: String? = null,
        visibleTexts: Collection<String> = emptyList(),
    ): SensitiveCheckResult {
        val pkg = packageName?.trim()?.lowercase().orEmpty()
        val cls = activityOrClassName?.trim()?.lowercase().orEmpty()
        val normalizedTexts = visibleTexts.mapNotNull { it.trim().takeIf(String::isNotEmpty)?.lowercase() }

        // 1. Banking apps
        if (pkg.isNotEmpty()) {
            if (pkg in bankingPackagesLower) {
                return SensitiveCheckResult(true, SensitiveReason.BANKING_APP, "pkg:$pkg")
            }
            bankingPrefixesLower.firstOrNull { pkg.startsWith(it) }?.let { prefix ->
                return SensitiveCheckResult(true, SensitiveReason.BANKING_APP, "prefix:$prefix")
            }
            bankingKeywordsLower.firstOrNull { pkg.contains(it) }?.let { kw ->
                return SensitiveCheckResult(true, SensitiveReason.BANKING_APP, "pkg_kw:$kw")
            }
        }

        // 2. Payment password / cashier pages (including WeChat WalletPayUI / RemittanceUI & Alipay pay)
        if (cls.isNotEmpty()) {
            paymentActivitiesLower.firstOrNull { cls.contains(it) }?.let { kw ->
                return SensitiveCheckResult(true, SensitiveReason.PAYMENT_PASSWORD_PAGE, "cls:$kw")
            }
        }
        for (text in normalizedTexts) {
            paymentTextsLower.firstOrNull { text.contains(it) }?.let { kw ->
                return SensitiveCheckResult(true, SensitiveReason.PAYMENT_PASSWORD_PAGE, "text:$kw")
            }
        }

        // 3. System password / lockscreen / credential pages
        if (pkg in systemLockPackagesLower) {
            return SensitiveCheckResult(true, SensitiveReason.SYSTEM_LOCK_OR_PASSWORD, "sys_pkg:$pkg")
        }
        if (cls.isNotEmpty()) {
            systemLockActivitiesLower.firstOrNull { cls.contains(it) }?.let { kw ->
                return SensitiveCheckResult(true, SensitiveReason.SYSTEM_LOCK_OR_PASSWORD, "sys_cls:$kw")
            }
            if ((pkg == "com.android.settings" || pkg == "com.android.systemui") &&
                (cls.contains("password") || cls.contains("lockscreen") || cls.contains("keyguard") || cls.contains("biometric"))
            ) {
                return SensitiveCheckResult(true, SensitiveReason.SYSTEM_LOCK_OR_PASSWORD, "sys_settings:$cls")
            }
        }
        for (text in normalizedTexts) {
            systemLockTextsLower.firstOrNull { text.contains(it) }?.let { kw ->
                return SensitiveCheckResult(true, SensitiveReason.SYSTEM_LOCK_OR_PASSWORD, "sys_text:$kw")
            }
        }

        // 4. OTP / Verification code input screens
        if (cls.isNotEmpty()) {
            otpActivitiesLower.firstOrNull { cls.contains(it) }?.let { kw ->
                return SensitiveCheckResult(true, SensitiveReason.OTP_VERIFICATION_SCREEN, "otp_cls:$kw")
            }
        }
        for (text in normalizedTexts) {
            otpTextsLower.firstOrNull { text.contains(it) }?.let { kw ->
                return SensitiveCheckResult(true, SensitiveReason.OTP_VERIFICATION_SCREEN, "otp_text:$kw")
            }
        }

        return SensitiveCheckResult.SAFE
    }

    /**
     * Evaluates the current screen and updates the global [PrivacyCircuitBreaker].
     * When sensitive, immediately halts accessibility scraping, screenshots, and auto-click.
     */
    fun inspectAndUpdateCircuitBreaker(
        packageName: String?,
        activityOrClassName: String? = null,
        visibleTexts: Collection<String> = emptyList(),
    ): SensitiveCheckResult {
        val result = evaluate(packageName, activityOrClassName, visibleTexts)
        if (result.isSensitive && result.reason != null) {
            circuitBreaker.trip(
                reason = result.reason,
                matchedRule = result.matchedRule,
                packageName = packageName,
                activityOrClassName = activityOrClassName,
            )
        } else {
            circuitBreaker.release(
                packageName = packageName,
                activityOrClassName = activityOrClassName,
            )
        }
        return result
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private const val ASSET_PATH = "privacy/sensitive_pages.json"

        fun fromAssets(
            context: Context,
            circuitBreaker: PrivacyCircuitBreaker = PrivacyCircuitBreaker(),
        ): SensitivePageGuard {
            val config = runCatching {
                context.assets.open(ASSET_PATH).bufferedReader().use { reader ->
                    json.decodeFromString<SensitivePageConfig>(reader.readText())
                }
            }.getOrDefault(SensitivePageConfig())
            return SensitivePageGuard(config = config, circuitBreaker = circuitBreaker)
        }
    }
}
