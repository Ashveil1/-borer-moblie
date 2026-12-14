package com.aistudio.atlas.data.device

import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract
import android.provider.ContactsContract
import com.aistudio.atlas.domain.model.ToolResult
import com.aistudio.atlas.domain.tools.intOrNull
import com.aistudio.atlas.domain.tools.longOrNull
import com.aistudio.atlas.domain.tools.str
import kotlinx.serialization.json.JsonObject
import java.util.TimeZone

class CalendarContactsServices(private val context: Context) {

    fun execute(name: String, args: JsonObject): ToolResult? = when (name) {
        "calendar_list" -> calendarList(args)
        "calendar_create" -> calendarCreate(args)
        "calendar_update" -> calendarUpdate(args)
        "calendar_delete" -> calendarDelete(args)
        "contacts_search" -> contactsSearch(args)
        "contacts_get" -> contactsGet(args)
        "contacts_create" -> contactsCreate(args)
        else -> null
    }

    private fun calendarList(args: JsonObject): ToolResult {
        if (!DeviceCommon.has(context, android.Manifest.permission.READ_CALENDAR)) {
            return DeviceCommon.denied(DeviceCommon.manifestPermName(android.Manifest.permission.READ_CALENDAR), "calendar_list")
        }
        val days = (args.intOrNull("daysAhead") ?: 7).coerceIn(1, 366)
        val limit = (args.intOrNull("limit") ?: 50).coerceIn(1, 200)
        val start = System.currentTimeMillis()
        val end = start + days * 24L * 60L * 60L * 1000L
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(start.toString()).appendPath(end.toString()).build()
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DESCRIPTION
        )
        val rows = mutableListOf<String>()
        try {
            context.contentResolver.query(uri, projection, null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_ID)
                val titleIdx = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
                val beginIdx = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
                val endIdx = cursor.getColumnIndex(CalendarContract.Instances.END)
                val locIdx = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                while (cursor.moveToNext() && rows.size < limit) {
                    val id = if (idIdx >= 0) cursor.getLong(idIdx) else -1L
                    val title = if (titleIdx >= 0) cursor.getString(titleIdx).orEmpty() else "(no title)"
                    val begin = if (beginIdx >= 0) cursor.getLong(beginIdx) else 0L
                    val endAt = if (endIdx >= 0) cursor.getLong(endIdx) else begin
                    val loc = if (locIdx >= 0) cursor.getString(locIdx).orEmpty() else ""
                    rows += "#$id $title | ${DeviceCommon.formatEpoch(begin)} - ${DeviceCommon.formatEpoch(endAt)}" +
                        if (loc.isNotBlank()) " @ $loc" else ""
                }
            }
        } catch (e: Exception) {
            return ToolResult.err("error: calendar_list failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
        return ToolResult.ok(
            if (rows.isEmpty()) "No calendar events in the next $days day(s)."
            else "Calendar events (next $days days, ${rows.size}):\n" + rows.joinToString("\n")
        )
    }

    private fun calendarCreate(args: JsonObject): ToolResult {
        if (!DeviceCommon.has(context, android.Manifest.permission.WRITE_CALENDAR)) {
            return DeviceCommon.denied(DeviceCommon.manifestPermName(android.Manifest.permission.WRITE_CALENDAR), "calendar_create")
        }
        val title = args.str("title").trim()
        if (title.isEmpty()) return ToolResult.err("error: calendar_create needs a non-blank title")
        val start = DeviceCommon.parseEpochOrIso(args, "startMs") ?: DeviceCommon.parseEpochOrIso(args, "start")
            ?: return ToolResult.err("error: calendar_create needs startMs (epoch millis) or start (ISO-8601 date-time)")
        val end = DeviceCommon.parseEpochOrIso(args, "endMs") ?: DeviceCommon.parseEpochOrIso(args, "end") ?: (start + 60L * 60L * 1000L)
        val calendarId = firstCalendarId() ?: return ToolResult.err("error: no visible calendar found on this device to add the event to")
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DTSTART, start)
            put(CalendarContract.Events.DTEND, end)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            put(CalendarContract.Events.DESCRIPTION, args.str("description"))
            put(CalendarContract.Events.EVENT_LOCATION, args.str("location"))
        }
        return try {
            val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            val id = uri?.let { ContentUris.parseId(it) } ?: -1L
            ToolResult.ok("Calendar event created: #$id '$title' at ${DeviceCommon.formatEpoch(start)} - ${DeviceCommon.formatEpoch(end)}")
        } catch (e: Exception) {
            ToolResult.err("error: calendar_create failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
    }

    private fun calendarUpdate(args: JsonObject): ToolResult {
        if (!DeviceCommon.has(context, android.Manifest.permission.WRITE_CALENDAR)) {
            return DeviceCommon.denied(DeviceCommon.manifestPermName(android.Manifest.permission.WRITE_CALENDAR), "calendar_update")
        }
        val id = args.longOrNull("eventId") ?: return ToolResult.err("error: calendar_update needs eventId (from calendar_list)")
        val values = ContentValues()
        if (DeviceCommon.hasArg(args, "title")) values.put(CalendarContract.Events.TITLE, args.str("title"))
        DeviceCommon.parseEpochOrIso(args, "startMs")?.let { values.put(CalendarContract.Events.DTSTART, it) }
            ?: DeviceCommon.parseEpochOrIso(args, "start")?.let { values.put(CalendarContract.Events.DTSTART, it) }
        DeviceCommon.parseEpochOrIso(args, "endMs")?.let { values.put(CalendarContract.Events.DTEND, it) }
            ?: DeviceCommon.parseEpochOrIso(args, "end")?.let { values.put(CalendarContract.Events.DTEND, it) }
        if (DeviceCommon.hasArg(args, "description")) values.put(CalendarContract.Events.DESCRIPTION, args.str("description"))
        if (DeviceCommon.hasArg(args, "location")) values.put(CalendarContract.Events.EVENT_LOCATION, args.str("location"))
        if (values.size() == 0) return ToolResult.err("error: calendar_update needs at least one field to change")
        return try {
            val count = context.contentResolver.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), values, null, null)
            if (count > 0) ToolResult.ok("Calendar event #$id updated.") else ToolResult.err("error: calendar event #$id not found")
        } catch (e: Exception) {
            ToolResult.err("error: calendar_update failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
    }

    private fun calendarDelete(args: JsonObject): ToolResult {
        if (!DeviceCommon.has(context, android.Manifest.permission.WRITE_CALENDAR)) {
            return DeviceCommon.denied(DeviceCommon.manifestPermName(android.Manifest.permission.WRITE_CALENDAR), "calendar_delete")
        }
        val id = args.longOrNull("eventId") ?: return ToolResult.err("error: calendar_delete needs eventId (from calendar_list)")
        return try {
            val count = context.contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), null, null)
            if (count > 0) ToolResult.ok("Calendar event #$id deleted.") else ToolResult.err("error: calendar event #$id not found")
        } catch (e: Exception) {
            ToolResult.err("error: calendar_delete failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
    }

    private fun firstCalendarId(): Long? {
        val projection = arrayOf(CalendarContract.Calendars._ID)
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI, projection,
            CalendarContract.Calendars.VISIBLE + " = 1", null, CalendarContract.Calendars._ID + " ASC"
        )?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0)
        }
        return null
    }

    private fun contactsSearch(args: JsonObject): ToolResult {
        if (!DeviceCommon.has(context, android.Manifest.permission.READ_CONTACTS)) {
            return DeviceCommon.denied(DeviceCommon.manifestPermName(android.Manifest.permission.READ_CONTACTS), "contacts_search")
        }
        val query = args.str("query").trim()
        if (query.isEmpty()) return ToolResult.err("error: contacts_search needs a non-blank query")
        val limit = (args.intOrNull("limit") ?: 20).coerceIn(1, 100)
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val like = "%$query%"
        val rows = linkedSetOf<String>()
        val seen = mutableSetOf<Long>()
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ? OR " + ContactsContract.CommonDataKinds.Phone.NUMBER + " LIKE ?",
                arrayOf(like, like), ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && rows.size < limit) {
                    val contactId = cursor.getLong(0)
                    val name = cursor.getString(1).orEmpty()
                    val number = cursor.getString(2).orEmpty()
                    if (number.isBlank()) continue
                    seen += contactId
                    rows += "$name | $number | contactId=$contactId"
                }
            }
        } catch (e: Exception) {
            return ToolResult.err("error: contacts_search failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
        return ToolResult.ok(
            if (rows.isEmpty()) "No contacts matching '$query'."
            else "Contacts matching '$query':\n" + rows.joinToString("\n")
        )
    }

    private fun contactsGet(args: JsonObject): ToolResult {
        if (!DeviceCommon.has(context, android.Manifest.permission.READ_CONTACTS)) {
            return DeviceCommon.denied(DeviceCommon.manifestPermName(android.Manifest.permission.READ_CONTACTS), "contacts_get")
        }
        val contactId = args.longOrNull("contactId") ?: return ToolResult.err("error: contacts_get needs contactId (from contacts_search)")
        val projection = arrayOf(ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1)
        val phones = mutableListOf<String>()
        val emails = mutableListOf<String>()
        var displayName = ""
        try {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI, projection,
                ContactsContract.Data.CONTACT_ID + " = ?",
                arrayOf(contactId.toString()), null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val mime = cursor.getString(0).orEmpty()
                    val value = cursor.getString(1).orEmpty()
                    when (mime) {
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> if (value.isNotBlank()) phones += value
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> if (value.isNotBlank()) emails += value
                        ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE -> if (displayName.isEmpty()) displayName = value
                    }
                }
            }
        } catch (e: Exception) {
            return ToolResult.err("error: contacts_get failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
        return ToolResult.ok(
            buildString {
                appendLine("Contact #$contactId ${displayName}")
                appendLine("phones: ${phones.ifEmpty { listOf("(none)") }.joinToString(", ")}")
                appendLine("emails: ${emails.ifEmpty { listOf("(none)") }.joinToString(", ")}")
            }.trim()
        )
    }

    private fun contactsCreate(args: JsonObject): ToolResult {
        if (!DeviceCommon.has(context, android.Manifest.permission.WRITE_CONTACTS)) {
            return DeviceCommon.denied(DeviceCommon.manifestPermName(android.Manifest.permission.WRITE_CONTACTS), "contacts_create")
        }
        val name = args.str("name").trim()
        if (name.isEmpty()) return ToolResult.err("error: contacts_create needs a non-blank name")
        val phone = args.str("phone").trim()
        val email = args.str("email").trim()
        val ops = arrayListOf<ContentProviderOperation>()
        ops += ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
            .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
            .build()
        ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
            .build()
        if (phone.isNotEmpty()) {
            ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone)
                .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                .build()
        }
        if (email.isNotEmpty()) {
            ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email)
                .withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_HOME)
                .build()
        }
        return try {
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            ToolResult.ok("Contact created: $name${if (phone.isNotEmpty()) " | $phone" else ""}${if (email.isNotEmpty()) " | $email" else ""}")
        } catch (e: Exception) {
            ToolResult.err("error: contacts_create failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
    }
}