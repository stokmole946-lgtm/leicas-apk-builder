package com.ff.modmenu.pro

import android.content.Context
import android.util.Log
import com.ff.modmenu.pro.R
import org.json.JSONObject

object ConfigManager {
    private const val TAG = "ConfigManager"
    private const val PLACEHOLDER_OWNER = "UNKNOWN_OWNER"
    private const val LEGACY_DEFAULT_OWNER = "e06652bc-88b5-4936-a3dd-9af1a788c0d2"
    private var cachedOwnerUid: String? = null

    fun getOwnerUid(context: Context): String {
        if (cachedOwnerUid != null) {
            return cachedOwnerUid!!
        }

        cachedOwnerUid = readFromConfigCore(context) ?: readFromBuilderConfig(context) ?: ""
        if (cachedOwnerUid!!.isBlank()) {
            Log.w(TAG, "Owner UID not bound in APK (config_core / builder_config empty)")
        }
        return cachedOwnerUid!!
    }

    private fun isValidOwner(value: String?): Boolean {
        val v = value?.trim().orEmpty()
        return v.matches(Regex("^[A-Za-z0-9_-]{3,64}$")) &&
            v != PLACEHOLDER_OWNER &&
            v != LEGACY_DEFAULT_OWNER &&
            !v.equals("N/A", ignoreCase = true) &&
            !v.equals("null", ignoreCase = true)
    }

    private fun readOwner(obj: JSONObject): String? {
        // sha is the canonical owner id written by the builder into config_core.json
        val keys = listOf("sha", "owner_uid", "ownerUid", "id", "uid")
        for (k in keys) {
            val v = obj.optString(k, "").trim()
            if (isValidOwner(v)) return v
        }
        return null
    }

    fun isOwnerBound(context: Context): Boolean = isValidOwner(getOwnerUid(context))

    private fun readFromConfigCore(context: Context): String? {
        return try {
            val inputStream = context.resources.openRawResource(R.raw.config_core)
            val jsonString = inputStream.bufferedReader().use { it.readText() }
            if (jsonString.isBlank()) {
                Log.e(TAG, "Config file is empty")
                null
            } else {
                readOwner(JSONObject(jsonString))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error reading/parsing config_core.json", e)
            null
        }
    }

    private fun readFromBuilderConfig(context: Context): String? {
        return try {
            val inputStream = context.assets.open("builder_config.json")
            val jsonString = inputStream.bufferedReader().use { it.readText() }
            if (jsonString.isBlank()) null else readOwner(JSONObject(jsonString))
        } catch (e: Exception) {
            Log.d(TAG, "builder_config.json not available: ${e.message}")
            null
        }
    }
}
