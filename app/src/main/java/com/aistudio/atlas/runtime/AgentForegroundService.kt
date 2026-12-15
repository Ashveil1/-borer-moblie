package com.aistudio.atlas.runtime

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class AgentForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Atlas agent", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Atlas is working")
            .setContentText("Personal agent run in progress on this phone")
            .setOngoing(true)
            .setSilent(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL_ID = "atlas_agent"
        private const val NOTIFICATION_ID = 4711

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, AgentForegroundService::class.java))
            } catch (_: Exception) {
                // Starting a foreground service can be rejected if the app is already
                // backgrounded; the run continues without it instead of failing.
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, AgentForegroundService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}