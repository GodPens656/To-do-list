package ru.diary.compose

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.number
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

@Serializable
internal data class ReminderTask(val name: String, val group: String, val deadline: String, val important: Boolean, val reminder: Boolean)

internal data class ReminderSchedule(val next: Instant?, val deliver: Boolean = false)

@Serializable
internal data class ReminderPlan(
    val enabled: Boolean,
    val interval: Int,
    val important: Boolean,
    val deadline: Boolean,
    val quietStart: String?,
    val quietEnd: String?,
    val tasks: List<ReminderTask>,
    val groups: Map<String, String>,
) {
    fun next(now: Instant, zone: TimeZone): Instant? = allowed(now + interval.minutes, zone)

    // Timers, recovery and task edits all consume the same deadline.
    fun resumeSchedule(now: Instant, zone: TimeZone, pending: Instant?, previousPlan: ReminderPlan? = this): ReminderSchedule {
        if (pending == null || !sameSchedule(previousPlan)) return ReminderSchedule(next(now, zone))
        if (pending > now) {
            // Keep a near deadline on clock changes. After a clock rollback or a change
            // of time zone, a distant deadline must still respect local quiet hours.
            return ReminderSchedule(allowed(minOf(pending, now + interval.minutes), zone))
        }
        val earliest = allowed(now, zone)
        if (earliest != now) return ReminderSchedule(earliest)
        // A late alarm consumes all missed ticks once. Keep the original cadence.
        val ticks = (now - pending).inWholeMinutes / interval + 1
        val nextTick = pending + (ticks * interval).minutes
        return ReminderSchedule(allowed(nextTick, zone), deliver = true)
    }

    fun allowed(candidate: Instant, zone: TimeZone): Instant? {
        if (!enabled) return null
        val start = quietStart?.let(LocalTime::parse) ?: return candidate
        val end = quietEnd?.let(LocalTime::parse) ?: return candidate
        if (start == end) return null
        val local = candidate.toLocalDateTime(zone)
        val quiet = if (start < end) local.time >= start && local.time < end
        else local.time >= start || local.time < end
        if (!quiet) return candidate
        val day = if (start > end && local.time >= start) local.date.plus(1, DateTimeUnit.DAY) else local.date
        return LocalDateTime(day, end).toInstant(zone)
    }

    fun messages(at: Instant, zone: TimeZone): List<String> {
        val tomorrow = at.toLocalDateTime(zone).date.plus(1, DateTimeUnit.DAY)
        return buildList {
            val names = tasks.filter { it.reminder && it.name.isNotBlank() }.map(ReminderTask::name)
            if (names.isNotEmpty()) {
                add(names.joinToString("\n", prefix = "Не забывайте:\n"))
            }
            for ((id, name) in groups) {
                if (important && tasks.any { it.group == id && it.important }) {
                    add("Есть очень важные дела в группе \"$name\"")
                }
                if (deadline && tasks.any { it.group == id && legacyDate(it.deadline) == tomorrow }) {
                    add("Скоро подойдёт дедлайн в делах группы \"$name\"")
                }
            }
        }.ifEmpty { listOf("Не забывайте о своих делах") }
    }

    private fun sameSchedule(other: ReminderPlan?) =
        other?.let { enabled == it.enabled && interval == it.interval && quietStart == it.quietStart && quietEnd == it.quietEnd } == true
}

internal fun legacyDate(value: String): LocalDate? {
    val parts = value.split('-')
    if (parts.size != 3) return null
    return runCatching { LocalDate.parse("${parts[2]}-${parts[1].padStart(2, '0')}-${parts[0].padStart(2, '0')}") }.getOrNull()
}

internal fun LocalDate.legacyText() =
    "${day.toString().padStart(2, '0')}-${month.number.toString().padStart(2, '0')}-$year"

internal val DiaryState.reminderInterval: Int
    get() = settings.value("notification_interval").toIntOrNull()?.coerceIn(1, 60) ?: 15

internal fun DiaryState.reminders(): ReminderPlan {
    val quiet = settings.flag("notification_quiet_enabled")
    return ReminderPlan(
        enabled = settings.flag("notifications_enabled"),
        interval = reminderInterval,
        important = settings.flag("notification_important_enabled"),
        deadline = settings.flag("notification_deadline_enabled"),
        quietStart = settings.value("notification_quiet_start", "22:00").takeIf { quiet },
        quietEnd = settings.value("notification_quiet_end", "08:00").takeIf { quiet },
        tasks = tasks.filterNot(Entry::status).map {
            ReminderTask(it.title, it.group, it.deadline, it.priority == "Очень важно", it.reminder)
        },
        groups = groups.filter { it.type == "tasks" }.associate { it.id to it.name },
    )
}
