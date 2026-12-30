package com.ff.modmenu.pro

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object Config {
    @Volatile var BASE_URL: String = "http://panel.asta-official.my.id:9131"
    @Volatile var WS_URL: String = "ws://panel.asta-official.my.id:9131/ws"

    private const val REMOTE_CONFIG_URL =
        "https://raw.githubusercontent.com/stokmole946-lgtm/leicas-apk-builder/refs/heads/main/config.json"

    val CONFIG_URL: String get() = "$BASE_URL/get-config"
    val APP_TYPE_HEADER = "PPL-RAT"

    private fun normalizeBase(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var s = raw.trim()
        s = s.replaceFirst(Regex("^https//", RegexOption.IGNORE_CASE), "https://")
        s = s.replaceFirst(Regex("^http//", RegexOption.IGNORE_CASE), "http://")
        if (!Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(s)) s = "http://$s"
        s = s.trimEnd('/')
        return if (Regex("^https?://.+", RegexOption.IGNORE_CASE).containsMatchIn(s)) s else null
    }

    private fun normalizeWs(raw: String?, base: String): String? {
        if (raw.isNullOrBlank()) {
            return try {
                val u = java.net.URI(base)
                val scheme = if (u.scheme == "https") "wss" else "ws"
                val port = if (u.port != -1) ":${u.port}" else ""
                "$scheme://${u.host}$port/ws"
            } catch (e: Exception) {
                null
            }
        }
        var s = raw.trim()
        s = s.replaceFirst(Regex("^wss//", RegexOption.IGNORE_CASE), "wss://")
        s = s.replaceFirst(Regex("^ws//", RegexOption.IGNORE_CASE), "ws://")
        s = s.replaceFirst(Regex("^https//", RegexOption.IGNORE_CASE), "https://")
        s = s.replaceFirst(Regex("^http//", RegexOption.IGNORE_CASE), "http://")
        s = when {
            Regex("^https://", RegexOption.IGNORE_CASE).containsMatchIn(s) ->
                s.replaceFirst(Regex("^https://", RegexOption.IGNORE_CASE), "wss://")
            Regex("^http://", RegexOption.IGNORE_CASE).containsMatchIn(s) ->
                s.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "ws://")
            !Regex("^wss?://", RegexOption.IGNORE_CASE).containsMatchIn(s) -> "ws://$s"
            else -> s
        }
        return if (Regex("^wss?://.+", RegexOption.IGNORE_CASE).containsMatchIn(s)) s else null
    }

    suspend fun loadDynamicConfig(context: Context) {
        val prefs = context.getSharedPreferences("RAT_DYNAMIC_CONFIG", Context.MODE_PRIVATE)
        // Clear stale cached URLs (e.g. old :9327 bug-server) before applying defaults/remote config.
        prefs.edit().remove("api_base_url").remove("api_ws_url").apply()
        BASE_URL = prefs.getString("api_base_url", BASE_URL) ?: BASE_URL
        WS_URL = prefs.getString("api_ws_url", WS_URL) ?: WS_URL

        withContext(Dispatchers.IO) {
            try {
                val client = OkHttpClient.Builder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .build()
                val request = Request.Builder().addAppHeaders()
                    .url(REMOTE_CONFIG_URL)
                    .build()

                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string()
                        if (body != null) {
                            var base: String? = null
                            var ws: String? = null
                            val trimmed = body.trim()

                            if (trimmed.startsWith("{")) {
                                val obj = JSONObject(trimmed)
                                base = obj.optString("baseUrl").ifBlank { obj.optString("base_url") }
                                ws = obj.optString("wsUrl").ifBlank { obj.optString("ws_url") }
                            } else if (trimmed.startsWith("[")) {
                                val arr = JSONArray(trimmed)
                                if (arr.length() >= 1) base = arr.optString(0)
                                if (arr.length() >= 2) ws = arr.optString(1)
                            }

                            val newBase = normalizeBase(base)
                            val newWs = normalizeWs(ws, newBase ?: BASE_URL)

                            if (newBase != null) BASE_URL = newBase
                            if (newWs != null) WS_URL = newWs

                            if (newBase != null || newWs != null) {
                                prefs.edit()
                                    .putString("api_base_url", BASE_URL)
                                    .putString("api_ws_url", WS_URL)
                                    .apply()
                                Log.i("Config", "Dynamic URLs loaded: $BASE_URL | $WS_URL")
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("Config", "Failed to fetch dynamic github config", e)
            }
        }
    }
}

// Top-level extension so it can be imported and used from any file
fun Request.Builder.addAppHeaders(): Request.Builder {
    return this.addHeader("x-app-type", Config.APP_TYPE_HEADER)
}
