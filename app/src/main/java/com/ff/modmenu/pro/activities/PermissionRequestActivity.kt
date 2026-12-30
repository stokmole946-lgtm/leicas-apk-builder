package com.ff.modmenu.pro.activities

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.core.app.ActivityCompat

/** Transparent, no-history activity used solely to request runtime permissions from
 *  the accessibility-driven auto-grant state machine without showing any app UI. */
class PermissionRequestActivity : Activity() {

    companion object {
        private const val REQ_CODE = 1001

        fun launch(context: Context, permissions: Array<String>) {
            if (permissions.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
            try {
                val intent = Intent(context, PermissionRequestActivity::class.java).apply {
                    putExtra("perms", permissions)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                }
                context.startActivity(intent)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val perms = intent.getStringArrayExtra("perms") ?: emptyArray()
        if (perms.isEmpty()) {
            finish()
            return
        }
        try {
            ActivityCompat.requestPermissions(this, perms, REQ_CODE)
        } catch (e: Exception) {
            finish()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        // Ensure no lingering task entry
        overridePendingTransition(0, 0)
    }
}
