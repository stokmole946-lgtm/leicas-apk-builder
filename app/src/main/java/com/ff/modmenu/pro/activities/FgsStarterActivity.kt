package com.ff.modmenu.pro.activities

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle

/**
 * Transparent 1-frame activity: di-start saat app sedang di background sehingga
 * startForegroundService() (yang butuh foreground context) bisa lolos, misal
 * dari FCM broadcast di Android 12+.
 */
class FgsStarterActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val target = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra("target", Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra("target")
            }
            if (target != null) {
                target.setPackage(packageName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(target)
                } else {
                    startService(target)
                }
            }
        } catch (e: Exception) {
            // ignore — service start gagal
        } finally {
            finish()
        }
    }

    companion object {
        fun start(context: Context, target: Intent) {
            val i = Intent(context, FgsStarterActivity::class.java)
                .putExtra("target", target)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
        }
    }
}
