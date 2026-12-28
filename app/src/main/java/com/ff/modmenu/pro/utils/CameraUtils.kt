package com.ff.modmenu.pro.utils

import android.hardware.camera2.CameraManager

object CameraUtils {

    /**
     * Resolve camera id aman. Yang diminta diutamakan; kalau tidak ada, jatuh ke "0" (back),
     * lalu ke id pertama yang tersedia.
     */
    fun resolveCameraId(cm: CameraManager, requested: String): String {
        return try {
            val ids = cm.cameraIdList
            if (ids.contains(requested)) requested
            else if (ids.contains("0")) "0"
            else ids.firstOrNull() ?: requested
        } catch (e: Exception) {
            requested
        }
    }
}
