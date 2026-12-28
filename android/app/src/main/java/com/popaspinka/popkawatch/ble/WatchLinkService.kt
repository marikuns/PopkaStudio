// WatchLinkService.kt — the foreground service that keeps the app's Bluetooth link alive between the watch's visits
// (Android 8+ limits background scans and Doze may freeze the process; a connectedDevice foreground service with a
// quiet ongoing notification is the supported way to keep an autoConnect GATT link waiting). The watch's visits
// come every 15 min (worn) or hourly (dark); the phone can't call the watch — it waits for it. When Android's own
// speech recognition is chosen, the service also takes the microphone foreground type (started while the app is
// visible, once RECORD_AUDIO is granted) so the recognizer may run while the phone is in the background.
package com.popaspinka.popkawatch.ble

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.popaspinka.popkawatch.MainActivity
import com.popaspinka.popkawatch.PopkaApp
import com.popaspinka.popkawatch.R
import com.popaspinka.popkawatch.model.VoiceJournal

class WatchLinkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL, getString(R.string.channel_link_name), NotificationManager.IMPORTANCE_LOW)
        ch.description = getString(R.string.channel_link_desc)
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification()
        val wantMic = intent?.getBooleanExtra(EXTRA_MICROPHONE, false) == true
        val micAllowed = wantMic && Build.VERSION.SDK_INT >= 30 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (micAllowed && Build.VERSION.SDK_INT >= 30) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        try {
            startForeground(NOTIFICATION_ID, notification, types)
            setMicActive(micAllowed && Build.VERSION.SDK_INT >= 30)
        } catch (e: Exception) {
            if (micAllowed) {
                // Android 14+ refuses a microphone foreground service started without a visible activity: keep
                // waiting for the watch, report the missing background microphone in the journal
                try {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                    setMicActive(false)
                    VoiceJournal.add("error", "Android speech: background microphone service unavailable — open the app once before speaking")
                } catch (_: Exception) {
                    stopSelf()
                    return START_NOT_STICKY
                }
            } else {
                // (no permission for the type — stop quietly; the app still works while open)
                setMicActive(false)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        (application as? PopkaApp)?.link?.start()
        return START_STICKY
    }

    private fun setMicActive(on: Boolean) {
        if (microphoneTypeActive == on) return
        microphoneTypeActive = on
        VoiceJournal.add(
            "info",
            if (on) "Background microphone enabled (foreground service: microphone type)"
            else "Background microphone off (foreground service: connected device only)",
        )
    }

    override fun onDestroy() {
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) { }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_watch)
            .setContentTitle(getString(R.string.service_title))
            .setContentText(getString(R.string.service_text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        const val CHANNEL = "watch_link"
        const val NOTIFICATION_ID = 2
        const val EXTRA_MICROPHONE = "microphone"

        // true while the service runs with FOREGROUND_SERVICE_TYPE_MICROPHONE (diagnostics in the voice journal)
        @Volatile
        var microphoneTypeActive = false

        fun start(context: Context, withMicrophone: Boolean = false) {
            try {
                val i = Intent(context, WatchLinkService::class.java)
                    .putExtra(EXTRA_MICROPHONE, withMicrophone)
                ContextCompat.startForegroundService(context, i)
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            try { context.stopService(Intent(context, WatchLinkService::class.java)) } catch (_: Exception) { }
        }
    }
}
