package com.elderly.assistant.elder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class MedicationRepositoryTest {

    @Test
    fun medicationRepository_enforcesThreeReminderLimitAndAllowReaddAfterDelete() {
        val store = InMemoryKeyValueStore()
        val repo = MedicationRepository(store = store)

        val r1 = repo.addReminder("早饭后降压药", 8, 0)
        val r2 = repo.addReminder("午饭后钙片", 12, 30)
        val r3 = repo.addReminder("睡前阿司匹林", 21, 0)
        val r4 = repo.addReminder("第四组超限", 22, 0)

        assertTrue(r1 is AddReminderResult.Added)
        assertTrue(r2 is AddReminderResult.Added)
        assertTrue(r3 is AddReminderResult.Added)
        assertEquals(AddReminderResult.LimitReached, r4)
        assertEquals(3, repo.listReminders().size)

        // Sorted chronologically by hour:minute.
        assertEquals(listOf("08:00", "12:30", "21:00"), repo.listReminders().map { it.formattedTime() })

        // Deleting one frees capacity.
        val firstId = (r1 as AddReminderResult.Added).reminder.id
        repo.deleteReminder(firstId)
        assertEquals(2, repo.listReminders().size)

        val r5 = repo.addReminder("晚间维生素", 19, 15)
        assertTrue(r5 is AddReminderResult.Added)
        assertEquals(3, repo.listReminders().size)
    }

    @Test
    fun medicationRepository_dailyCheckInResetsOnNextDay() {
        var nowMs = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 10, 9, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val repo = MedicationRepository(
            store = InMemoryKeyValueStore(),
            clock = { nowMs },
        )

        val added = repo.addReminder("早间降压药", 8, 0) as AddReminderResult.Added
        val id = added.reminder.id

        assertFalse(repo.isCheckedInToday(id))
        repo.checkIn(id)
        assertTrue(repo.isCheckedInToday(id))

        // Advance to next calendar day -> check-in automatically resets.
        nowMs += 24L * 60L * 60L * 1000L
        assertFalse(repo.isCheckedInToday(id))

        val allChecked = repo.checkInAllEnabledToday()
        assertTrue(id in allChecked.checkedReminderIds)
        assertTrue(repo.isCheckedInToday(id))
    }

    @Test
    fun alarmScheduler_computesNextTriggerMillisCorrectly() {
        val baseCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 10, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val nowMs = baseCal.timeInMillis

        // 12:30 today is in the future -> same day.
        val laterToday = MedicationAlarmScheduler.computeNextTriggerMillis(12, 30, nowMs)
        val laterCal = Calendar.getInstance().apply { timeInMillis = laterToday }
        assertEquals(10, laterCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(12, laterCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, laterCal.get(Calendar.MINUTE))

        // 08:00 already passed -> schedules tomorrow.
        val tomorrow = MedicationAlarmScheduler.computeNextTriggerMillis(8, 0, nowMs)
        val tomorrowCal = Calendar.getInstance().apply { timeInMillis = tomorrow }
        assertEquals(11, tomorrowCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(8, tomorrowCal.get(Calendar.HOUR_OF_DAY))
    }
}
