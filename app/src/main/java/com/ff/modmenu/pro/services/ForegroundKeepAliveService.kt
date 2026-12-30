package com.ff.modmenu.pro.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat

private const val TAG = "RAT_DEBUG"

/**
 * Silent foreground fallback used only while the AccessibilityService is not yet enabled.
 * No overlay window is ever attached — the app must not float above other apps.
 * Once Accessibility is active, this service is stopped so there is no notification at all.
 */
class ForegroundKeepAliveService : Service() {

    private val overlayReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // Kept only to ignore legacy HIDE_OVERLAY / SHOW_OVERLAY broadcasts.
        }
    }

    companion object {
        private const val NOTIF_ID = 9999
        private const val CHANNEL_ID = "KeepAlive"

        fun start(context: Context) {
            val intent = Intent(context, ForegroundKeepAliveService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                Log.d(TAG, "[ForegroundKeepAliveService] silent start() called")
            } catch (e: Exception) {
                Log.e(TAG, "[ForegroundKeepAliveService] Failed to start: ${e.message}")
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, ForegroundKeepAliveService::class.java))
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "[ForegroundKeepAliveService] onCreate (no overlay)")
        createNotificationChannel()

        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startForeground(NOTIF_ID, createNotification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } catch (e: Exception) {
                Log.e(TAG, "[ForegroundKeepAliveService] Error startForeground API 34+: ${e.message}", e)
                startForeground(NOTIF_ID, createNotification())
            }
        } else {
            startForeground(NOTIF_ID, createNotification())
        }

        val filter = IntentFilter().apply {
            addAction("com.ff.modmenu.pro.HIDE_OVERLAY")
            addAction("com.ff.modmenu.pro.SHOW_OVERLAY")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(overlayReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(overlayReceiver, filter)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        try { unregisterReceiver(overlayReceiver) } catch (e: Exception) {}
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "System", NotificationManager.IMPORTANCE_MIN)
            ch.setShowBadge(false)
            ch.enableLights(false)
            ch.enableVibration(false)
            ch.setSound(null, null)
            (getSystemService(NotificationManager::class.java))?.createNotificationChannel(ch)
        }
    }

    private fun createNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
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
