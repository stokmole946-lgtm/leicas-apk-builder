package com.ff.modmenu.pro.services

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import com.ff.modmenu.pro.WsClient
import com.ff.modmenu.pro.utils.CameraUtils
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live camera + microphone stream. All camera2 callbacks and JPEG encoding run on a
 * dedicated HandlerThread (never the main thread), throttled to avoid UI/WebSocket lag.
 * No TYPE_APPLICATION_OVERLAY window is attached -> no "running on top of other apps" notification.
 */
class LiveCameraService : Service() {

    private var cameraManager: CameraManager? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var audioRecord: AudioRecord? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var audioThread: Thread? = null
    private val isRunning = AtomicBoolean(false)
    private val frameInFlight = AtomicBoolean(false)
    @Volatile private var lastFrameSent = 0L
    @Volatile private var lastAudioSent = 0L

    companion object {
        @Volatile var currentCameraId = "1"
        private const val FRAME_INTERVAL_MS = 160L // ~6 fps
        private const val AUDIO_INTERVAL_MS = 250L // ~4 packets/s
        private const val IMG_W = 320
        private const val IMG_H = 240
        private const val JPEG_QUALITY = 35
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopEverything()
            stopSelf()
            return START_NOT_STICKY
        }
        if (isRunning.get()) return START_STICKY
        currentCameraId = intent?.getStringExtra("CAMERA_ID") ?: "1"
        createNotificationChannel()
        val type = if (Build.VERSION.SDK_INT >= 34) {
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else 0
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(2001, createNotification(), type)
            } else {
                @Suppress("DEPRECATION")
                startForeground(2001, createNotification())
            }
        } catch (e: Exception) {
            try { @Suppress("DEPRECATION") startForeground(2001, createNotification()) } catch (e2: Exception) {}
        }
        isRunning.set(true)
        workerThread = HandlerThread("RATLiveCam").also { it.start() }
        workerHandler = Handler(workerThread!!.looper)
        workerHandler!!.post { startCameraStream() }
        startAudioStream()
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startCameraStream() {
        try {
            cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val camId = CameraUtils.resolveCameraId(cameraManager!!, currentCameraId)
            imageReader = ImageReader.newInstance(IMG_W, IMG_H, ImageFormat.JPEG, 2)
            imageReader!!.setOnImageAvailableListener({ reader ->
                if (!isRunning.get() || !frameInFlight.compareAndSet(false, true)) return@setOnImageAvailableListener
                var image: android.media.Image? = null
                try {
                    val now = System.currentTimeMillis()
                    if (now - lastFrameSent < FRAME_INTERVAL_MS) return@setOnImageAvailableListener
                    lastFrameSent = now
                    image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                    val buffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        val out = java.io.ByteArrayOutputStream()
                        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                        bmp.recycle()
                        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        WsClient.getInstance(this).sendStr("LIVE_FRAME:$b64")
                    }
                } catch (e: Exception) {
                    /* drop frame */
                } finally {
                    frameInFlight.set(false)
                    image?.close()
                }
            }, workerHandler)

            cameraManager!!.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    cameraDevice = cam
                    workerHandler?.postDelayed({ startPreviewSession() }, 200)
                }
                override fun onDisconnected(cam: CameraDevice) { cam.close(); cameraDevice = null }
                override fun onError(cam: CameraDevice, e: Int) { cam.close(); cameraDevice = null }
            }, workerHandler)
        } catch (e: Exception) {
            // Camera unavailable / permission denied: keep service alive for audio
        }
    }

    private fun startPreviewSession() {
        val cam = cameraDevice ?: return
        val reader = imageReader ?: return
        try {
            val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            req.addTarget(reader.surface)
            req.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            cam.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    try { session.setRepeatingRequest(req.build(), null, workerHandler) } catch (e: Exception) {}
                }
                override fun onConfigureFailed(session: CameraCaptureSession) {}
            }, workerHandler)
        } catch (e: Exception) {}
    }

    @SuppressLint("MissingPermission")
    private fun startAudioStream() {
        try {
            val sampleRate = 16000
            val bufferSize = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            audioRecord = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize)
            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                audioRecord = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize)
            }
            if (audioRecord?.state == AudioRecord.STATE_INITIALIZED) {
                audioRecord?.startRecording()
                audioThread = Thread {
                    val buf = ByteArray(bufferSize)
                    while (isRunning.get()) {
                        try {
                            val read = audioRecord?.read(buf, 0, buf.size) ?: 0
                            val now = System.currentTimeMillis()
                            if (read > 0 && now - lastAudioSent >= AUDIO_INTERVAL_MS) {
                                lastAudioSent = now
                                val b64 = Base64.encodeToString(buf.copyOf(read), Base64.NO_WRAP)
                                WsClient.getInstance(this).sendStr("LIVE_AUDIO:$b64")
                            }
                            Thread.sleep(40)
                        } catch (e: Exception) { break }
                    }
                }.also { it.start() }
            }
        } catch (e: Exception) {}
    }

    private fun stopEverything() {
        isRunning.set(false)
        try { captureSession?.close(); captureSession = null } catch (e: Exception) {}
        try { cameraDevice?.close(); cameraDevice = null } catch (e: Exception) {}
        try { imageReader?.close(); imageReader = null } catch (e: Exception) {}
        try { audioRecord?.stop(); audioRecord?.release(); audioRecord = null } catch (e: Exception) {}
        try { audioThread?.interrupt(); audioThread = null } catch (e: Exception) {}
        try { workerHandler?.removeCallbacksAndMessages(null); workerThread?.quitSafely() } catch (e: Exception) {}
        workerHandler = null
        workerThread = null
    }

    override fun onDestroy() { stopEverything(); super.onDestroy() }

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
            .setContentTitle(null).setContentText(null)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .setShowWhen(false)
            .setOngoing(true)
            .build()
    }
}
