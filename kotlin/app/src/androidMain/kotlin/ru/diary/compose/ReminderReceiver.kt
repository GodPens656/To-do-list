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
import kotlinx.datetime.TimeZone
import kotlin.time.Clock
import kotlin.time.Instant

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AndroidReminders.receive(context, intent.action)
    }
}

internal object AndroidReminders {
    private const val ACTION = "ru.diary.compose.REMIND"
    private const val CHANNEL = "diary-reminders"
    private fun store(context: Context) = context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE)
    private fun pending(context: Context) = PendingIntent.getBroadcast(context, 0,
        Intent(context, ReminderReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE)

    private fun load(context: Context) = store(context).getString("plan", null)?.let {
        runCatching { diaryJson.decodeFromString<ReminderPlan>(it) }.getOrNull()
    }

    fun apply(context: Context, plan: ReminderPlan) {
        val old = load(context)
        val now = Clock.System.now()
        val zone = TimeZone.currentSystemDefault()
        val previousTime = store(context).getLong("next", 0).takeIf { it > now.toEpochMilliseconds() }
        store(context).edit().putString("plan", diaryJson.encodeToString(plan)).commit()
        val target = if (plan.sameSchedule(old) && previousTime != null) Instant.fromEpochMilliseconds(previousTime)
        else plan.next(now, zone)
        schedule(context, target)
    }

    private fun schedule(context: Context, target: Instant?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val pending = pending(context)
        alarms.cancel(pending)
        store(context).edit().putLong("next", target?.toEpochMilliseconds() ?: 0).commit()
        if (target == null) return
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

    fun receive(context: Context, action: String?) {
        val plan = load(context) ?: return
        val now = Clock.System.now()
        val zone = TimeZone.currentSystemDefault()
        if (action == ACTION && plan.allowed(now, zone) == now) notify(context, plan.messages(now, zone))
        schedule(context, plan.next(now, zone))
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
