package ru.diary.compose

import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.time.Instant

// Keep only the deadline and its settings on disk. Task text comes from the unlocked diary.
@Serializable
private data class SavedDeadline(val millis: Long, val interval: Int, val quietStart: String?, val quietEnd: String?)

internal class DesktopReminderTimer(private val file: File) {
    private var previous: ReminderPlan? = null
    private var pending: Instant? = null
    private var saved = runCatching { diaryJson.decodeFromString<SavedDeadline>(file.readText()) }.getOrNull()

    fun update(plan: ReminderPlan, now: Instant, zone: TimeZone): ReminderSchedule {
        val manual = plan.enabled && plan.tasks.any { it.reminder }
        if (previous == null && manual) {
            saved?.takeIf { it.interval == plan.interval && it.quietStart == plan.quietStart && it.quietEnd == plan.quietEnd }
                ?.let { pending = Instant.fromEpochMilliseconds(it.millis) }
        }
        val result = plan.resumeSchedule(now, zone, pending, previous ?: plan)
        previous = plan
        pending = result.next
        val deadline = result.next?.takeIf { manual }?.let {
            SavedDeadline(it.toEpochMilliseconds(), plan.interval, plan.quietStart, plan.quietEnd)
        }
        if (saved != deadline) {
            try {
                if (deadline == null) Files.deleteIfExists(file.toPath())
                else {
                    file.parentFile?.mkdirs()
                    file.writeText(diaryJson.encodeToString(deadline))
                }
                saved = deadline
            } catch (error: IOException) {
                System.err.println("Не удалось сохранить время напоминания: ${error.message}")
            }
        }
        return result
    }
}
