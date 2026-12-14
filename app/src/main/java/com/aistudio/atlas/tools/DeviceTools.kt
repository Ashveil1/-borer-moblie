package com.aistudio.atlas.tools

import com.aistudio.atlas.domain.model.ToolDef
import com.aistudio.atlas.domain.model.ToolResult
import com.aistudio.atlas.domain.tools.AtlasTool
import com.aistudio.atlas.domain.tools.Schemas
import com.aistudio.atlas.domain.tools.ToolContext
import com.aistudio.atlas.domain.tools.intOrNull
import com.aistudio.atlas.domain.tools.longOrNull
import com.aistudio.atlas.domain.tools.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale

private class DeviceForwardTool(override val def: ToolDef) : AtlasTool {
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult = ctx.device.execute(def.name, args)
}

private fun deviceDef(name: String, description: String, properties: JsonObject, required: List<String> = emptyList()): ToolDef =
    ToolDef(name, description, Schemas.obj(properties, required))

private fun parseTimeArg(args: JsonObject, vararg names: String): Long? {
    for (name in names) {
        args.longOrNull(name)?.let { return it }
        val text = args.str(name).trim()
        if (text.isEmpty()) continue
        text.toLongOrNull()?.let { return it }
        try { return Instant.parse(text).toEpochMilli() } catch (_: Exception) {}
        try { return OffsetDateTime.parse(text).toInstant().toEpochMilli() } catch (_: Exception) {}
        try { return LocalDateTime.parse(text).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() } catch (_: Exception) {}
    }
    return null
}

private fun fmtEpoch(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date(ms))

class ReminderSetTool : AtlasTool {
    override val def = ToolDef(
        "reminder_set",
        "Set a reminder that shows a notification at the given time. Use epoch millis (atMs) or ISO-8601 local time (at).",
        Schemas.obj(buildJsonObject {
            put("title", Schemas.str("Reminder title"))
            put("atMs", Schemas.int("Epoch milliseconds when it should fire"))
            put("at", Schemas.str("ISO-8601 date-time alternative, e.g. 2026-12-15T09:00:00"))
        }, listOf("title"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val title = args.str("title").trim()
        if (title.isEmpty()) return ToolResult.err("error: reminder_set needs a title")
        val at = parseTimeArg(args, "atMs", "at") ?: return ToolResult.err("error: reminder_set needs atMs or at (ISO-8601)")
        if (at <= System.currentTimeMillis()) return ToolResult.err("error: reminder time is in the past (${fmtEpoch(at)})")
        val saved = ctx.reminders.addReminder(title, at)
        ctx.device.scheduleReminder(saved.id, title, at)
        return ToolResult.ok("Reminder #${saved.id} set: '$title' at ${fmtEpoch(at)}.")
    }
}

class ReminderListTool : AtlasTool {
    override val def = ToolDef(
        "reminder_list",
        "List pending reminders with ids and times.",
        Schemas.obj(buildJsonObject {})
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val now = System.currentTimeMillis()
        val items = ctx.reminders.allReminders()
        return ToolResult.ok(
            if (items.isEmpty()) "No reminders set."
            else items.joinToString("\n") { rem ->
                "#${rem.id} ${rem.title} @ ${fmtEpoch(rem.triggerAtMs)}" + if (rem.triggerAtMs < now) " (overdue)" else ""
            }
        )
    }
}

class ReminderCancelTool : AtlasTool {
    override val def = ToolDef(
        "reminder_cancel",
        "Cancel a reminder by id from reminder_list.",
        Schemas.obj(buildJsonObject { put("id", Schemas.int("Reminder id")) }, listOf("id"))
    )
    override suspend fun execute(ctx: ToolContext, args: JsonObject): ToolResult {
        val id = args.longOrNull("id") ?: return ToolResult.err("error: reminder_cancel needs a numeric id")
        val existed = ctx.reminders.deleteReminder(id)
        if (!existed) return ToolResult.err("error: reminder #$id not found")
        ctx.device.cancelReminder(id)
        return ToolResult.ok("Reminder #$id cancelled.")
    }
}

fun deviceTools(): List<AtlasTool> {
    val forwarded = listOf(
        deviceDef("time_now", "Current date/time, optionally in an IANA timezone.", buildJsonObject {
            put("zone", Schemas.str("IANA zone like Asia/Bangkok (default device zone)"))
        }),
        deviceDef("calendar_list", "List upcoming calendar events for the next N days.", buildJsonObject {
            put("daysAhead", Schemas.int("Days ahead (default 7)"))
            put("limit", Schemas.int("Max events (default 50)"))
        }),
        deviceDef("calendar_create", "Create a calendar event. start/end as epoch millis or ISO-8601.", buildJsonObject {
            put("title", Schemas.str("Event title"))
            put("startMs", Schemas.int("Start epoch milliseconds"))
            put("start", Schemas.str("Start ISO-8601 alternative"))
            put("endMs", Schemas.int("End epoch milliseconds (default start + 1 hour)"))
            put("end", Schemas.str("End ISO-8601 alternative"))
            put("description", Schemas.str("Description"))
            put("location", Schemas.str("Location"))
        }, listOf("title")),
        deviceDef("calendar_update", "Update fields of a calendar event by id.", buildJsonObject {
            put("eventId", Schemas.int("Event id from calendar_list"))
            put("title", Schemas.str("New title"))
            put("startMs", Schemas.int("New start epoch milliseconds"))
            put("endMs", Schemas.int("New end epoch milliseconds"))
            put("description", Schemas.str("New description"))
            put("location", Schemas.str("New location"))
        }, listOf("eventId")),
        deviceDef("calendar_delete", "Delete a calendar event by id.", buildJsonObject {
            put("eventId", Schemas.int("Event id from calendar_list"))
        }, listOf("eventId")),
        deviceDef("contacts_search", "Search device contacts by name or phone number fragment.", buildJsonObject {
            put("query", Schemas.str("Name or number fragment"))
            put("limit", Schemas.int("Max rows (default 20)"))
        }, listOf("query")),
        deviceDef("contacts_get", "Get all phone numbers and emails for one contact id.", buildJsonObject {
            put("contactId", Schemas.int("Contact id from contacts_search"))
        }, listOf("contactId")),
        deviceDef("contacts_create", "Create a new contact with optional phone and email.", buildJsonObject {
            put("name", Schemas.str("Full display name"))
            put("phone", Schemas.str("Phone number"))
            put("email", Schemas.str("Email address"))
        }, listOf("name")),
        deviceDef("sms_send", "Send an SMS text message. Requires SMS permission granted in system settings.", buildJsonObject {
            put("phone", Schemas.str("Phone number"))
            put("message", Schemas.str("Message text"))
        }, listOf("phone", "message")),
        deviceDef("phone_call", "Call a number (or open the dialer pre-filled when call permission is absent).", buildJsonObject {
            put("number", Schemas.str("Phone number"))
        }, listOf("number")),
        deviceDef("open_app", "Open an installed app by display name query or package name.", buildJsonObject {
            put("query", Schemas.str("App name fragment, e.g. gallery"))
            put("package", Schemas.str("Android package name"))
        }),
        deviceDef("torch_set", "Turn the camera flash torch on or off.", buildJsonObject {
            put("on", Schemas.bool("true for on, false for off"))
        }, listOf("on")),
        deviceDef("wifi_panel", "Open the Wi-Fi quick settings panel for the user.", buildJsonObject {}),
        deviceDef("bluetooth_panel", "Open the Bluetooth quick settings panel for the user.", buildJsonObject {}),
        deviceDef("device_settings_get", "Read an Android system/secure/global setting via root shell.", buildJsonObject {
            put("namespace", Schemas.str("system, secure, or global (default global)"))
            put("key", Schemas.str("Setting key, e.g. wifi_on"))
        }, listOf("key")),
        deviceDef("device_settings_put", "Write an Android system/secure/global setting via root shell.", buildJsonObject {
            put("namespace", Schemas.str("system, secure, or global (default global)"))
            put("key", Schemas.str("Setting key"))
            put("value", Schemas.str("Value to write"))
        }, listOf("key", "value")),
        deviceDef("location_current", "Get the device's current location fix (last known or a fresh fix).", buildJsonObject {}),
        deviceDef("photos_list", "List recent photos from the device gallery (newest first).", buildJsonObject {
            put("query", Schemas.str("Optional filename fragment"))
            put("limit", Schemas.int("Max photos (default 20)"))
        }),
        deviceDef("notification_send", "Show a local notification with title and message.", buildJsonObject {
            put("title", Schemas.str("Notification title"))
            put("message", Schemas.str("Notification body"))
            put("id", Schemas.int("Notification id (default 4242)"))
        }, listOf("message"))
    ).map { DeviceForwardTool(it) }
    return forwarded + listOf(ReminderSetTool(), ReminderListTool(), ReminderCancelTool())
}
