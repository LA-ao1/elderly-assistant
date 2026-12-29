package com.elderly.assistant.elder

import com.elderly.assistant.core.network.BillOrderDto
import com.elderly.assistant.core.network.NewsItemDto
import com.elderly.assistant.core.storage.BillType
import com.elderly.assistant.core.storage.InMemorySessionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElderBillsAndPinTest {

    @Test
    fun billAmountParser_validatesExactCentConversionAndBounds() {
        assertEquals(1, BillAmountParser.parseYuanToCents("0.01"))
        assertEquals(10, BillAmountParser.parseYuanToCents("0.1"))
        assertEquals(100, BillAmountParser.parseYuanToCents("1"))
        assertEquals(8_850, BillAmountParser.parseYuanToCents("88.5"))
        assertEquals(8_859, BillAmountParser.parseYuanToCents("88.59"))
        assertEquals(999_999, BillAmountParser.parseYuanToCents("9999.99"))

        // Reject zero, negative, over max, >2 decimals, non-numeric.
        assertNull(BillAmountParser.parseYuanToCents("0"))
        assertNull(BillAmountParser.parseYuanToCents("0.00"))
        assertNull(BillAmountParser.parseYuanToCents("-10"))
        assertNull(BillAmountParser.parseYuanToCents("10000"))
        assertNull(BillAmountParser.parseYuanToCents("10000.00"))
        assertNull(BillAmountParser.parseYuanToCents("12.345"))
        assertNull(BillAmountParser.parseYuanToCents("abc"))
        assertNull(BillAmountParser.parseYuanToCents(""))

        assertEquals("0.01", BillAmountParser.formatCentsToYuan(1))
        assertEquals("88.50", BillAmountParser.formatCentsToYuan(8_850))
        assertEquals("9999.99", BillAmountParser.formatCentsToYuan(999_999))
    }

    @Test
    fun billAccountMemory_remembersAndIsolatesByBillType() {
        val store = InMemorySessionStore()
        val memory = BillAccountMemory(store)

        assertEquals("", memory.getRememberedAccount(BillType.ELECTRICITY))

        memory.rememberAccount(BillType.ELECTRICITY, "3201889900")
        memory.rememberAccount(BillType.WATER, "W-882211")
        memory.rememberAccount(BillType.GAS, "12") // invalid (<4 chars), ignored

        assertEquals("3201889900", memory.getRememberedAccount(BillType.ELECTRICITY))
        assertEquals("W-882211", memory.getRememberedAccount(BillType.WATER))
        assertEquals("", memory.getRememberedAccount(BillType.GAS))
    }

    @Test
    fun paidBillTransitionTracker_announcesOnceOnPendingToPaid() {
        val tracker = PaidBillTransitionTracker()
        val billPending = BillOrderDto(
            id = "b1",
            familyId = "f1",
            deviceId = "d1",
            billType = "ELECTRICITY",
            accountNo = "100200300",
            amountCents = 12_500,
            status = "PENDING",
            createdAt = 1000L,
            updatedAt = 1000L,
        )
        val alreadyPaid = billPending.copy(id = "b0", status = "PAID")

        // Initial seed does not announce historical PAID bills.
        assertTrue(tracker.recordAndFindNewPaidAnnouncements(listOf(alreadyPaid, billPending)).isEmpty())

        // Transition b1 -> PAID triggers exact elder TTS sentence.
        val announcements = tracker.recordAndFindNewPaidAnnouncements(
            listOf(alreadyPaid, billPending.copy(status = "PAID", updatedAt = 2000L)),
        )
        assertEquals(listOf("您的电费儿女已经帮您缴好啦"), announcements)

        // Subsequent poll with same PAID state must not duplicate announcement.
        assertTrue(
            tracker.recordAndFindNewPaidAnnouncements(
                listOf(alreadyPaid, billPending.copy(status = "PAID", updatedAt = 2000L)),
            ).isEmpty(),
        )
    }

    @Test
    fun guardPinManager_enforcesThreeStrikeLockoutAndExpiry() {
        var nowMs = 10_000L
        val store = InMemorySessionStore().apply { guardPin = "5678" }
        val manager = ElderGuardPinManager(
            sessionStore = store,
            maxFailedAttempts = 3,
            lockoutDurationMs = 60_000L,
            clock = { nowMs },
        )

        val r1 = manager.verify("0000")
        assertEquals(PinVerifyResult.WrongPin(remainingAttempts = 2), r1)

        val r2 = manager.verify("1111")
        assertEquals(PinVerifyResult.WrongPin(remainingAttempts = 1), r2)

        val r3 = manager.verify("2222")
        assertTrue(r3 is PinVerifyResult.LockedOut)
        assertTrue(manager.isLockedOut())

        // Even correct PIN is rejected while locked out.
        nowMs += 30_000L
        val duringLockout = manager.verify("5678")
        assertTrue(duringLockout is PinVerifyResult.LockedOut)
        assertEquals(30L, (duringLockout as PinVerifyResult.LockedOut).remainingSeconds)

        // After 60s lockout expires, correct PIN succeeds.
        nowMs += 31_000L
        assertFalse(manager.isLockedOut())
        assertEquals(PinVerifyResult.Success, manager.verify("5678"))
    }

    @Test
    fun newsStore_supportsOfflineCacheAndCategoryFiltering() {
        val kv = InMemoryKeyValueStore()
        val newsStore = ElderNewsStore(kv)

        // Empty cache falls back to built-in static articles.
        val fallback = newsStore.loadCachedOrFallback()
        assertTrue(fallback.isNotEmpty())
        assertTrue(newsStore.loadCachedOrFallback("防骗").all { it.category == "防骗" })

        // Saving server articles overrides fallback and filters cleanly.
        val fresh = listOf(
            NewsItemDto("n1", "防骗标题", "防骗", "摘要1", "第一段。\n第二段。", 100L),
            NewsItemDto("n2", "养生标题", "养生", "摘要2", "段落A。段落B。", 200L),
        )
        newsStore.saveCachedNews(fresh)

        assertEquals(2, newsStore.loadCachedOrFallback().size)
        assertEquals(1, newsStore.loadCachedOrFallback("养生").size)
        assertEquals(listOf("第一段。", "第二段。"), ElderNewsStore.splitParagraphs("第一段。\n第二段。"))
        assertEquals(listOf("段落A。", "段落B。"), ElderNewsStore.splitParagraphs("段落A。段落B。"))
    }
}
