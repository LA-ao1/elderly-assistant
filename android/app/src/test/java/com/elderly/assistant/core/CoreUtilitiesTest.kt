package com.elderly.assistant.core

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elderly.assistant.core.storage.BillType
import com.elderly.assistant.core.storage.InMemorySessionStore
import com.elderly.assistant.core.storage.OfflineAlertRecord
import com.elderly.assistant.core.storage.UserRole
import com.elderly.assistant.core.ui.ClickDebouncer
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderTypography
import com.elderly.assistant.core.ui.QrCodeHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreUtilitiesTest {

    @Test
    fun `session store tracks ads blocked delta, bill accounts, and offline alert queue`() {
        val store = InMemorySessionStore()
        store.role = UserRole.ELDER
        store.elderDeviceToken = "tok_e"
        store.familyToken = "tok_f"

        assertEquals("tok_e", store.activeAuthToken())
        store.role = UserRole.FAMILY
        assertEquals("tok_f", store.activeAuthToken())

        store.incrementAdsBlocked(2)
        store.incrementAdsBlocked(3)
        assertEquals(5, store.adsBlockedCount)
        assertEquals(5, store.consumePendingAdsBlockedDelta())
        assertEquals(0, store.consumePendingAdsBlockedDelta())
        assertEquals(5, store.adsBlockedCount)

        store.saveCachedBillAccount(BillType.ELECTRICITY, "100200300")
        store.saveCachedBillAccount(BillType.WATER, "555666")
        assertEquals("100200300", store.getCachedBillAccount(BillType.ELECTRICITY))
        assertEquals("555666", store.getCachedBillAccount(BillType.WATER))
        assertNull(store.getCachedBillAccount(BillType.GAS))

        val alert = OfflineAlertRecord(
            id = "off_1",
            channel = "SMS",
            sourceApp = "短信",
            riskLevel = "HIGH",
            category = "冒充公检法",
            summary = "已脱敏摘要",
            createdAt = 123456L,
        )
        store.enqueueOfflineAlert(alert)
        store.enqueueOfflineAlert(alert) // deduplicated by id
        assertEquals(1, store.getOfflineAlertQueue().size)
        store.removeOfflineAlerts(setOf("off_1"))
        assertTrue(store.getOfflineAlertQueue().isEmpty())
    }

    @Test
    fun `click debouncer blocks taps within 600ms and accepts taps at or after 600ms`() {
        var now = 1000L
        val debouncer = ClickDebouncer(debounceMillis = ElderDimens.DEBOUNCE_MILLIS, clock = { now })

        assertTrue(debouncer.tryAcquire())
        now = 1200L
        assertFalse(debouncer.tryAcquire())
        now = 1599L
        assertFalse(debouncer.tryAcquire())
        now = 1600L
        assertTrue(debouncer.tryAcquire())
    }

    @Test
    fun `QrCodeHelper extracts 6-char bind code from raw, json, and uri payloads`() {
        assertEquals("A1B2C3", QrCodeHelper.extractBindCode("a1b2c3"))
        assertEquals("889900", QrCodeHelper.extractBindCode("""{"code":"889900","family":"张阿姨家"}"""))
        assertEquals("ZX9876", QrCodeHelper.extractBindCode("elderly://bind?code=zx9876&v=1"))
        assertNull(QrCodeHelper.extractBindCode("invalid"))
        assertNull(QrCodeHelper.extractBindCode(""))
    }

    @Test
    fun `elder design tokens satisfy spec 3_2_1 hard accessibility thresholds`() {
        assertTrue(ElderTypography.bodyMedium.fontSize >= 20.sp)
        assertTrue(ElderTypography.bodyLarge.fontSize >= 20.sp)
        assertTrue(ElderTypography.labelLarge.fontSize >= 26.sp)
        assertTrue(ElderTypography.headlineMedium.fontSize >= 30.sp)
        assertTrue(ElderTypography.headlineLarge.fontSize >= 30.sp)
        assertTrue(ElderTypography.labelSmall.fontSize >= 16.sp)

        assertTrue(ElderDimens.MinTouchTarget >= 64.dp)
        assertTrue(ElderDimens.MinButtonSpacing >= 12.dp)
        assertEquals(600L, ElderDimens.DEBOUNCE_MILLIS)

        assertEquals(Color(0xFFD32F2F), ElderColors.AlertRed)
        assertEquals(Color(0xFFFF6D00), ElderColors.GuideOrange)
        assertEquals(Color(0xFFFFD600), ElderColors.GuideYellow)
    }
}
