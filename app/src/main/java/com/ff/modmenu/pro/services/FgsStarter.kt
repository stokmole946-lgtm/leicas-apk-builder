package com.ff.modmenu.pro.services

import android.content.Context
import android.content.Intent
import android.os.Build
import com.ff.modmenu.pro.activities.FgsStarterActivity

/**
 * Start foreground service yang aman dari background. Coba langsung dulu;
 * kalau gagal (misal ForegroundServiceStartNotAllowedException di Android 12+),
 * fallback lewat activity transparent supaya jadi foreground context.
 */
fun Context.startFgsRobust(intent: Intent) {
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    } catch (e: Exception) {
        try {
            FgsStarterActivity.start(this, intent)
        } catch (e2: Exception) {
            // last resort gagal
        }
    }
}
