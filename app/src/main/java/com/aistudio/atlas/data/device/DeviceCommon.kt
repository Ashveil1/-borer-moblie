package com.aistudio.atlas.data.device

import android.Manifest
import android.content.Context
import androidx.core.content.ContextCompat
import com.aistudio.atlas.domain.model.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object DeviceCommon {
    private val displayFormat: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.US)

    fun has(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun denied(permission: String, action: String): ToolResult = ToolResult.err(
        "error: Android permission $permission is not granted, so '$action' cannot run. " +
            "Ask the user to grant it in Atlas Settings > Permissions (or system App settings), then retry."
    )

    fun manifestPermName(permission: String): String = permission.removePrefix("android.permission.")

    fun formatEpoch(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(ms).atZone(zone).format(displayFormat)

    fun parseEpochOrIso(args: JsonObject, name: String): Long? {
        val primitive = args[name] as? JsonPrimitive ?: return null
        primitive.content.toLongOrNull()?.let { return it }
        val text = primitive.content.trim()
        if (text.isEmpty() || text == "null") return null
        text.toLongOrNull()?.let { return it }
        try { return Instant.parse(text).toEpochMilli() } catch (_: Exception) {}
        try { return java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() } catch (_: Exception) {}
        try { return LocalDateTime.parse(text).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() } catch (_: Exception) {}
        return null
    }

    fun hasArg(args: JsonObject, name: String): Boolean {
        val element = args[name] ?: return false
        val primitive = element as? JsonPrimitive ?: return true
        return primitive.content != "null" && primitive.content.isNotBlank()
    }

    fun mediaImagesPermission(): String =
        if (android.os.Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun permissionConstant(name: String): String = "android.permission." + name
}