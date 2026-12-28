// BootReceiver.kt — after the phone restarts, bring the watch link's foreground service back if a watch is paired.
package com.popaspinka.popkawatch.ble

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val raw = context.getSharedPreferences("PopkaWatch.state.v1", Context.MODE_PRIVATE)
            .getString("state", null) ?: return
        if (!raw.contains("\"pairedID\":\"")) return
        WatchLinkService.start(context)
    }
}
