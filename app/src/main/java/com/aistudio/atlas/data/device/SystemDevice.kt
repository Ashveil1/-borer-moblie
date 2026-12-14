package com.aistudio.atlas.data.device

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SmsManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.app.NotificationManagerCompat
import com.aistudio.atlas.MainActivity
import com.aistudio.atlas.data.shell.RootShell
import com.aistudio.atlas.domain.model.ToolResult
import com.aistudio.atlas.domain.tools.ShellRunner
import com.aistudio.atlas.domain.tools.bool
import com.aistudio.atlas.domain.tools.intOrNull
import com.aistudio.atlas.domain.tools.str
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObject
import java.time.ZoneId
import kotlin.coroutines.resume

class SystemDeviceServices(
    private val context: Context,
    private val shell: ShellRunner
) {
    fun execute(name: String, args: JsonObject): ToolResult? = when (name) {
        "time_now" -> timeNow(args)
        "sms_send" -> smsSend(args)
        "phone_call" -> phoneCall(args)
        "open_app" -> openApp(args)
        "torch_set" -> torchSet(args)
        "wifi_panel" -> wifiPanel()
        "bluetooth_panel" -> bluetoothPanel()
        "notification_send" -> notificationSend(args)
        else -> null
    }

    private fun timeNow(args: JsonObject): ToolResult {
        val zoneText = args.str("zone").trim()
        val zone = try {
            if (zoneText.isEmpty()) ZoneId.systemDefault() else ZoneId.of(zoneText)
        } catch (_: Exception) {
            return ToolResult.err("error: unknown zone '$zoneText' (use IANA name like Asia/Bangkok or leave empty)")
        }
        val now = System.currentTimeMillis()
        val formatted = DeviceCommon.formatEpoch(now, zone)
        return ToolResult.ok("Now: $formatted (epochMillis=$now, zone=${zone.id})")
    }

    private fun smsSend(args: JsonObject): ToolResult {
        if (!DeviceCommon.has(context, Manifest.permission.SEND_SMS)) {
            return DeviceCommon.denied("SEND_SMS", "sms_send")
        }
        val phone = args.str("phone").trim()
        val message = args.str("message").trim()
        if (phone.isEmpty()) return ToolResult.err("error: sms_send needs a phone number")
        if (message.isEmpty()) return ToolResult.err("error: sms_send needs a message")
        return try {
            val manager = if (Build.VERSION.SDK_INT >= 31) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION") SmsManager.getDefault()
            }
            val parts = manager.divideMessage(message)
            manager.sendMultipartTextMessage(phone, null, parts, null, null)
            ToolResult.ok("SMS sent to $phone (${message.length} chars).")
        } catch (e: Exception) {
            ToolResult.err("error: sms_send failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
    }

    private fun phoneCall(args: JsonObject): ToolResult {
        val rawNumber = args.str("number").trim()
        val number = rawNumber.replace(Regex("[\\s\\-()]"), "")
        if (number.isEmpty()) return ToolResult.err("error: phone_call needs a phone number")
        val hasCallPerm = DeviceCommon.has(context, Manifest.permission.CALL_PHONE)
        val intent = Intent(if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL).apply {
            data = ("tel:" + Uri.encode(number)).toUri()
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            if (hasCallPerm) ToolResult.ok("Calling $number…")
            else ToolResult.ok("Opening dialer for $number (CALL_PHONE permission not granted, so the user taps Call).")
        } catch (e: Exception) {
            ToolResult.err("error: phone_call failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
    }

    private fun openApp(args: JsonObject): ToolResult {
        val query = args.str("query").trim().ifBlank { args.str("package").trim() }
        val pkg = args.str("package").trim()
        if (query.isEmpty() && pkg.isEmpty()) return ToolResult.err("error: open_app needs query (app name) or package")
        val pm = context.packageManager
        val targetPackage: String
        val targetLabel: String
        if (pkg.isNotEmpty()) {
            val label = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
            targetPackage = pkg
            targetLabel = label
        } else {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(launcherIntent, 0)
            val match = resolved.firstOrNull {
                it.loadLabel(pm).toString().contains(query, ignoreCase = true) ||
                    it.activityInfo.packageName.contains(query, ignoreCase = true)
            } ?: return ToolResult.err("error: no installed app matches '$query'")
            targetPackage = match.activityInfo.packageName
            targetLabel = match.loadLabel(pm).toString()
        }
        val launchIntent = pm.getLaunchIntentForPackage(targetPackage)
            ?: return ToolResult.err("error: app '$targetLabel' ($targetPackage) has no launcher screen to open")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(launchIntent)
            ToolResult.ok("Opened $targetLabel ($targetPackage).")
        } catch (e: Exception) {
            ToolResult.err("error: open_app failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
    }

    private fun torchSet(args: JsonObject): ToolResult {
        val on = args.bool("on", false)
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                val characteristics = cameraManager.getCameraCharacteristics(id)
                characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return ToolResult.err("error: this device has no camera flash to use as a torch")
            cameraManager.setTorchMode(cameraId, on)
            ToolResult.ok("Torch ${if (on) "on" else "off"}.")
        } catch (e: Exception) {
            ToolResult.err("error: torch_set failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
    }

    private fun wifiPanel(): ToolResult = openPanel(
        panelIntent = null,
        fallbackAction = Settings.ACTION_WIFI_SETTINGS,
        label = "Wi-Fi"
    )

    private fun bluetoothPanel(): ToolResult = openPanel(
        panelIntent = null,
        fallbackAction = Settings.ACTION_BLUETOOTH_SETTINGS,
        label = "Bluetooth"
    )

    private fun openPanel(panelIntent: Intent?, fallbackAction: String, label: String): ToolResult {
        val intent = panelIntent ?: Intent(fallbackAction)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            ToolResult.ok("Opened $label settings. Android requires the user to flip the switch there (or use device_settings_put via root).")
        } catch (e: Exception) {
            ToolResult.err("error: opening $label panel failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
    }

    private fun validNamespace(raw: String): String? {
        val ns = raw.trim().lowercase()
        return if (ns in setOf("system", "secure", "global")) ns else null
    }

    private fun validSettingKey(raw: String): String? {
        val key = raw.trim()
        return if (Regex("^[a-z0-9_]+$").matches(key)) key else null
    }

    private suspend fun settingsGet(args: JsonObject): ToolResult {
        val namespace = validNamespace(args.str("namespace").ifBlank { "global" })
            ?: return ToolResult.err("error: namespace must be system, secure, or global")
        val key = validSettingKey(args.str("key"))
            ?: return ToolResult.err("error: setting key must match [a-z0-9_]+")
        val result = shell.exec("settings get $namespace $key", timeoutSec = 30)
        val value = result.output.trim()
        return if (result.exitCode == 0) equivalentSetting(namespace, key, value)
        else ToolResult.err("error: settings get failed (exit=${result.exitCode}, shell=${result.mode}): ${result.output.take(2000)}")
    }

    private fun equivalentSetting(namespace: String, key: String, value: String): ToolResult =
        ToolResult.ok("$namespace.$key = ${value.ifEmpty { "(empty)" }}")

    private suspend fun settingsPut(args: JsonObject): ToolResult {
        val namespace = validNamespace(args.str("namespace").ifBlank { "global" })
            ?: return ToolResult.err("error: namespace must be system, secure, or global")
        val key = validSettingKey(args.str("key"))
            ?: return ToolResult.err("error: setting key must match [a-z0-9_]+")
        val value = args.str("value")
        if ("\n" in value || "\r" in value) return ToolResult.err("error: setting value must be a single line")
        val result = shell.exec("settings put $namespace $key ${RootShell.shellQuote(value)}", timeoutSec = 30)
        return if (result.exitCode == 0) ToolResult.ok("Set $namespace.$key = $value (via ${result.mode}).")
        else ToolResult.err("error: settings put failed (exit=${result.exitCode}, shell=${result.mode}): ${result.output.take(2000)}")
    }

    private fun notificationSend(args: JsonObject): ToolResult {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return DeviceCommon.denied("POST_NOTIFICATIONS", "notification_send")
        }
        val title = args.str("title").trim().ifBlank { "Atlas" }
        val message = args.str("message").trim()
        if (message.isEmpty()) return ToolResult.err("error: notification_send needs a message")
        ensureAtlasChannel(context)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context, 424242, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, ReminderReceiver.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(args.intOrNull("id") ?: 4242, notification)
            ToolResult.ok("Notification shown: $title")
        } catch (e: Exception) {
            ToolResult.err("error: notification_send failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
    }

    private suspend fun locationCurrent(args: JsonObject): ToolResult {
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return DeviceCommon.denied("ACCESS_FINE_LOCATION", "location_current")
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) return ToolResult.err("error: location is turned off on this device")
        val last = providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
        val fix = last ?: requestSingleFix(manager, providers.first())
        return if (fix == null) {
            ToolResult.err("error: could not get a location fix (provider may need a moment outdoors or location history is empty)")
        } else {
            ToolResult.ok(
                "Location: lat=${fix.latitude}, lng=${fix.longitude}, provider=${fix.provider}, " +
                    "accuracyM=${fix.accuracy}, at=${DeviceCommon.formatEpoch(fix.time)}"
            )
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun requestSingleFix(manager: LocationManager, provider: String): Location? =
        suspendCancellableCoroutine { continuation ->
            val handler = Handler(Looper.getMainLooper())
            var done = false
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (done) return
                    done = true
                    runCatching { manager.removeUpdates(this) }
                    if (continuation.isActive) continuation.resume(location)
                }
                override fun onProviderDisabled(provider: String) {}
                override fun onProviderEnabled(provider: String) {}
                @Deprecated("deprecated in API 29")
                override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
            }
            val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (!hasFine && !hasCoarse) {
                if (continuation.isActive) continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            try {
                manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            } catch (_: Exception) {
                if (continuation.isActive) continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            handler.postDelayed({
                if (!done) {
                    done = true
                    runCatching { manager.removeUpdates(listener) }
                    if (continuation.isActive) continuation.resume(null)
                }
            }, 12_000L)
            continuation.invokeOnCancellation {
                done = true
                runCatching { manager.removeUpdates(listener) }
            }
        }

    private fun photosList(args: JsonObject): ToolResult {
        val permission = DeviceCommon.mediaImagesPermission()
        if (!DeviceCommon.has(context, permission)) {
            return DeviceCommon.denied(DeviceCommon.manifestPermName(permission), "photos_list")
        }
        val query = args.str("query").trim()
        val limit = (args.intOrNull("limit") ?: 20).coerceIn(1, 100)
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.DATE_ADDED
        )
        val selection = if (query.isEmpty()) null else MediaStore.Images.Media.DISPLAY_NAME + " LIKE ?"
        val selectionArgs = if (query.isEmpty()) null else arrayOf("%$query%")
        val rows = mutableListOf<String>()
        try {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, selection, selectionArgs,
                MediaStore.Images.Media.DATE_ADDED + " DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && rows.size < limit) {
                    val id = cursor.getLong(0)
                    val name = cursor.getString(1).orEmpty()
                    val size = cursor.getLong(2)
                    val addedSec = cursor.getLong(3)
                    val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                    rows += "#$id $name (${size} bytes, added ${DeviceCommon.formatEpoch(addedSec * 1000L)}) uri=$uri"
                }
            }
        } catch (e: Exception) {
            return ToolResult.err("error: photos_list failed: ${e::class.simpleName}: ${e.message ?: "unknown error"}")
        }
        return ToolResult.ok(
            if (rows.isEmpty()) "No photos found${if (query.isNotEmpty()) " matching '$query'" else ""}."
            else "Photos (${rows.size}):\n" + rows.joinToString("\n")
        )
    }


    suspend fun executeSuspending(name: String, args: JsonObject): ToolResult? = when (name) {
        "device_settings_get" -> settingsGet(args)
        "device_settings_put" -> settingsPut(args)
        "location_current" -> locationCurrent(args)
        else -> null
    }
}