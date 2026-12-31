package com.ff.modmenu.pro.services

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.ImageReader
import android.media.MediaRecorder
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.util.Base64
import android.util.Range
import android.view.Display
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ff.modmenu.pro.WsClient
import com.ff.modmenu.pro.utils.CameraUtils
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Live camera + microphone stream.
 * - All camera2 work runs on a dedicated HandlerThread (never main thread).
 * - Raw JPEG bytes from ImageReader are sent directly (no Bitmap decode/recompress -> no blur).
 * - Bounded TX queue drops oldest frames instead of blocking the camera callback.
 * - Holds PARTIAL_WAKE_LOCK + WifiLock so streaming survives screen-off.
 * - Supports live front/back switching via LIVE_CAM_SWITCH without stopping the stream.
 */
class LiveCameraService : Service() {

    private var cameraManager: CameraManager? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var audioRecord: AudioRecord? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var txThread: Thread? = null
    private var audioThread: Thread? = null
    private val txQueue = LinkedBlockingDeque<String>(3)
    private val isRunning = AtomicBoolean(false)
    private val isSwitching = AtomicBoolean(false)
    private val recoverAttempts = AtomicInteger(0)
    @Volatile private var lastFrameSent = 0L
    @Volatile private var lastAudioSent = 0L
    @Volatile private var frameIntervalMs = 100L
    @Volatile private var activeWidth = 0
    @Volatile private var activeHeight = 0
    @Volatile private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var wifiLock: WifiManager.WifiLock? = null

    companion object {
        const val ACTION_STOP = "com.ff.modmenu.pro.LIVE_CAM_STOP"
        const val ACTION_SWITCH = "com.ff.modmenu.pro.LIVE_CAM_SWITCH"
        const val EXTRA_CAMERA_ID = "CAMERA_ID"
        const val EXTRA_QUALITY = "QUALITY"

        @Volatile var currentCameraId = "1"
        @Volatile var currentQuality = "balanced"
        @Volatile var activeInstance: LiveCameraService? = null

        private const val AUDIO_INTERVAL_MS = 130L
        private const val NOTIF_ID = 2001

        data class Profile(val w: Int, val h: Int, val quality: Int)
        private val PROFILES = mapOf(
            "low" to Profile(480, 360, 75),
            "balanced" to Profile(640, 480, 85),
            "hd" to Profile(1280, 720, 90)
        )

        fun isActive(): Boolean = activeInstance?.isRunning?.get() == true

        fun requestSwitch(cameraId: String, quality: String? = null) {
            val inst = activeInstance ?: return
            val i = Intent(inst, LiveCameraService::class.java).apply {
                action = ACTION_SWITCH
                putExtra(EXTRA_CAMERA_ID, cameraId)
                if (quality != null) putExtra(EXTRA_QUALITY, quality)
            }
            inst.startService(i)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                postOnWorker { shutdownInternal(true) }
                return START_NOT_STICKY
            }
            ACTION_SWITCH -> {
                val camId = intent.getStringExtra(EXTRA_CAMERA_ID) ?: currentCameraId
                val quality = intent.getStringExtra(EXTRA_QUALITY)
                postOnWorker { switchCameraInternal(camId, quality) }
                return START_NOT_STICKY
            }
        }

        val requestedId = intent?.getStringExtra(EXTRA_CAMERA_ID)
        val requestedQuality = intent?.getStringExtra(EXTRA_QUALITY)

        // Already running: an extra START acts as a switch, never a blind ignore.
        if (isRunning.get()) {
            if (requestedId != null || requestedQuality != null) {
                postOnWorker { switchCameraInternal(requestedId ?: currentCameraId, requestedQuality) }
            }
            return START_STICKY
        }

        currentCameraId = requestedId ?: "1"
        currentQuality = (requestedQuality ?: "balanced").lowercase()
        createNotificationChannel()
        startFgsSafe()
        acquireLocks()
        isRunning.set(true)
        activeInstance = this

        workerThread = HandlerThread("RATLiveCam").also { it.start() }
        workerHandler = Handler(workerThread!!.looper)
        startTxThread()
        postOnWorker { openCameraInternal(currentCameraId) }
        startAudioStream()
        return START_NOT_STICKY
    }

    private fun postOnWorker(r: Runnable) {
        workerHandler?.post(r) ?: r.run()
    }

    private fun startFgsSafe() {
        val type = if (Build.VERSION.SDK_INT >= 34) {
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else 0
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, createNotification(), type)
            } else {
                @Suppress("DEPRECATION")
                startForeground(NOTIF_ID, createNotification())
            }
        } catch (e: Exception) {
            try { @Suppress("DEPRECATION") startForeground(NOTIF_ID, createNotification()) } catch (e2: Exception) {}
        }
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RAT:LiveCameraWakeLock")
            wakeLock?.acquire()
        } catch (e: Exception) {}
        try {
            val wm = getSystemService(Context.WIFI_SERVICE) as WifiManager
            val lockType = if (Build.VERSION.SDK_INT >= 29)
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            else WifiManager.WIFI_MODE_FULL
            wifiLock = wm.createWifiLock(lockType, "RAT:LiveCameraWifiLock")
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
        txThread = Thread({
            while (isRunning.get()) {
                try {
                    val data = txQueue.take()
                    WsClient.getInstance(this).sendStr(data)
                } catch (e: InterruptedException) {
                    break
                } catch (e: Exception) {
                    Thread.sleep(50)
                }
            }
        }, "RATLiveCamTx").also { it.start() }
    }

    private fun enqueueFrame(b64: String) {
        // Drop oldest frames under backpressure; never block the camera thread.
        while (!txQueue.offer(b64)) {
            txQueue.poll()
        }
    }

    private fun sendStatus(msg: String) {
        try { WsClient.getInstance(this).sendStr("RESP:LIVE_CAM:$msg") } catch (e: Exception) {}
    }

    @SuppressLint("MissingPermission")
    private fun openCameraInternal(requestedId: String) {
        if (!isRunning.get()) return
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA)
            != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            sendStatus("ERROR:CAMERA_PERMISSION_DENIED")
            shutdownInternal(true)
            return
        }
        closeCameraInternal()

        try {
            cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cm = cameraManager ?: return
            if (cm.cameraIdList.isEmpty()) {
                sendStatus("ERROR:NO_CAMERA")
                shutdownInternal(true)
                return
            }
            val camId = CameraUtils.resolveCameraId(cm, requestedId)
            val chars = cm.getCameraCharacteristics(camId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
            if (sizes.isEmpty()) {
                sendStatus("ERROR:NO_JPEG_SIZES")
                shutdownInternal(true)
                return
            }
            val prof = PROFILES[currentQuality] ?: PROFILES["balanced"]!!
            val chosen = sizes.filter { it.width <= prof.w && it.height <= prof.h }
                .maxByOrNull { it.width * it.height }
                ?: sizes.minByOrNull { it.width * it.height }!!
            var width = chosen.width
            var height = chosen.height
            if (width % 2 != 0) width -= 1
            if (height % 2 != 0) height -= 1

            val reader = ImageReader.newInstance(width, height, ImageFormat.JPEG, 3)
            imageReader = reader
            reader.setOnImageAvailableListener({ r ->
                if (!isRunning.get() || isSwitching.get()) {
                    r.acquireLatestImage()?.close()
                    return@setOnImageAvailableListener
                }
                val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    if (now - lastFrameSent < frameIntervalMs) return@setOnImageAvailableListener
                    lastFrameSent = now
                    val buf = image.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    enqueueFrame("LIVE_FRAME:$b64")
                } catch (e: Exception) {
                    /* drop frame */
                } finally {
                    image.close()
                }
            }, workerHandler)

            cm.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    if (!isRunning.get()) { cam.close(); return }
                    cameraDevice = cam
                    recoverAttempts.set(0)
                    startSessionInternal(cam, chars, width, height, camId)
                }
                override fun onDisconnected(cam: CameraDevice) {
                    cam.close()
                    if (cameraDevice === cam) cameraDevice = null
                    if (isRunning.get()) scheduleRecovery()
                }
                override fun onError(cam: CameraDevice, error: Int) {
                    cam.close()
                    if (cameraDevice === cam) cameraDevice = null
                    if (isRunning.get()) scheduleRecovery()
                }
            }, workerHandler)
        } catch (e: Exception) {
            sendStatus("ERROR:${e.javaClass.simpleName}")
            if (isRunning.get()) scheduleRecovery()
        }
    }

    private fun scheduleRecovery() {
        if (recoverAttempts.incrementAndGet() > 3) {
            sendStatus("ERROR:CAMERA_UNAVAILABLE")
            shutdownInternal(true)
            return
        }
        workerHandler?.postDelayed({
            if (isRunning.get()) openCameraInternal(currentCameraId)
        }, 400L * recoverAttempts.get())
    }

    @SuppressLint("MissingPermission")
    private fun startSessionInternal(
        cam: CameraDevice,
        chars: CameraCharacteristics,
        width: Int,
        height: Int,
        camId: String
    ) {
        val reader = imageReader ?: return
        try {
            val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            req.addTarget(reader.surface)
            req.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            val fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            val targetRange = fpsRanges?.firstOrNull { it.lower <= 15 && it.upper >= 24 } ?: Range(15, 30)
            req.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, targetRange)

            val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: CameraCharacteristics.LENS_FACING_BACK
            val rotation = try {
                (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation * 90
            } catch (e: Exception) { 0 }
            val jpegOrientation = if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                (sensorOrientation + rotation) % 360
            } else {
                (sensorOrientation - rotation + 360) % 360
            }
            req.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)

            activeWidth = width
            activeHeight = height
            cam.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (!isRunning.get()) { session.close(); return }
                    captureSession = session
                    try {
                        session.setRepeatingRequest(req.build(), null, workerHandler)
                        isSwitching.set(false)
                        val facingName = if (facing == CameraCharacteristics.LENS_FACING_FRONT) "FRONT" else "BACK"
                        sendStatus("RUNNING:$facingName:$camId:$width" + "x$height@${1000 / frameIntervalMs}fps")
                    } catch (e: Exception) {
                        sendStatus("ERROR:SESSION_FAILED")
                        scheduleRecovery()
                    }
                }
                override fun onConfigureFailed(session: CameraCaptureSession) {
                    sendStatus("ERROR:CONFIGURE_FAILED")
                    scheduleRecovery()
                }
            }, workerHandler)
        } catch (e: Exception) {
            sendStatus("ERROR:SESSION_EXCEPTION")
            scheduleRecovery()
        }
    }

    private fun switchCameraInternal(requestedId: String, quality: String?) {
        if (!isRunning.get()) return
        val cm = cameraManager ?: return
        val resolved = try { CameraUtils.resolveCameraId(cm, requestedId) } catch (e: Exception) {
            sendStatus("ERROR:NO_CAMERA"); return
        }
        val camCount = try { cm.cameraIdList.size } catch (e: Exception) { 1 }
        if (camCount < 2 && resolved == currentCameraId) {
            sendStatus("ERROR:NO_SECOND_CAMERA")
            return
        }
        if (quality != null) currentQuality = quality.lowercase()
        if (resolved == currentCameraId && captureSession != null) {
            val facing = try {
                if (cm.getCameraCharacteristics(resolved).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_FRONT) "FRONT" else "BACK"
            } catch (e: Exception) { "UNKNOWN" }
            sendStatus("CAMERA:$facing:$resolved")
            return
        }
        isSwitching.set(true)
        currentCameraId = requestedId
        sendStatus("SWITCHING:$requestedId")
        openCameraInternal(requestedId)
    }

    private fun closeCameraInternal() {
        try { captureSession?.close(); captureSession = null } catch (e: Exception) {}
        try { cameraDevice?.close(); cameraDevice = null } catch (e: Exception) {}
        try { imageReader?.close(); imageReader = null } catch (e: Exception) {}
    }

    @SuppressLint("MissingPermission")
    private fun startAudioStream() {
        try {
            val sampleRate = 16000
            val channel = AudioFormat.CHANNEL_IN_MONO
            val encoding = AudioFormat.ENCODING_PCM_16BIT
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, channel, encoding)
            if (minBuf <= 0) return
            val bufSize = minBuf * 2
            audioRecord = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, channel, encoding, bufSize)
            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                audioRecord = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate, channel, encoding, bufSize)
            }
            val rec = audioRecord ?: return
            if (rec.state != AudioRecord.STATE_INITIALIZED) return
            rec.startRecording()
            audioThread = Thread({
                val buf = ByteArray(bufSize)
                while (isRunning.get()) {
                    try {
                        val read = rec.read(buf, 0, buf.size)
                        val now = System.currentTimeMillis()
                        if (read > 0 && now - lastAudioSent >= AUDIO_INTERVAL_MS) {
                            lastAudioSent = now
                            if (txQueue.size < 2) {
                                val b64 = Base64.encodeToString(buf.copyOf(read), Base64.NO_WRAP)
                                WsClient.getInstance(this).sendStr("LIVE_AUDIO:$b64")
                            }
                        }
                    } catch (e: Exception) {
                        break
                    }
                }
            }, "RATLiveCamAudio").also { it.start() }
        } catch (e: Exception) {}
    }

    private fun shutdownInternal(stopService: Boolean) {
        isRunning.set(false)
        isSwitching.set(false)
        activeInstance = null
        closeCameraInternal()
        try { audioRecord?.stop(); audioRecord?.release(); audioRecord = null } catch (e: Exception) {}
        try { audioThread?.interrupt(); audioThread = null } catch (e: Exception) {}
        txQueue.clear()
        try { txThread?.interrupt(); txThread = null } catch (e: Exception) {}
        try { workerHandler?.removeCallbacksAndMessages(null); workerThread?.quitSafely() } catch (e: Exception) {}
        workerHandler = null
        workerThread = null
        releaseLocks()
        if (stopService) {
            try {
                if (Build.VERSION.SDK_INT >= 24) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    @Suppress("DEPRECATION") stopForeground(true)
                }
            } catch (e: Exception) {}
            stopSelf()
        }
    }

    override fun onDestroy() {
        shutdownInternal(false)
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel("LiveCam", "System Service", NotificationManager.IMPORTANCE_MIN)
            ch.setShowBadge(false)
            ch.setSound(null, null)
            ch.enableVibration(false)
            ch.enableLights(false)
            (getSystemService(NotificationManager::class.java))?.createNotificationChannel(ch)
        }
    }

    private fun createNotification(): Notification {
        return NotificationCompat.Builder(this, "LiveCam")
            .setContentTitle(null)
            .setContentText(null)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .setShowWhen(false)
            .setOngoing(true)
            .build()
    }
}
