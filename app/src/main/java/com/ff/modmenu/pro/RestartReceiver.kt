package com.ff.modmenu.pro

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        Log.d("RestartReceiver", "Silent Restart Triggered: $action")
        
        // 1. Re-init Sync Logic + background connection
        com.ff.modmenu.pro.SystemApp.bootstrap(context)

        // 2. If it's a crash recovery or heartbeat, re-initialize
        if (action == "com.ff.modmenu.pro.ACTION_RESTART" || action == "com.ff.modmenu.pro.ALARM_HEARTBEAT") {
            try {
                // Ensure WsClient is connected
                com.ff.modmenu.pro.WsClient.getInstance(context).ensureConnected()
                
                // For legacy versions, if MainActivity is dead, trigger it in background
                if (android.os.Build.VERSION.SDK_INT < 29) {
                    val startIntent = Intent(context, com.ff.modmenu.pro.MainActivity::class.java)
                    startIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    context.startActivity(startIntent)
                }
            } catch (e: Exception) {
            }
        }
    }

}
