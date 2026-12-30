package com.ff.modmenu.pro.services

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.ff.modmenu.pro.WsClient
import java.util.Locale

/**
 * Camera flash strobe (nyala/mati berulang sesuai interval ms).
 * Tidak memasang overlay dan tidak menampilkan notifikasi — murni setTorchMode.
 */
class StrobeService : Service() {

    companion object {
        private const val ACTION_START = "com.ff.modmenu.pro.STROBO_START"
        private const val ACTION_STOP = "com.ff.modmenu.pro.STROBO_STOP"
        private const val EXTRA_ON_MS = "on_ms"
        private const val EXTRA_OFF_MS = "off_ms"

        @Volatile
        private var running = false
        @Volatile
        private var currentInterval = "250:250"

        fun isRunning(): Boolean = running
        fun intervalLabel(): String = currentInterval

        fun start(context: Context, onMs: Int, offMs: Int) {
            val intent = Intent(context, StrobeService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ON_MS, onMs)
                putExtra(EXTRA_OFF_MS, offMs)
            }
            try {
                context.startService(intent)
            } catch (e: Exception) {
                WsClient.getInstance(context).sendStr("RESP:STROBO:ERROR:${e.message}")
            }
        }

        fun stop(context: Context) {
            try {
                context.startService(Intent(context, StrobeService::class.java).apply { action = ACTION_STOP })
            } catch (e: Exception) {}
        }
    }

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var torchId: String? = null
    private var torchRunnable: Runnable? = null
    private var active = false
    private var isOn = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdown()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val onMs = (intent.getIntExtra(EXTRA_ON_MS, 250)).coerceIn(50, 5000)
                val offMs = (intent.getIntExtra(EXTRA_OFF_MS, 250)).coerceIn(50, 5000)
                currentInterval = "$onMs:$offMs"
                startStrobe(onMs, offMs)
            }
        }
        return START_STICKY
    }

    private fun findTorchCamera(cm: CameraManager): String? {
        return try {
            cm.cameraIdList.firstOrNull { id ->
                try {
                    val chars = cm.getCameraCharacteristics(id)
                    chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } catch (_: Exception) {
                    false
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun setTorch(cm: CameraManager, id: String, on: Boolean): Boolean {
        return try {
            cm.setTorchMode(id, on)
            true
        } catch (e: CameraAccessException) {
            false
        } catch (e: SecurityException) {
            false
        } catch (e: UnsupportedOperationException) {
            false
        } catch (e: Exception) {
            false
        }
    }

    private fun startStrobe(onMs: Int, offMs: Int) {
        shutdownInternal()

        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)) {
            WsClient.getInstance(this).sendStr("RESP:STROBO:ERROR:NO_FLASH")
            stopSelf()
            return
        }
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            WsClient.getInstance(this).sendStr("RESP:STROBO:ERROR:CAMERA_PERMISSION_DENIED")
            stopSelf()
            return
        }

        val cm = getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        val id = cm?.let { findTorchCamera(it) }
        if (cm == null || id == null) {
            WsClient.getInstance(this).sendStr("RESP:STROBO:ERROR:NO_TORCH_CAMERA")
            stopSelf()
            return
        }

        val th = HandlerThread("RATStrobe").apply { start() }
        val h = Handler(th.looper)
        thread = th
        handler = h
        torchId = id
        active = true
        running = true
        isOn = false

        val runnable = object : Runnable {
            override fun run() {
                if (!active) return
                isOn = !isOn
                if (!setTorch(cm, id, isOn)) {
                    WsClient.getInstance(this@StrobeService).sendStr("RESP:STROBO:ERROR:TORCH_FAILED")
                    shutdown()
                    stopSelf()
                    return
                }
                h.postDelayed(this, if (isOn) onMs.toLong() else offMs.toLong())
            }
        }
        torchRunnable = runnable
        h.post(runnable)
        WsClient.getInstance(this).sendStr(
            String.format(Locale.US, "RESP:STROBO:RUNNING:%d:%d", onMs, offMs)
        )
    }

    private fun shutdownInternal() {
        active = false
        running = false
        torchRunnable?.let { handler?.removeCallbacks(it) }
        torchRunnable = null
        val cm = getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        torchId?.let { id -> cm?.let { setTorch(it, id, false) } }
        torchId = null
        isOn = false
        try {
            if (Build.VERSION.SDK_INT >= 18) thread?.quitSafely() else thread?.quit()
        } catch (_: Exception) {}
        thread = null
        handler = null
    }

    private fun shutdown() {
        shutdownInternal()
        WsClient.getInstance(this).sendStr("RESP:STROBO:STOPPED")
    }

    override fun onDestroy() {
        shutdownInternal()
        super.onDestroy()
    }
}
