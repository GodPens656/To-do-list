package ru.diary.compose

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlin.time.Clock
import kotlin.time.Instant

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AndroidReminders.receive(context.applicationContext, intent.action)
            } catch (error: RuntimeException) {
                Log.w(AndroidReminders.CHANNEL, "Failed to process reminder alarm", error)
            } finally {
                pending.finish()
            }
        }
    }
}

internal object AndroidReminders {
    private const val ACTION = "ru.diary.compose.REMIND"
    const val CHANNEL = "diary-reminders"
    private val lock = Mutex()
    private val deadline = MutableStateFlow<Instant?>(null)
    private var watcher: Job? = null
    private fun store(context: Context) = context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE)
    private fun pending(context: Context) = PendingIntent.getBroadcast(context, 0,
        Intent(context, ReminderReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE)

    private fun load(context: Context) = store(context).getString("plan", null)?.let {
        runCatching { diaryJson.decodeFromString<ReminderPlan>(it) }.getOrNull()
    }

    suspend fun apply(context: Context, plan: ReminderPlan) = withContext(Dispatchers.IO + NonCancellable) {
        lock.withLock {
            update(context, plan, savePlan = true)
        }
    }

    suspend fun receive(context: Context, action: String?) = lock.withLock {
        val plan = load(context) ?: return@withLock
        update(context, plan, restoreJob = action != ACTION)
    }

    // Keep the timer while the process is alive, including when the activity is
    // minimized. AlarmManager and the recovery job cover sleep and process death.
    private suspend fun watch(context: Context) {
        deadline.collectLatest { target ->
            if (target == null) return@collectLatest
            while (target > Clock.System.now()) delay(target - Clock.System.now())
            try {
                recover(context)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RuntimeException) {
                Log.w(CHANNEL, "Could not process reminder timer", error)
            }
        }
    }

    suspend fun checkOverdue(context: Context) {
        // Coroutine delays can pause during device sleep.
        val target = deadline.value ?: return
        if (target <= Clock.System.now()) recover(context)
    }

    suspend fun recover(context: Context) = lock.withLock {
        // A stored future deadline doesn't guarantee the OS still has the alarm.
        val plan = load(context) ?: return@withLock
        update(context, plan)
    }

    private fun update(context: Context, plan: ReminderPlan, savePlan: Boolean = false, restoreJob: Boolean = savePlan) {
        val prefs = store(context)
        val previousPlan = if (savePlan) load(context) else plan
        val now = Clock.System.now()
        val zone = TimeZone.currentSystemDefault()
        val previous = prefs.getLong("next", 0).takeIf { it > 0 }?.let(Instant::fromEpochMilliseconds)
        val result = plan.resumeSchedule(now, zone, previous, previousPlan)
        val edit = prefs.edit().putLong("next", result.next?.toEpochMilliseconds() ?: 0)
        if (savePlan) edit.putString("plan", diaryJson.encodeToString(plan))
        if (!edit.commit()) Log.w(CHANNEL, "Could not persist reminder schedule")

        // Arm the next reminder before posting, even if the notification channel is blocked.
        deadline.value = result.next
        if (result.next != null && watcher?.isActive != true) {
            val app = context.applicationContext
            watcher = CoroutineScope(Dispatchers.IO).launch { watch(app) }
        }
        if (restoreJob) ReminderRecoveryService.configure(context, plan.interval.takeIf { result.next != null })
        try {
            schedule(context, result.next)
        } catch (error: RuntimeException) {
            Log.w(CHANNEL, "Alarm unavailable, relying on the recovery job", error)
        }
        if (result.deliver) notify(context, plan.messages(now, zone))
    }

    private fun schedule(context: Context, target: Instant?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val pending = pending(context)
        if (target == null) {
            alarms.cancel(pending)
            return
        }
        val milliseconds = target.toEpochMilliseconds()
        if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, milliseconds, pending)
                return
            } catch (_: SecurityException) {
                // The user can revoke exact-alarm access between the check and the scheduling call.
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, milliseconds, pending)
    }

    fun notify(context: Context, messages: List<String>, test: Boolean = false) {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Напоминания Дневника", NotificationManager.IMPORTANCE_DEFAULT))
        val launch = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        // A new tick should alert even if the previous notification is still in the shade.
        val tag = if (test) null else "reminder-${System.currentTimeMillis()}"
        if (!test) {
            try {
                for (old in manager.activeNotifications) {
                    if (old.id >= 0 && old.notification.channelId == CHANNEL) manager.cancel(old.tag, old.id)
                }
            } catch (error: RuntimeException) {
                Log.w(CHANNEL, "Could not clear previous reminders", error)
            }
        }
        for ((index, text) in messages.withIndex()) {
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_reminder_check).setContentTitle("To-do")
                .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(launch).setAutoCancel(true).build()
            try {
                manager.notify(tag, if (test) -1 else index, notification)
            } catch (error: RuntimeException) {
                Log.w(CHANNEL, "Could not post reminder", error)
            }
        }
    }
}
