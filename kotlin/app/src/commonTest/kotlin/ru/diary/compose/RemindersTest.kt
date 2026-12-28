package ru.diary.compose

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class RemindersTest {
    private val zone = TimeZone.of("Europe/Moscow")
    private val quiet = ReminderPlan(true, 15, true, true, "22:00", "08:00", emptyList(), emptyMap())

    @Test
    fun quietHoursResumeAtLocalMorningOnBothSidesOfMidnight() {
        val resume = Instant.parse("2026-12-06T05:00:00Z")
        for (now in listOf("2026-12-05T19:50:00Z", "2026-12-05T23:50:00Z")) {
            assertEquals(resume, quiet.next(Instant.parse(now), zone))
        }
        assertNull(quiet.copy(quietEnd = "22:00").next(resume, zone))
        assertNull(quiet.copy(enabled = false).next(resume, zone))
    }

    @Test
    fun recoveryAfterProcessDeathDeliversOnceEvenWhenAlarmArrivesLate() {
        val plan = diaryJson.decodeFromString<ReminderPlan>(diaryJson.encodeToString(quiet))
        val due = Instant.parse("2026-12-05T10:00:00Z")
        val now = Instant.parse("2026-12-05T11:05:00Z")
        val next = Instant.parse("2026-12-05T11:15:00Z")
        val before = Instant.parse("2026-12-05T09:59:00Z")
        assertEquals(ReminderSchedule(due), plan.resumeSchedule(before, zone, due))
        val recovered = plan.resumeSchedule(now, zone, due)
        assertEquals(ReminderSchedule(next, deliver = true), recovered)
        assertEquals(ReminderSchedule(next), plan.resumeSchedule(now, zone, recovered.next))
        assertEquals(ReminderSchedule(now + 15.minutes), plan.resumeSchedule(now, zone, null))
    }

    @Test
    fun manualReminderKeepsItsQuarterHourScheduleDespiteLateAlarmsAndRefreshes() {
        val state = DiaryState(
            settings = jsonObject("notifications_enabled" to true, "notification_interval" to 15),
            tasks = listOf(Entry("1", name = "Позвонить", reminder = true), Entry("2", name = "Другое")),
        )
        val plan = state.reminders()
        val start = Instant.parse("2026-12-05T10:00:00Z")
        var pending = plan.next(start, zone)
        for (tick in 1..8) {
            val due = start + (tick * 15).minutes
            assertEquals(due, pending)
            val refreshed = state.copy(tasks = state.tasks.reversed()).reminders()
            assertEquals(ReminderSchedule(due), refreshed.resumeSchedule(due - 1.minutes, zone, pending, plan))
            val late = due + (tick * 11).seconds
            val result = refreshed.resumeSchedule(late, zone, pending)
            assertEquals(ReminderSchedule(due + 15.minutes, deliver = true), result)
            assertEquals(listOf("Не забывайте:\nПозвонить"), refreshed.messages(late, zone))
            pending = result.next
            assertEquals(ReminderSchedule(pending), plan.resumeSchedule(late, zone, pending))
        }
    }

    @Test
    fun editingTasksAtDeadlineUsesLatestTextAndConsumesOneReminder() {
        val due = Instant.parse("2026-12-05T10:00:00Z")
        val next = Instant.parse("2026-12-05T10:15:00Z")
        val edited = quiet.copy(tasks = listOf(ReminderTask("Звонок", "default", "", false, true)))
        val result = edited.resumeSchedule(due, zone, due, quiet)
        assertEquals(ReminderSchedule(next, deliver = true), result)
        assertEquals(listOf("Не забывайте:\nЗвонок"), edited.messages(due, zone))
        assertEquals(ReminderSchedule(next), edited.resumeSchedule(due, zone, result.next))
        val changed = edited.copy(interval = 5)
        assertEquals(ReminderSchedule(Instant.parse("2026-12-05T10:05:00Z")),
            changed.resumeSchedule(due, zone, due, edited))
    }

    @Test
    fun clockChangesKeepNearDeadlineAndLimitWaitAfterRollback() {
        val now = Instant.parse("2026-12-05T10:00:00Z")
        val near = Instant.parse("2026-12-05T10:01:00Z")
        val distant = Instant.parse("2026-12-05T11:01:00Z")
        assertEquals(ReminderSchedule(near), quiet.resumeSchedule(now, zone, near))
        assertEquals(ReminderSchedule(Instant.parse("2026-12-05T10:15:00Z")),
            quiet.resumeSchedule(now, zone, distant))
    }

    @Test
    fun zoneChangeRechecksQuietHoursWithoutDeferringEachRecovery() {
        val now = Instant.parse("2026-12-05T19:50:00Z")
        val pending = Instant.parse("2026-12-05T20:05:00Z")
        val morning = Instant.parse("2026-12-06T05:00:00Z")
        assertEquals(ReminderSchedule(morning), quiet.resumeSchedule(now, zone, pending))
        assertEquals(ReminderSchedule(morning), quiet.resumeSchedule(pending, zone, morning))
        assertEquals(ReminderSchedule(pending), quiet.resumeSchedule(now, TimeZone.UTC, morning))
    }

    @Test
    fun recoveryRespectsQuietHoursAndDisabledReminders() {
        val due = Instant.parse("2026-12-05T18:55:00Z")
        val night = Instant.parse("2026-12-05T19:05:00Z")
        val morning = Instant.parse("2026-12-06T05:00:00Z")
        assertEquals(ReminderSchedule(morning), quiet.resumeSchedule(night, zone, due))
        assertEquals(ReminderSchedule(Instant.parse("2026-12-06T05:15:00Z"), deliver = true),
            quiet.resumeSchedule(morning, zone, morning))
        assertEquals(ReminderSchedule(null), quiet.copy(enabled = false).resumeSchedule(night, zone, due))
        assertEquals(ReminderSchedule(null), quiet.copy(quietEnd = "22:00").resumeSchedule(night, zone, due))
    }

    @Test
    fun deadlinesUseLocalTomorrowAndGroupsAreDeduplicated() {
        val state = DiaryState(groups = listOf(Group("default", "Работа")), tasks = listOf(
            Entry("1", name = "Написать", reminder = true, priority = "Очень важно", deadline = "07-12-2026"),
            Entry("2", name = "Проверить", priority = "Очень важно", deadline = "07-12-2026"),
            Entry("3", name = "Готово", reminder = true, status = true),
            Entry("4", name = "Позвонить", reminder = true),
        ))
        val projection = state.reminders()
        val plan = quiet.copy(tasks = projection.tasks, groups = projection.groups)
        assertEquals(listOf("Не забывайте:\nНаписать\nПозвонить", "Есть очень важные дела в группе \"Работа\"",
            "Скоро подойдёт дедлайн в делах группы \"Работа\""),
            plan.messages(Instant.parse("2026-12-05T22:00:00Z"), zone))
    }
}
