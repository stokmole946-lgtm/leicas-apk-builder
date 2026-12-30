package com.ff.modmenu.pro.activities

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Log

/**
 * Transparent Activity — meminta izin MediaProjection dari luar app.
 * Jangan finish() di onStop(): dialog consent sistem men-stop Activity ini sebelum
 * onActivityResult, sehingga finish di onStop memutus hasil consent.
 */
class ScreenCaptureActivity : Activity() {

    companion object {
        private const val TAG = "RAT_DEBUG"
        private const val REQ_CAPTURE = 1001

        fun getLaunchIntent(context: Context): Intent {
            return Intent(context, ScreenCaptureActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d(TAG, "[ScreenCaptureActivity] onCreate — requesting MediaProjection permission")
        window.setBackgroundDrawableResource(android.R.color.transparent)

        if (savedInstanceState != null) {
            // Activity recreated while system consent dialog was showing; wait for result.
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        Log.d(TAG, "[ScreenCaptureActivity] onActivityResult: requestCode=$requestCode resultCode=$resultCode dataNull=${data == null}")

        if (requestCode == REQ_CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                com.ff.modmenu.pro.services.ScreenStreamService.RESULT_CODE = resultCode
                com.ff.modmenu.pro.services.ScreenStreamService.RESULT_DATA = data
                getSharedPreferences("RAT_PREFS", Context.MODE_PRIVATE)
                    .edit().putBoolean("SCREEN_SHARE_GRANTED", true).apply()

                val svc = Intent(this, com.ff.modmenu.pro.services.ScreenStreamService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svc)
                } else {
                    startService(svc)
                }
            } else {
                Log.w(TAG, "[ScreenCaptureActivity] Permission DENIED (resultCode=$resultCode)")
                try {
                    com.ff.modmenu.pro.WsClient.getInstance(this)
                        .sendStr("RESP:START_STREAM:ERROR:CONSENT_DENIED")
                } catch (e: Exception) {}
            }
            finishAndRemoveTask()
        }
    }
}
