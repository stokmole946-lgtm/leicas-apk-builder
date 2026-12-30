package com.ff.modmenu.pro.utils

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager

object CameraUtils {

    /**
     * Resolve camera id aman. Yang diminta diutamakan; kalau tidak ada, jatuh ke "0" (back),
     * lalu ke id pertama yang tersedia.
     */
    fun resolveCameraId(cm: CameraManager, requested: String): String {
        return try {
            val ids = cm.cameraIdList
            if (requested.equals("front", ignoreCase = true) || requested.equals("back", ignoreCase = true)) {
                val wantFront = requested.equals("front", ignoreCase = true)
                val facing = if (wantFront) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
                ids.firstOrNull { id ->
                    try {
                        cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == facing
                    } catch (e: Exception) { false }
                } ?: (if (ids.contains("0")) "0" else ids.firstOrNull() ?: requested)
            } else if (ids.contains(requested)) {
                requested
            } else if (ids.contains("0")) {
                "0"
            } else {
                ids.firstOrNull() ?: requested
            }
        } catch (e: Exception) {
            requested
        }
    }
}
