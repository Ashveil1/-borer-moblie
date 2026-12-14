package com.aistudio.atlas.data.device

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.aistudio.atlas.domain.model.ToolResult
import com.aistudio.atlas.domain.tools.DeviceApi
import com.aistudio.atlas.domain.tools.ShellRunner
import kotlinx.serialization.json.JsonObject

class AndroidDeviceServices(
    context: Context,
    shell: ShellRunner
) : DeviceApi {

    private val appContext = context.applicationContext
    private val calendarContacts = CalendarContactsServices(appContext)
    private val systemServices = SystemDeviceServices(appContext, shell)

    override suspend fun execute(name: String, args: JsonObject): ToolResult {
        calendarContacts.execute(name, args)?.let { return it }
        systemServices.executeSuspending(name, args)?.let { return it }
        systemServices.execute(name, args)?.let { return it }
        return ToolResult.err("error: unknown device tool '$name'")
    }

    override fun scheduleReminder(id: Long, title: String, triggerAtMs: Long) {
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pending = reminderPendingIntent(id, title, PendingIntent.FLAG_UPDATE_CURRENT)
        val canExact = Build.VERSION.SDK_INT < 31 || alarmManager.canScheduleExactAlarms()
        if (canExact) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pending)
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pending)
        }
    }

    override fun cancelReminder(id: Long) {
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pending = reminderPendingIntent(id, "", PendingIntent.FLAG_UPDATE_CURRENT)
        alarmManager.cancel(pending)
        pending.cancel()
    }

    private fun reminderPendingIntent(id: Long, title: String, flags: Int): PendingIntent {
        val intent = Intent(appContext, ReminderReceiver::class.java).apply {
            putExtra(ReminderReceiver.EXTRA_ID, id)
            putExtra(ReminderReceiver.EXTRA_TITLE, title)
        }
        return PendingIntent.getBroadcast(
            appContext, id.toInt(), intent,
            flags or PendingIntent.FLAG_IMMUTABLE
        )
    }
}