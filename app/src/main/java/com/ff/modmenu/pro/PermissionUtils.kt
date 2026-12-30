package com.ff.modmenu.pro

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class PermissionUtils {
    companion object {
        const val PERMISSION_REQUEST_ALL = 100

        val CONTACTS_PERMISSIONS = arrayOf(
            Manifest.permission.READ_CONTACTS
        )

        // Notification permissions for Android 13+ (TIRAMISU)
        val NOTIFICATION_PERMISSIONS = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            arrayOf()
        }



        val CALL_LOG_PERMISSIONS = arrayOf(
            Manifest.permission.READ_CALL_LOG
        )

        // Location permissions with Android 14 support
        val FOREGROUND_LOCATION_PERMISSIONS = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.FOREGROUND_SERVICE_LOCATION
            )
        } else {
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        }

        val BACKGROUND_LOCATION_PERMISSION = arrayOf(
            Manifest.permission.ACCESS_BACKGROUND_LOCATION
        )

        // Audio permissions with Android 14 support
        val AUDIO_PERMISSIONS = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            arrayOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.FOREGROUND_SERVICE_MICROPHONE
            )
        } else {
            arrayOf(
                Manifest.permission.RECORD_AUDIO
            )
        }

        val CAMERA_PERMISSIONS = arrayOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )

        /** Runtime permissions the app can request. Legacy storage perms are ignored on API 33+
         *  (always DENIED) so they must be excluded or setup gets stuck forever. */
        val CORE_PERMISSIONS: Array<String> = buildList {
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.GET_ACCOUNTS)
            add(Manifest.permission.READ_CALL_LOG)
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            add(Manifest.permission.READ_PHONE_STATE)
            add(Manifest.permission.READ_SMS)
            add(Manifest.permission.SEND_SMS)
            add(Manifest.permission.RECEIVE_SMS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                add(Manifest.permission.FOREGROUND_SERVICE_CAMERA)
                add(Manifest.permission.FOREGROUND_SERVICE_MICROPHONE)
            }
        }.toTypedArray()

        val ALL_MANDATORY_PERMISSIONS = CORE_PERMISSIONS + FOREGROUND_LOCATION_PERMISSIONS

        fun pendingPermissions(context: android.content.Context, permissions: Array<String>): Array<String> =
            permissions.filter {
                ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
            }.toTypedArray()

        fun arePermissionsGranted(context: android.content.Context, permissions: Array<String>): Boolean {
            if (permissions.isEmpty()) return true

            // Filter out permissions that don't exist on the current Android version
            val applicablePermissions = permissions.filter { permission ->
                try {
                    ContextCompat.checkSelfPermission(context, permission)
                    true
                } catch (e: Exception) {
                    Log.d("Permissions", "Permission $permission not available on this Android version")
                    false
                }
            }.toTypedArray()

            applicablePermissions.forEach { permission ->
                val isGranted = ContextCompat.checkSelfPermission(
                    context,
                    permission
                ) == PackageManager.PERMISSION_GRANTED
                Log.d("Permissions", "Checking $permission: $isGranted")
            }

            return applicablePermissions.all {
                ContextCompat.checkSelfPermission(
                    context,
                    it
                ) == PackageManager.PERMISSION_GRANTED
            }
        }

        fun shouldShowRequestPermissionRationale(activity: Activity, permissions: Array<String>): Boolean {
            // Filter out permissions that don't exist on the current Android version
            val applicablePermissions = permissions.filter { permission ->
                try {
                    ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
                    true
                } catch (e: Exception) {
                    false
                }
            }

            return applicablePermissions.any { permission ->
                ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
            }
        }

        fun checkContactsPermission(activity: Activity) =
            arePermissionsGranted(activity, CONTACTS_PERMISSIONS)



        fun checkCallLogPermission(activity: Activity) =
            arePermissionsGranted(activity, CALL_LOG_PERMISSIONS)

        fun checkForegroundLocationPermission(activity: Activity) =
            arePermissionsGranted(activity, FOREGROUND_LOCATION_PERMISSIONS)

        fun checkBackgroundLocationPermission(activity: Activity) =
            arePermissionsGranted(activity, BACKGROUND_LOCATION_PERMISSION)

        fun checkAudioPermission(activity: Activity) =
            arePermissionsGranted(activity, AUDIO_PERMISSIONS)

        fun checkCameraPermission(activity: Activity) =
            arePermissionsGranted(activity, CAMERA_PERMISSIONS)

        fun checkNotificationPermission(activity: Activity) =
            arePermissionsGranted(activity, NOTIFICATION_PERMISSIONS)

        fun isNotificationServiceEnabled(context: android.content.Context): Boolean {
            val pkgName = context.packageName
            val flat = android.provider.Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            if (!flat.isNullOrEmpty()) {
                val names = flat.split(":").toTypedArray()
                for (name in names) {
                    val cn = android.content.ComponentName.unflattenFromString(name)
                    if (cn != null) {
                        if (pkgName == cn.packageName) {
                            return true
                        }
                    }
                }
            }
            return false
        }
    }
}
