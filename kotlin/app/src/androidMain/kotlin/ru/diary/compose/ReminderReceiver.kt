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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
    private fun store(context: Context) = context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE)
    private fun pending(context: Context) = PendingIntent.getBroadcast(context, 0,
        Intent(context, ReminderReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE)

    private fun load(context: Context) = store(context).getString("plan", null)?.let {
        runCatching { diaryJson.decodeFromString<ReminderPlan>(it) }.getOrNull()
    }

    suspend fun apply(context: Context, plan: ReminderPlan) = withContext(Dispatchers.IO + NonCancellable) {
        lock.withLock {
            update(context, plan, reset = !plan.sameSchedule(load(context)), savePlan = true)
        }
    }

    suspend fun receive(context: Context, action: String?) = lock.withLock {
        val plan = load(context) ?: return@withLock
        val clockChanged = action == Intent.ACTION_TIME_CHANGED || action == Intent.ACTION_TIMEZONE_CHANGED
        update(context, plan, reset = clockChanged, restoreJob = action != ACTION)
    }

    suspend fun recover(context: Context) = lock.withLock {
        val next = store(context).getLong("next", 0)
        if (next > Clock.System.now().toEpochMilliseconds()) return@withLock
        val plan = load(context) ?: return@withLock
        update(context, plan)
    }

    private fun update(context: Context, plan: ReminderPlan, reset: Boolean = false,
                       savePlan: Boolean = false, restoreJob: Boolean = savePlan) {
        val prefs = store(context)
        val now = Clock.System.now()
        val zone = TimeZone.currentSystemDefault()
        val previous = prefs.getLong("next", 0).takeIf { !reset && it > 0 }?.let(Instant::fromEpochMilliseconds)
        val result = plan.resumeSchedule(now, zone, previous)
        val edit = prefs.edit().putLong("next", result.next?.toEpochMilliseconds() ?: 0)
        if (savePlan) edit.putString("plan", diaryJson.encodeToString(plan))
        edit.commit()

        // Arm the next reminder before posting, even if the notification channel is blocked.
        if (restoreJob) ReminderRecoveryService.configure(context, plan.interval.takeIf { result.next != null })
        schedule(context, result.next)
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
        try {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, milliseconds, pending)
        } catch (error: SecurityException) {
            Log.w(CHANNEL, "Alarm unavailable, relying on the recovery job", error)
        }
    }

    fun notify(context: Context, messages: List<String>) {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Напоминания Дневника", NotificationManager.IMPORTANCE_DEFAULT))
        val launch = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        for ((index, text) in messages.withIndex()) {
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_reminder_check).setContentTitle("To-do")
                .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(launch).setAutoCancel(true).build()
            manager.notify(index, notification)
        }
    }
}
