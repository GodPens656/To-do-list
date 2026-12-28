package ru.diary.compose

import kotlinx.datetime.TimeZone
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class DesktopReminderTimerTest {
    private val plan = DiaryState(
        settings = jsonObject("notifications_enabled" to true, "notification_interval" to 15),
        tasks = listOf(Entry("1", name = "Позвонить", reminder = true)),
    ).reminders()
    private val start = Instant.parse("2026-12-05T10:00:00Z")

    @Test
    fun restartingKeepsManualDeadlineAndCatchesUpOnlyOnce() {
        val file = Files.createTempFile("diary-timer-", ".json").toFile()
        try {
            fun restart(minutes: Int) = DesktopReminderTimer(file).update(plan, start + minutes.minutes, TimeZone.UTC)
            assertEquals(ReminderSchedule(start + 15.minutes), restart(0))
            assertFalse(file.readText().contains("Позвонить"))
            assertEquals(ReminderSchedule(start + 15.minutes), restart(12))
            assertEquals(ReminderSchedule(start + 30.minutes, deliver = true), restart(17))
            assertEquals(ReminderSchedule(start + 30.minutes), restart(17))
            assertEquals(ReminderSchedule(start + 75.minutes, deliver = true), restart(65))
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }

    @Test
    fun changingIntervalOrCompletingTaskInvalidatesPersistedDeadline() {
        val file = Files.createTempFile("diary-timer-", ".json").toFile()
        try {
            DesktopReminderTimer(file).update(plan, start, TimeZone.UTC)
            val timer = DesktopReminderTimer(file)
            val changed = plan.copy(interval = 5)
            assertEquals(ReminderSchedule(start + 25.minutes), timer.update(changed, start + 20.minutes, TimeZone.UTC))
            timer.update(changed.copy(tasks = emptyList()), start + 21.minutes, TimeZone.UTC)
            assertFalse(file.exists())
            assertEquals(ReminderSchedule(start + 32.minutes),
                DesktopReminderTimer(file).update(changed, start + 27.minutes, TimeZone.UTC))
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }
}
