package com.elderly.assistant.core.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextRedactorTest {

    private val redactor = TextRedactor()

    @Test
    fun `redacts Chinese mobile numbers in plain and formatted variants`() {
        val samples = listOf(
            "请联系 13812345678 领取补贴",
            "电话：+86 139-8765-4321 马上回拨",
            "号码86 150 1111 2222转账",
            "手机18900001111",
        )
        for (sample in samples) {
            val redacted = redactor.redact(sample)
            assertTrue("Expected mobile placeholder in: $redacted", redacted.contains(TextRedactor.PLACEHOLDER_MOBILE))
            assertFalse("Raw mobile leaked in: $redacted", Regex("""1[3-9]\d{9}""").containsMatchIn(redacted))
        }
    }

    @Test
    fun `redacts 18-digit Chinese ID numbers including trailing X and x`() {
        val idUpper = "身份证号11010119550101123X请核对"
        val idLower = "证件号：31010419601231987x"
        val idNumeric = "440301200005158888是我的号码"

        val r1 = redactor.redact(idUpper)
        val r2 = redactor.redact(idLower)
        val r3 = redactor.redact(idNumeric)

        assertEquals("身份证号${TextRedactor.PLACEHOLDER_ID_CARD}请核对", r1)
        assertEquals("证件号：${TextRedactor.PLACEHOLDER_ID_CARD}", r2)
        assertEquals("${TextRedactor.PLACEHOLDER_ID_CARD}是我的号码", r3)
    }

    @Test
    fun `redacts 16 to 19 digit bank card numbers contiguous and spaced`() {
        val card19 = "请把钱转入6222020200012345678安全账户"
        val card16Spaced = "银行卡 6214 8301 2345 6789 核验"
        val card16Hyphen = "卡号6228-4800-1234-5678"

        val r1 = redactor.redact(card19)
        val r2 = redactor.redact(card16Spaced)
        val r3 = redactor.redact(card16Hyphen)

        assertTrue(r1.contains(TextRedactor.PLACEHOLDER_BANK_CARD))
        assertFalse(r1.contains("62220202"))
        assertTrue(r1.contains("安全账户"))

        assertTrue(r2.contains(TextRedactor.PLACEHOLDER_BANK_CARD))
        assertFalse(r2.contains("6214"))

        assertTrue(r3.contains(TextRedactor.PLACEHOLDER_BANK_CARD))
        assertFalse(r3.contains("6228"))
    }

    @Test
    fun `redacts 4 to 6 digit OTP verification codes before and after keywords`() {
        val cases = listOf(
            "【某某银行】您的短信验证码：849201，请勿告知他人" to "849201",
            "登录验证码为 4829，5分钟内有效" to "4829",
            "Verification code: 90812" to "90812",
            "654321（验证码），切勿泄露" to "654321",
            "您的动态密码是 112233，请确认" to "112233",
        )

        for ((input, rawOtp) in cases) {
            val redacted = redactor.redact(input)
            assertTrue("Expected OTP placeholder in: $redacted", redacted.contains(TextRedactor.PLACEHOLDER_OTP))
            assertFalse("Raw OTP '$rawOtp' leaked in: $redacted", redacted.contains(rawOtp))
        }
    }

    @Test
    fun `redacts all four PII types together while preserving fraud detection semantics`() {
        val raw = "公检法通知：您涉嫌洗钱，请立即开启屏幕共享，核对身份证11010119550101123X，" +
            "将资金转入安全账户6222020200012345678，联系13812345678，并把验证码：849201发给警官。"

        val redacted = redactor.redact(raw)

        // Zero leakage check
        assertFalse(redacted.contains("11010119550101123X"))
        assertFalse(redacted.contains("6222020200012345678"))
        assertFalse(redacted.contains("13812345678"))
        assertFalse(redacted.contains("849201"))

        // All 4 redaction placeholders present
        assertTrue(redacted.contains(TextRedactor.PLACEHOLDER_ID_CARD))
        assertTrue(redacted.contains(TextRedactor.PLACEHOLDER_BANK_CARD))
        assertTrue(redacted.contains(TextRedactor.PLACEHOLDER_MOBILE))
        assertTrue(redacted.contains(TextRedactor.PLACEHOLDER_OTP))

        // Fraud keywords preserved for downstream LLM review
        assertTrue(redacted.contains("公检法"))
        assertTrue(redacted.contains("涉嫌洗钱"))
        assertTrue(redacted.contains("屏幕共享"))
        assertTrue(redacted.contains("安全账户"))
    }

    @Test
    fun `does not corrupt normal amounts dates or non-PII text`() {
        val benign = "本月电费235元，2026年12月5日到期，请按时缴纳。"
        assertEquals(benign, redactor.redact(benign))
        assertFalse(redactor.containsSensitiveData(benign))
    }

    @Test
    fun `handles empty string safely`() {
        assertEquals("", redactor.redact(""))
        assertFalse(redactor.containsSensitiveData(""))
    }
}
