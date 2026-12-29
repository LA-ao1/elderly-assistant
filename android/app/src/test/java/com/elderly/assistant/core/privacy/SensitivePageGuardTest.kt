package com.elderly.assistant.core.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitivePageGuardTest {

    private fun createGuard(): SensitivePageGuard = SensitivePageGuard()

    @Test
    fun `halts all capture on banking apps`() {
        val guard = createGuard()
        val bankingApps = listOf(
            "com.icbc",
            "com.chinamworld.main",
            "com.android.bankabc",
            "com.unionpay",
            "com.cmbchina.ccd.pluto.cmbActivity",
            "cn.example.mobilebank.client",
        )

        for (pkg in bankingApps) {
            val result = guard.inspectAndUpdateCircuitBreaker(packageName = pkg)
            assertTrue("Expected banking app $pkg to trip guard", result.isSensitive)
            assertEquals(SensitiveReason.BANKING_APP, result.reason)
            assertFalse(guard.breaker.canScrapeAccessibility())
            assertFalse(guard.breaker.canTakeScreenshot())
            assertFalse(guard.breaker.canAutoClick())
        }
    }

    @Test
    fun `halts all capture on WeChat and Alipay payment password pages`() {
        val guard = createGuard()

        val wechatPay = guard.inspectAndUpdateCircuitBreaker(
            packageName = "com.tencent.mm",
            activityOrClassName = "com.tencent.mm.plugin.wallet.pay.ui.WalletPayUI",
        )
        assertTrue(wechatPay.isSensitive)
        assertEquals(SensitiveReason.PAYMENT_PASSWORD_PAGE, wechatPay.reason)
        assertFalse(guard.breaker.canScrapeAccessibility())
        assertFalse(guard.breaker.canTakeScreenshot())
        assertFalse(guard.breaker.canAutoClick())

        val wechatRemittance = guard.evaluate(
            packageName = "com.tencent.mm",
            activityOrClassName = "com.tencent.mm.plugin.remittance.ui.RemittanceUI",
        )
        assertTrue(wechatRemittance.isSensitive)
        assertEquals(SensitiveReason.PAYMENT_PASSWORD_PAGE, wechatRemittance.reason)

        val alipayPay = guard.evaluate(
            packageName = "com.eg.android.AlipayGphone",
            activityOrClassName = "com.alipay.android.msp.ui.views.MspAppActivity",
        )
        assertTrue(alipayPay.isSensitive)
        assertEquals(SensitiveReason.PAYMENT_PASSWORD_PAGE, alipayPay.reason)

        val textSignal = guard.evaluate(
            packageName = "com.tencent.mm",
            activityOrClassName = "android.app.Dialog",
            visibleTexts = listOf("微信支付", "请输入支付密码"),
        )
        assertTrue(textSignal.isSensitive)
        assertEquals(SensitiveReason.PAYMENT_PASSWORD_PAGE, textSignal.reason)
    }

    @Test
    fun `halts all capture on system lockscreen and password settings`() {
        val guard = createGuard()

        val lockSettings = guard.inspectAndUpdateCircuitBreaker(
            packageName = "com.android.settings",
            activityOrClassName = "com.android.settings.password.ChooseLockPassword",
        )
        assertTrue(lockSettings.isSensitive)
        assertEquals(SensitiveReason.SYSTEM_LOCK_OR_PASSWORD, lockSettings.reason)
        assertTrue(guard.breaker.isTripped)

        val keyguard = guard.evaluate(
            packageName = "com.android.systemui",
            activityOrClassName = "com.android.keyguard.KeyguardBouncer",
        )
        assertTrue(keyguard.isSensitive)
        assertEquals(SensitiveReason.SYSTEM_LOCK_OR_PASSWORD, keyguard.reason)
    }

    @Test
    fun `halts all capture on OTP verification code screens`() {
        val guard = createGuard()

        val otpScreen = guard.inspectAndUpdateCircuitBreaker(
            packageName = "com.example.shop",
            activityOrClassName = "com.example.shop.SmsVerifyCodeActivity",
        )
        assertTrue(otpScreen.isSensitive)
        assertEquals(SensitiveReason.OTP_VERIFICATION_SCREEN, otpScreen.reason)
        assertFalse(guard.breaker.canTakeScreenshot())

        val otpText = guard.evaluate(
            packageName = "com.example.shop",
            activityOrClassName = "com.example.shop.LoginActivity",
            visibleTexts = listOf("安全校验", "请输入短信验证码"),
        )
        assertTrue(otpText.isSensitive)
        assertEquals(SensitiveReason.OTP_VERIFICATION_SCREEN, otpText.reason)
    }

    @Test
    fun `allows normal WeChat chat and releases circuit breaker after leaving sensitive page`() {
        val guard = createGuard()

        // First enter sensitive payment page
        guard.inspectAndUpdateCircuitBreaker(
            packageName = "com.tencent.mm",
            activityOrClassName = "com.tencent.mm.plugin.wallet.pay.ui.WalletPayUI",
        )
        assertTrue(guard.breaker.isTripped)

        // Then return to normal WeChat chat screen
        val normal = guard.inspectAndUpdateCircuitBreaker(
            packageName = "com.tencent.mm",
            activityOrClassName = "com.tencent.mm.ui.LauncherUI",
            visibleTexts = listOf("微信", "家庭群"),
        )
        assertFalse(normal.isSensitive)
        assertFalse(guard.breaker.isTripped)
        assertTrue(guard.breaker.canScrapeAccessibility())
        assertTrue(guard.breaker.canTakeScreenshot())
        assertTrue(guard.breaker.canAutoClick())
    }
}
