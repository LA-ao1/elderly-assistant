package com.elderly.assistant.core.privacy

/**
 * Pre-upload PII regex redactor (Ticket 007 / spec §1.3 #3).
 *
 * Replaces 4 sensitive data classes before any text leaves the device for cloud fraud review
 * or SoM vision guidance, while preserving fraud-detection keywords and sentence semantics:
 * 1. Chinese 18-digit resident ID numbers (18 digits, last char digit or X/x)
 * 2. Bank card numbers (16 to 19 digits, contiguous or space/hyphen grouped)
 * 3. Chinese mobile phone numbers (11 digits 1[3-9]xxxxxxxxx, optional +86/86 prefix & separators)
 * 4. 4-6 digit verification / OTP codes paired with verification code keywords
 */
class TextRedactor {

    fun redact(input: String): String {
        if (input.isEmpty()) return input

        var result = input
        // Order matters: longest digit sequences first so substrings of IDs/cards never leak
        // or get partially redacted as mobile numbers.
        result = ID_CARD_REGEX.replace(result, PLACEHOLDER_ID_CARD)
        result = BANK_CARD_REGEX.replace(result) { match ->
            val digitsOnly = match.value.filter(Char::isDigit)
            if (digitsOnly.length in 16..19) {
                PLACEHOLDER_BANK_CARD
            } else {
                match.value
            }
        }
        result = MOBILE_REGEX.replace(result, PLACEHOLDER_MOBILE)
        result = OTP_AFTER_KEYWORD_REGEX.replace(result) { match ->
            val prefix = match.groupValues[1]
            "$prefix$PLACEHOLDER_OTP"
        }
        result = OTP_BEFORE_KEYWORD_REGEX.replace(result) { match ->
            val suffix = match.groupValues[2]
            "$PLACEHOLDER_OTP$suffix"
        }
        return result
    }

    fun redactAll(inputs: List<String>): List<String> = inputs.map(::redact)

    fun containsSensitiveData(input: String): Boolean {
        if (input.isEmpty()) return false
        return redact(input) != input
    }

    companion object {
        const val PLACEHOLDER_ID_CARD = "[身份证号已脱敏]"
        const val PLACEHOLDER_BANK_CARD = "[银行卡号已脱敏]"
        const val PLACEHOLDER_MOBILE = "[手机号已脱敏]"
        const val PLACEHOLDER_OTP = "[验证码已脱敏]"

        // 18-digit Chinese Citizen ID: 6-digit region + YYYYMMDD (1900-2099) + 3-digit seq + checksum [0-9Xx]
        private val ID_CARD_REGEX = Regex(
            pattern = """(?<![0-9A-Za-z])[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dXx](?![0-9A-Za-z])"""
        )

        // 16-19 digit bank card numbers (contiguous or separated by single spaces/hyphens)
        private val BANK_CARD_REGEX = Regex(
            pattern = """(?<!\d)(?:\d[ -]?){15,18}\d(?!\d)"""
        )

        // Chinese 11-digit mobile numbers with optional +86/86 prefix and optional space/hyphen separators
        private val MOBILE_REGEX = Regex(
            pattern = """(?<!\d)(?:\+?86[\s-]?)?1[3-9]\d[\s-]?\d{4}[\s-]?\d{4}(?!\d)"""
        )

        // 4-6 digit verification code following a keyword, e.g., "验证码：123456", "您的短信验证码为 4829", "OTP: 890123"
        private val OTP_AFTER_KEYWORD_REGEX = Regex(
            pattern = """((?:短信验证码|手机验证码|登录验证码|支付验证码|交易验证码|动态密码|动态口令|验证码|校验码|动态码|确认码|安全码|认证码|随机码|口令|OTP|otp|verification\s*code|verify\s*code|auth\s*code)[\s:：为是,，()（）【】\[\]]{0,8})(\d{4,6})(?!\d)""",
            option = RegexOption.IGNORE_CASE,
        )

        // 4-6 digit verification code preceding a keyword, e.g., "123456（验证码）", "884210 是您的登录验证码"
        private val OTP_BEFORE_KEYWORD_REGEX = Regex(
            pattern = """(?<!\d)(\d{4,6})([\s:：,，()（）【】\[\]是为您本次的]{0,10}(?:短信验证码|手机验证码|登录验证码|支付验证码|交易验证码|动态密码|动态口令|验证码|校验码|动态码|确认码|安全码|认证码))""",
            option = RegexOption.IGNORE_CASE,
        )
    }
}
