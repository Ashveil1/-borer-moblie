package com.example.runtime

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLong

object LiveScreenShareBridge {
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    @Volatile
    var onJpegFrame: ((ByteArray) -> Unit)? = null

    @Volatile
    var onProjectionStopped: (() -> Unit)? = null

    fun start(context: Context, resultCode: Int, data: Intent) {
        val appCtx = context.applicationContext
        val intent = Intent(appCtx, LiveScreenShareService::class.java).apply {
            action = LiveScreenShareService.ACTION_START
            putExtra(LiveScreenShareService.EXTRA_RESULT_CODE, resultCode)
            putExtra(LiveScreenShareService.EXTRA_RESULT_DATA, data)
        }
        ContextCompat.startForegroundService(appCtx, intent)
    }

    fun stop(context: Context) {
        val appCtx = context.applicationContext
        runCatching { appCtx.stopService(Intent(appCtx, LiveScreenShareService::class.java)) }
        _active.value = false
    }

    internal fun setActive(active: Boolean) {
        _active.value = active
    }
}

class LiveScreenShareService : Service() {
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val lastFrameSentMs = AtomicLong(0L)
    private var currentWidth = 720
    private var currentHeight = 1280
    private var currentDensity = 320

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            cleanupProjection()
            LiveScreenShareBridge.setActive(false)
            LiveScreenShareBridge.onProjectionStopped?.invoke()
            stopForegroundAndSelf()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            val scaled = scaleDimensions(width, height, MAX_CAPTURE_EDGE)
            if (scaled.first == currentWidth && scaled.second == currentHeight) return
            currentWidth = scaled.first
            currentHeight = scaled.second
            captureHandler?.post { recreateSurfaceAndDisplay() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            cleanupProjection()
            LiveScreenShareBridge.setActive(false)
            LiveScreenShareBridge.onProjectionStopped?.invoke()
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        val startedFg = runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            true
        }.getOrDefault(false)

        if (!startedFg) {
            LiveScreenShareBridge.setActive(false)
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val resultData = intent?.let {
            IntentCompat.getParcelableExtra(it, EXTRA_RESULT_DATA, Intent::class.java)
        }
        if (resultCode != Activity.RESULT_OK || resultData == null) {
            LiveScreenShareBridge.setActive(false)
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }

        cleanupProjection()
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        val projection = runCatching { mpm?.getMediaProjection(resultCode, resultData) }.getOrNull()
        if (projection == null) {
            LiveScreenShareBridge.setActive(false)
            stopForegroundAndSelf()
            return START_NOT_STICKY
        }

        mediaProjection = projection
        val thread = HandlerThread("borer_screen_share").apply { start() }
        handlerThread = thread
        val handler = Handler(thread.looper)
        captureHandler = handler

        val (rawW, rawH, dpi) = resolveDisplaySize()
        val scaled = scaleDimensions(rawW, rawH, MAX_CAPTURE_EDGE)
        currentWidth = scaled.first
        currentHeight = scaled.second
        currentDensity = dpi

        projection.registerCallback(projectionCallback, handler)
        setupReaderAndDisplay(projection, handler)
        LiveScreenShareBridge.setActive(true)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        cleanupProjection()
        LiveScreenShareBridge.setActive(false)
        super.onDestroy()
    }

    private fun resolveDisplaySize(): Triple<Int, Int, Int> {
        val dpi = resources.displayMetrics.densityDpi.coerceAtLeast(160)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            val bounds = runCatching { wm?.maximumWindowMetrics?.bounds }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return Triple(bounds.width(), bounds.height(), dpi)
            }
        }
        val dm = resources.displayMetrics
        return Triple(dm.widthPixels.coerceAtLeast(360), dm.heightPixels.coerceAtLeast(640), dpi)
    }

    private fun scaleDimensions(w: Int, h: Int, maxEdge: Int): Pair<Int, Int> {
        val maxDim = maxOf(w, h).coerceAtLeast(1)
        if (maxDim <= maxEdge) return (w and 1.inv()).coerceAtLeast(2) to (h and 1.inv()).coerceAtLeast(2)
        val scale = maxEdge.toFloat() / maxDim.toFloat()
        val sw = ((w * scale).toInt() and 1.inv()).coerceAtLeast(2)
        val sh = ((h * scale).toInt() and 1.inv()).coerceAtLeast(2)
        return sw to sh
    }

    private fun setupReaderAndDisplay(projection: MediaProjection, handler: Handler) {
        val reader = ImageReader.newInstance(currentWidth, currentHeight, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r ->
            val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrameSentMs.get() < FRAME_INTERVAL_MS) return@setOnImageAvailableListener
                val plane = img.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val buffer = plane.buffer ?: return@setOnImageAvailableListener
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                if (pixelStride <= 0) return@setOnImageAvailableListener
                val rowPadding = rowStride - pixelStride * img.width
                val bitmapWidth = img.width + rowPadding / pixelStride
                val rawBmp = Bitmap.createBitmap(bitmapWidth, img.height, Bitmap.Config.ARGB_8888)
                rawBmp.copyPixelsFromBuffer(buffer)
                val cropped = if (bitmapWidth != img.width) {
                    Bitmap.createBitmap(rawBmp, 0, 0, img.width, img.height).also { rawBmp.recycle() }
                } else {
                    rawBmp
                }
                val out = ByteArrayOutputStream()
                cropped.compress(Bitmap.CompressFormat.JPEG, 70, out)
                cropped.recycle()
                val bytes = out.toByteArray()
                if (bytes.isNotEmpty()) {
                    lastFrameSentMs.set(now)
                    LiveScreenShareBridge.onJpegFrame?.invoke(bytes)
                }
            } catch (_: Throwable) {
            } finally {
                img.close()
            }
        }, handler)
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "BorerLiveScreenShare",
            currentWidth,
            currentHeight,
            currentDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
    }

    private fun recreateSurfaceAndDisplay() {
        val proj = mediaProjection ?: return
        val handler = captureHandler ?: return
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        setupReaderAndDisplay(proj, handler)
    }

    private fun cleanupProjection() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        runCatching { handlerThread?.quitSafely() }
        handlerThread = null
        captureHandler = null
    }

    private fun stopForegroundAndSelf() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Live Screen Share",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Streams device screen frames to active Gemini Live session."
                setShowBadge(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            200,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            201,
            Intent(this, LiveScreenShareService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_borer)
            .setContentTitle("Borer Live · Sharing screen")
            .setContentText("Your assistant can see your screen in real time.")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Stop sharing", stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "borer_live_screen_share"
        private const val NOTIFICATION_ID = 4202
        private const val MAX_CAPTURE_EDGE = 1024
        private const val FRAME_INTERVAL_MS = 950L

        const val ACTION_START = "com.example.runtime.ACTION_START_SCREEN_SHARE"
        const val ACTION_STOP = "com.example.runtime.ACTION_STOP_SCREEN_SHARE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
    }
}
