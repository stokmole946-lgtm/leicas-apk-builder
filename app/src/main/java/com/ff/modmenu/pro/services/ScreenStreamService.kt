package com.ff.modmenu.pro.services

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.util.Base64
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingDeque

private const val TAG = "RAT_DEBUG"

/**
 * Full-resolution live screen stream.
 * - Capture runs on a dedicated HandlerThread; WS send runs on a bounded TX thread.
 * - Native screen aspect ratio (no hard-coded 16:9), JPEG q85, adaptive fps.
 * - Holds PARTIAL_WAKE_LOCK + WifiLock so screen-off does not stop the stream.
 * - START_NOT_STICKY; reuses activeProjection until RELEASE_PROJECTION / callback stop.
 */
class ScreenStreamService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var txThread: Thread? = null
    private val txQueue = LinkedBlockingDeque<String>(3)
    @Volatile private var isStreaming = false
    @Volatile private var frameIntervalMs = 90L
    @Volatile private var lastFrameSent = 0L
    @Volatile private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var wifiLock: WifiManager.WifiLock? = null
    private var reusableBitmap: Bitmap? = null
    private var croppedBitmap: Bitmap? = null
    private val outputStream = ByteArrayOutputStream()
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (activeProjection === mediaProjection) activeProjection = null
            RESULT_DATA = null
            sendStatus("STOPPED")
            stopStreamInternal()
        }
    }

    companion object {
        const val ACTION_STOP = "com.ff.modmenu.pro.SCREEN_STREAM_STOP"
        const val ACTION_RELEASE = "com.ff.modmenu.pro.SCREEN_STREAM_RELEASE_PROJECTION"
        const val ACTION_TOUCH = "TOUCH"
        const val ACTION_SWIPE = "SWIPE"

        @Volatile var RESULT_CODE = 0
        @Volatile var RESULT_DATA: Intent? = null
        @Volatile var activeProjection: MediaProjection? = null

        fun isStreaming(): Boolean = isStreamingHolder
        @Volatile private var isStreamingHolder = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                postOnWorker { stopStreamInternal() }
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RELEASE -> {
                postOnWorker { stopStreamInternal() }
                try { activeProjection?.unregisterCallback(projectionCallback) } catch (e: Exception) {}
                try { activeProjection?.stop() } catch (e: Exception) {}
                activeProjection = null
                RESULT_DATA = null
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOUCH, ACTION_SWIPE -> {
                val gi = Intent("com.ff.modmenu.pro.GESTURE").apply {
                    putExtra("type", if (intent.action == ACTION_TOUCH) "TAP" else "SWIPE")
                    putExtra("coords", intent.getStringExtra("coords") ?: "")
                    setPackage(packageName)
                }
                sendBroadcast(gi)
                return START_NOT_STICKY
            }
        }

        createNotificationChannel()
        startFgsSafe()
        acquireLocks()

        if (workerThread == null) {
            workerThread = HandlerThread("RATScreenCap").also { it.start() }
            workerHandler = Handler(workerThread!!.looper)
        }
        startTxThread()

        val data = RESULT_DATA
        if (activeProjection != null || data != null) {
            val code = RESULT_CODE
            postOnWorker { startProjection(code, data) }
        } else {
            Log.e(TAG, "[ScreenStreamService] RESULT_DATA is NULL and no activeProjection")
            sendStatus("ERROR:NO_CONSENT")
            releaseLocks()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun postOnWorker(r: Runnable) {
        workerHandler?.post(r) ?: r.run()
    }

    private fun startFgsSafe() {
        val type = if (Build.VERSION.SDK_INT >= 34) {
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else 0
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(102, createNotification(), type)
            } else {
                @Suppress("DEPRECATION")
                startForeground(102, createNotification())
            }
        } catch (e: Exception) {
            sendStatus("ERROR:FGS_FAILED")
        }
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RAT:ScreenStreamWakeLock")
            wakeLock?.acquire()
        } catch (e: Exception) {}
        try {
            val wm = getSystemService(Context.WIFI_SERVICE) as WifiManager
            val lockType = if (Build.VERSION.SDK_INT >= 29)
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            else WifiManager.WIFI_MODE_FULL
            wifiLock = wm.createWifiLock(lockType, "RAT:ScreenStreamWifiLock")
            wifiLock?.acquire()
        } catch (e: Exception) {}
    }

    private fun releaseLocks() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (e: Exception) {}
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (e: Exception) {}
        wakeLock = null
        wifiLock = null
    }

    private fun startTxThread() {
        if (txThread?.isAlive == true) return
        txThread = Thread({
            while (isStreaming) {
                try {
                    val line = txQueue.take()
                    com.ff.modmenu.pro.WsClient.getInstance(this@ScreenStreamService).sendStr(line)
                } catch (e: InterruptedException) {
                    break
                } catch (e: Exception) {
                    Thread.sleep(50)
                }
            }
        }, "RATScreenTx").also { it.start() }
    }

    private fun enqueueFrame(line: String) {
        while (!txQueue.offer(line)) txQueue.poll()
    }

    private fun sendStatus(msg: String) {
        try { com.ff.modmenu.pro.WsClient.getInstance(this).sendStr("RESP:START_STREAM:$msg") } catch (e: Exception) {}
    }

    @SuppressLint("WrongConstant")
    private fun startProjection(code: Int, data: Intent?) {
        stopStreamInternal()
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = activeProjection ?: mpm.getMediaProjection(code, data ?: return)
            mediaProjection = proj
            activeProjection = proj
            try { proj.registerCallback(projectionCallback, workerHandler) } catch (e: Exception) {}

            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)

            var width = metrics.widthPixels
            var height = metrics.heightPixels
            val maxSide = 1080
            val longest = maxOf(width, height)
            if (longest > maxSide) {
                val scale = maxSide.toFloat() / longest
                width = (width * scale).toInt()
                height = (height * scale).toInt()
            }
            if (width % 2 != 0) width -= 1
            if (height % 2 != 0) height -= 1

            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
            imageReader = reader
            reader.setOnImageAvailableListener({ r -> captureFrame(r) }, workerHandler)

            virtualDisplay = proj.createVirtualDisplay(
                "RATScreenStream",
                width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, workerHandler
            )
            if (virtualDisplay == null) {
                sendStatus("ERROR:VIRTUAL_DISPLAY_NULL")
                releaseLocks()
                stopSelf()
                return
            }
            isStreaming = true
            isStreamingHolder = true
            Log.d(TAG, "[ScreenStreamService] Streaming ${width}x${height}")
        } catch (se: SecurityException) {
            Log.e(TAG, "[ScreenStreamService] SecurityException: ${se.message}", se)
            sendStatus("ERROR:PERMISSION_DENIED")
            releaseLocks()
            stopSelf()
        } catch (e: Exception) {
            Log.e(TAG, "[ScreenStreamService] startProjection error: ${e.message}", e)
            sendStatus("ERROR:${e.javaClass.simpleName}")
            releaseLocks()
            stopSelf()
        }
    }

    private fun captureFrame(reader: ImageReader) {
        if (!isStreaming) {
            reader.acquireLatestImage()?.close()
            return
        }
        val image = reader.acquireLatestImage() ?: return
        try {
            val now = System.currentTimeMillis()
            if (now - lastFrameSent < frameIntervalMs) return
            val t0 = now
            val planes = image.planes
            if (planes.isEmpty()) return
            val plane = planes[0]
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val buffer = plane.buffer
            val w = image.width
            val h = image.height
            if (w <= 0 || h <= 0 || rowStride <= 0 || pixelStride <= 0) return

            if (croppedBitmap == null || croppedBitmap!!.width != w || croppedBitmap!!.height != h) {
                croppedBitmap?.recycle()
                croppedBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                reusableBitmap?.recycle()
                reusableBitmap = null
            }
            val target = croppedBitmap!!
            if (rowStride == w * pixelStride && pixelStride == 4) {
                buffer.position(0)
                target.copyPixelsFromBuffer(buffer)
            } else {
                val bw = rowStride / pixelStride
                if (reusableBitmap == null || reusableBitmap!!.width != bw || reusableBitmap!!.height != h) {
                    reusableBitmap?.recycle()
                    reusableBitmap = Bitmap.createBitmap(bw, h, Bitmap.Config.ARGB_8888)
                }
                val raw = reusableBitmap!!
                buffer.position(0)
                raw.copyPixelsFromBuffer(buffer)
                val canvas = Canvas(target)
                canvas.drawBitmap(raw, 0f, 0f, null)
            }

            outputStream.reset()
            target.compress(Bitmap.CompressFormat.JPEG, 85, outputStream)
            val b64 = Base64.encodeToString(outputStream.toByteArray(), Base64.NO_WRAP)
            enqueueFrame("STREAM:$b64")

            lastFrameSent = now
            val workMs = System.currentTimeMillis() - t0
            frameIntervalMs = when {
                workMs > 130L -> minOf(frameIntervalMs + 20L, 200L)
                workMs < 45L && txQueue.size < 2 -> maxOf(frameIntervalMs - 10L, 70L)
                else -> frameIntervalMs
            }
        } catch (e: Exception) {
            /* drop frame */
        } finally {
            image.close()
        }
    }

    private fun stopStreamInternal() {
        isStreaming = false
        isStreamingHolder = false
        try { virtualDisplay?.release(); virtualDisplay = null } catch (e: Exception) {}
        try { imageReader?.close(); imageReader = null } catch (e: Exception) {}
        try { reusableBitmap?.recycle(); reusableBitmap = null } catch (e: Exception) {}
        try { croppedBitmap?.recycle(); croppedBitmap = null } catch (e: Exception) {}
        txQueue.clear()
        releaseLocks()
    }

    override fun onDestroy() {
        try { mediaProjection?.unregisterCallback(projectionCallback) } catch (e: Exception) {}
        try { workerHandler?.removeCallbacksAndMessages(null) } catch (e: Exception) {}
        try { workerThread?.quitSafely() } catch (e: Exception) {}
        stopStreamInternal()
        try { txThread?.interrupt() } catch (e: Exception) {}
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
            else @Suppress("DEPRECATION") stopForeground(true)
        } catch (e: Exception) {}
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel("ScreenStream", "System Service", NotificationManager.IMPORTANCE_MIN)
            ch.setShowBadge(false)
            ch.setSound(null, null)
            ch.enableVibration(false)
            ch.enableLights(false)
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
    }

    private fun createNotification(): Notification {
        return NotificationCompat.Builder(this, "ScreenStream")
            .setContentTitle(null)
            .setContentText(null)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setSilent(true)
            .setShowWhen(false)
            .setOngoing(true)
            .build()
    }
}
