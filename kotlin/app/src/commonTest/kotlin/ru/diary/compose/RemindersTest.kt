package ru.diary.compose

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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
    fun deadlinesUseLocalTomorrowAndGroupsAreDeduplicated() {
        val state = DiaryState(groups = listOf(Group("default", "Работа")), tasks = listOf(
            Entry("1", name = "Написать", reminder = true, priority = "Очень важно", deadline = "07-12-2026"),
            Entry("2", name = "Проверить", priority = "Очень важно", deadline = "07-12-2026"),
            Entry("3", name = "Готово", reminder = true, status = true),
        ))
        val projection = state.reminders()
        val plan = quiet.copy(tasks = projection.tasks, groups = projection.groups)
        assertEquals(listOf("Написать. Не забывайте", "Есть очень важные дела в группе \"Работа\"",
            "Скоро подойдёт дедлайн в делах группы \"Работа\""),
            plan.messages(Instant.parse("2026-12-05T22:00:00Z"), zone))
    }
}
