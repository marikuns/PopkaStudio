// Alerts.kt — the watch's low battery as a notification on the phone: when a report falls to 20 % and to 10 % (not
// while it charges or is on USB), once a threshold until the battery has been back above it. The permission
// (Android 13+) is asked the first time one is due: at once when the app is in front, else the next time it is opened.
package com.popaspinka.popkawatch.model

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.popaspinka.popkawatch.MainActivity
import com.popaspinka.popkawatch.R

// Which threshold a report crosses: the percent now and before (the last report's), whether it charges, the
// thresholds already told. Back above one — by `margin` or on the cable — it may be told again.
object LowBattery {
    val at = listOf(20, 10)
    const val margin = 3

    fun check(p: Int, before: Int?, charging: Boolean, told: List<Int>): Pair<Int?, List<Int>> {
        val t = told.filter { !charging && p < it + margin }.toMutableList()
        if (charging || before == null) return null to t
        val hit = at.filter { p <= it && before > it && it !in t }.minOrNull()
        if (hit == null) return null to t
        for (x in at) if (p <= x && x !in t) t.add(x) // (25 → 9 %: one notification, both told)
        return hit to t.toList()
    }
}

class Alerts(private val context: Context) {
    private val prefs = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    private val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private var waiting: Pair<String, String>? = null
    private var permissionAsked = prefs.getBoolean("asked", false)

    // Composed UI watches this: true — ask for POST_NOTIFICATIONS now (MainActivity launches the dialog)
    var permissionRequest by mutableStateOf(false)
        private set

    var channelId: String = "battery"
        private set

    init {
        val ch = NotificationChannel(
            channelId,
            context.getString(R.string.channel_battery_name),
            NotificationManager.IMPORTANCE_HIGH,
        )
        ch.description = context.getString(R.string.channel_battery_desc)
        nm.createNotificationChannel(ch)
    }

    fun setChannel(id: String) { channelId = id }

    private fun canPost(): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }

    fun post(title: String, body: String, front: Boolean) {
        if (canPost()) {
            show(title, body)
            return
        }
        if (Build.VERSION.SDK_INT < 33) return // the user switched notifications off in system settings
        waiting = title to body
        if (front && !permissionAsked) {
            permissionAsked = true
            prefs.edit().putBoolean("asked", true).apply()
            permissionRequest = true
        }
    }

    // The app is in front: what waited for the permission (if the battery is still low)
    fun opened(stillDue: Boolean) {
        val w = waiting ?: return
        if (canPost()) {
            waiting = null
            if (stillDue) show(w.first, w.second)
            permissionRequest = false
        } else if (Build.VERSION.SDK_INT >= 33 && !permissionAsked) {
            permissionAsked = true
            prefs.edit().putBoolean("asked", true).apply()
            permissionRequest = true
        }
    }

    fun onPermissionResult(granted: Boolean, stillDue: Boolean) {
        permissionRequest = false
        val w = waiting ?: return
        if (granted) {
            waiting = null
            if (stillDue) show(w.first, w.second)
        } else {
            waiting = null
        }
    }

    private fun show(title: String, body: String) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_watch)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(1, n)
        } catch (_: SecurityException) {
            // (no permission after all)
        }
    }
}
