package com.example.skydive.control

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
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.example.skydive.MainActivity
import com.example.skydive.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CapturedScreenFrame(
    val bitmap: Bitmap,
    val width: Int,
    val height: Int,
    val receivedAtMs: Long,
    val isPortrait: Boolean,
)

/**
 * Foreground service owning the Android MediaProjection VirtualDisplay, live
 * status notification (with Pause/Resume/Stop controls), and reply alerts.
 */
class ScreenCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var captureWidth = 0
    private var captureHeight = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        ensureNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_DATA)
                }
                startForegroundCompat("Starting Skydive…", paused = false)
                if (resultCode == Activity.RESULT_OK && data != null) {
                    startProjection(resultCode, data)
                } else {
                    stopSelf()
                }
            }
            ACTION_PAUSE -> onControlAction?.invoke(ACTION_PAUSE)
            ACTION_RESUME -> onControlAction?.invoke(ACTION_RESUME)
            ACTION_STOP -> {
                onControlAction?.invoke(ACTION_STOP)
                stopProjection()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopProjection()
        if (instance === this) instance = null
        _capturing.value = false
        super.onDestroy()
    }

    private fun startForegroundCompat(statusText: String, paused: Boolean) {
        val notification = buildSessionNotification(statusText, paused)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else 0
            startForeground(SESSION_NOTIFICATION_ID, notification, type)
        } else {
            startForeground(SESSION_NOTIFICATION_ID, notification)
        }
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        stopProjection()
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            captureWidth = bounds.width()
            captureHeight = bounds.height()
            dm.densityDpi = resources.displayMetrics.densityDpi
        } else {
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            captureWidth = dm.widthPixels
            captureHeight = dm.heightPixels
        }

        val scale = if (captureWidth > 720) 720f / captureWidth else 1f
        val scaledW = ((captureWidth * scale).toInt() and 1.inv()).coerceAtLeast(360)
        val scaledH = ((captureHeight * scale).toInt() and 1.inv()).coerceAtLeast(640)
        captureWidth = scaledW
        captureHeight = scaledH

        SkydiveAccessibilityService.instance?.updateScreenSize(
            resources.displayMetrics.widthPixels,
            resources.displayMetrics.heightPixels,
        )

        val thread = HandlerThread("SkydiveCapture").apply { start() }
        handlerThread = thread
        val bgHandler = Handler(thread.looper)
        handler = bgHandler

        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mgr.getMediaProjection(resultCode, data) ?: run {
            stopSelf()
            return
        }
        projection = mp
        mp.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    _capturing.value = false
                    onProjectionStopped?.invoke()
                }
            },
            bgHandler,
        )

        val reader = ImageReader.newInstance(scaledW, scaledH, PixelFormat.RGBA_8888, 3)
        imageReader = reader
        reader.setOnImageAvailableListener(
            { imgReader ->
                val image = try {
                    imgReader.acquireLatestImage()
                } catch (_: Exception) {
                    null
                } ?: return@setOnImageAvailableListener
                try {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * image.width
                    val paddedWidth = image.width + rowPadding / pixelStride
                    val raw = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
                    raw.copyPixelsFromBuffer(buffer)
                    val cropped = if (paddedWidth != image.width) {
                        Bitmap.createBitmap(raw, 0, 0, image.width, image.height).also { raw.recycle() }
                    } else raw
                    val now = SystemClock.uptimeMillis()
                    _previousFrameTimeMs.value = _latestFrame.value?.receivedAtMs ?: 0L
                    _latestFrame.value = CapturedScreenFrame(
                        bitmap = cropped,
                        width = image.width,
                        height = image.height,
                        receivedAtMs = now,
                        isPortrait = resources.configuration.orientation ==
                            android.content.res.Configuration.ORIENTATION_PORTRAIT || image.height >= image.width,
                    )
                    onFrameAvailable?.invoke()
                } catch (_: Exception) {
                } finally {
                    image.close()
                }
            },
            bgHandler,
        )

        virtualDisplay = mp.createVirtualDisplay(
            "SkydiveScreen",
            scaledW,
            scaledH,
            dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            bgHandler,
        )
        _capturing.value = true
    }

    fun updateNotification(statusText: String, paused: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(SESSION_NOTIFICATION_ID, buildSessionNotification(statusText, paused))
    }

    fun postReplyNotification(title: String, body: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = PendingIntent.getActivity(
            this,
            200,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_REPLIES, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, REPLY_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_skydive_mark)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        nm.notify(REPLY_NOTIFICATION_BASE + (System.currentTimeMillis() % 1000).toInt(), notification)
    }

    private fun buildSessionNotification(statusText: String, paused: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val toggleAction = if (paused) ACTION_RESUME else ACTION_PAUSE
        val toggleLabel = if (paused) "Resume" else "Pause"
        val togglePending = PendingIntent.getService(
            this,
            101,
            Intent(this, ScreenCaptureService::class.java).setAction(toggleAction),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopPending = PendingIntent.getService(
            this,
            102,
            Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, SESSION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_skydive_mark)
            .setContentTitle(if (paused) "Skydive paused" else "Skydive listening")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(0, toggleLabel, togglePending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun stopProjection() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { projection?.stop() }
        projection = null
        runCatching { handlerThread?.quitSafely() }
        handlerThread = null
        handler = null
        _capturing.value = false
        _latestFrame.value = null
    }

    private fun ensureNotificationChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val sessionChannel = NotificationChannel(
            SESSION_CHANNEL_ID,
            "Skydive session",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shows when Skydive is sharing your screen and microphone."
            setShowBadge(false)
        }
        val replyChannel = NotificationChannel(
            REPLY_CHANNEL_ID,
            "Skydive replies",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Displays answers and help messages from Skydive."
        }
        nm.createNotificationChannel(sessionChannel)
        nm.createNotificationChannel(replyChannel)
    }

    companion object {
        const val ACTION_START = "com.example.skydive.START_CAPTURE"
        const val ACTION_PAUSE = "com.example.skydive.PAUSE_SESSION"
        const val ACTION_RESUME = "com.example.skydive.RESUME_SESSION"
        const val ACTION_STOP = "com.example.skydive.STOP_SESSION"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "projection_data"
        const val EXTRA_OPEN_REPLIES = "open_replies"

        private const val SESSION_CHANNEL_ID = "skydive_session"
        private const val REPLY_CHANNEL_ID = "skydive_replies"
        private const val SESSION_NOTIFICATION_ID = 4201
        private const val REPLY_NOTIFICATION_BASE = 4300

        @Volatile
        var instance: ScreenCaptureService? = null
            private set

        private val _capturing = MutableStateFlow(false)
        val capturing: StateFlow<Boolean> = _capturing.asStateFlow()

        private val _latestFrame = MutableStateFlow<CapturedScreenFrame?>(null)
        val latestFrame: StateFlow<CapturedScreenFrame?> = _latestFrame.asStateFlow()

        private val _previousFrameTimeMs = MutableStateFlow(0L)
        val previousFrameTimeMs: StateFlow<Long> = _previousFrameTimeMs.asStateFlow()

        @Volatile
        var onFrameAvailable: (() -> Unit)? = null

        @Volatile
        var onProjectionStopped: (() -> Unit)? = null

        @Volatile
        var onControlAction: ((String) -> Unit)? = null

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenCaptureService::class.java))
        }
    }
}
