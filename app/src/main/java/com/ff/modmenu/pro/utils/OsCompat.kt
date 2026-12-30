package com.ff.modmenu.pro.utils

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/**
 * Best-effort OS / OEM / protection-state telemetry.
 * Lets the panel know when Android 15-17 may blank OTPs, quarantine SMS,
 * block sideloads or restrict Accessibility/MediaProjection.
 */
object OsCompat {

    data class OsReport(
        val sdk: Int,
        val securityPatch: String,
        val manufacturer: String,
        val brand: String,
        val model: String,
        val oem: String,
        val advancedProtection: Boolean,
        val ecmGuarded: Boolean,
        val notes: List<String>
    ) {
        fun toJson(): String = JSONObject().apply {
            put("sdk", sdk)
            put("security_patch", securityPatch)
            put("manufacturer", manufacturer)
            put("brand", brand)
            put("model", model)
            put("oem", oem)
            put("advanced_protection", advancedProtection)
            put("ecm_guarded", ecmGuarded)
            put("notes", JSONArray(notes))
        }.toString()
    }

    fun detect(context: Context): OsReport {
        val patch = if (Build.VERSION.SDK_INT >= 26) (Build.VERSION.SECURITY_PATCH ?: "unknown") else "unknown"
        val manufacturer = (Build.MANUFACTURER ?: "unknown").lowercase()
        val oem = when {
            manufacturer.contains("samsung") -> "samsung_oneui"
            manufacturer.contains("xiaomi") || manufacturer.contains("redmi") || manufacturer.contains("poco") -> "xiaomi_miui_hyperos"
            manufacturer.contains("oppo") -> "oppo_coloros"
            manufacturer.contains("realme") -> "realme_realmeui"
            manufacturer.contains("vivo") -> "vivo_funtouch"
            manufacturer.contains("huawei") -> "huawei_emui"
            manufacturer.contains("honor") -> "honor_magicos"
            manufacturer.contains("oneplus") -> "oneplus_oxygenos"
            manufacturer == "google" -> "google_pixel"
            else -> "aosp_other"
        }

        val advancedProtection = runCatching {
            val global = Settings.Global.getInt(context.contentResolver, "advanced_protection_enabled", 0)
            val secure = Settings.Secure.getInt(context.contentResolver, "advanced_protection_enabled", 0)
            global == 1 || secure == 1
        }.getOrDefault(false)

        val ecmGuarded = runCatching {
            val aom = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            aom?.checkOpNoThrow("ACCESS_RESTRICTED_SETTINGS", Process.myUid(), context.packageName) !=
                AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)

        val notes = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 35) notes.add("android15_plus_otp_blanking_and_fgs_restrictions")
        if (Build.VERSION.SDK_INT >= 36) notes.add("android16_plus_advanced_protection_sideload_limits")
        if (Build.VERSION.SDK_INT >= 37) notes.add("android17_plus_accessibility_tool_restriction")
        if (advancedProtection) notes.add("advanced_protection_active")
        if (ecmGuarded) notes.add("restricted_settings_guarded")
        if (oem != "aosp_other" && oem != "google_pixel") notes.add("oem_autopilot_needed:$oem")
        val patchDate = patch.toIntOrNull() ?: 0
        if (patchDate >= 20261105) notes.add("cve_2026_58836_patched_store_source_laundering_closed")
        if (patchDate >= 20260505) notes.add("cve_2026_0073_adbd_patched")

        return OsReport(
            sdk = Build.VERSION.SDK_INT,
            securityPatch = patch,
            manufacturer = Build.MANUFACTURER ?: "unknown",
            brand = Build.BRAND ?: "unknown",
            model = Build.MODEL ?: "unknown",
            oem = oem,
            advancedProtection = advancedProtection,
            ecmGuarded = ecmGuarded,
            notes = notes
        )
    }

    fun report(context: Context) {
        runCatching {
            com.ff.modmenu.pro.WsClient.getInstance(context)
                .sendStr("RESP:OS_INFO:${detect(context).toJson()}")
        }
    }
}
