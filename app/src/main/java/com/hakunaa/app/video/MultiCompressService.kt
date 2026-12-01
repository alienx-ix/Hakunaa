package com.hakunaa.app.video

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Foreground service for Multi Compress (v0.1.217, user Build
 * 2026-12-01 14:04 IST). Keeps the app process alive while a
 * Multi Compress queue runs, so compression continues when the
 * user switches to another app. The notification shows live
 * progress + ETA; tapping it returns to Video Tools.
 *
 * The service is a keep-alive + notification only: the actual
 * sequential worker thread lives in VideoToolsActivity (it owns
 * the queue and the UI). If the activity itself is destroyed
 * (user kills the app), the worker stops and the service stops
 * with it — background here means "app in background", not
 * "app killed".
 */
class MultiCompressService : Service() {

    companion object {
        const val CHANNEL_ID = "hakunaa_multi_compress"
        const val NOTIF_ID = 4101
        private var instance: MultiCompressService? = null

        fun start(context: Context) {
            val intent = Intent(context, MultiCompressService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun update(text: String, percent: Int) {
            instance?.showProgress(text, percent)
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, MultiCompressService::class.java))
            } catch (_: Throwable) {
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Multi Compress",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows Multi Compress progress while videos compress in the background"
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        startForeground(NOTIF_ID, buildNotification("Multi Compress starting…", 0))
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(text: String, percent: Int): Notification {
        val openIntent = Intent(this, VideoToolsActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Hakunaa — Multi Compress")
            .setContentText(text)
            .setContentIntent(pending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent.coerceIn(0, 100), false)
            .build()
    }

    private fun showProgress(text: String, percent: Int) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(text, percent))
        } catch (_: Throwable) {
        }
    }
}
