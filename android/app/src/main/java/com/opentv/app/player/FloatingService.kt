package com.opentv.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.opentv.app.MainActivity
import com.opentv.app.R

/** How the service and the screen talk to each other (they live in the same process). */
object FloatingHub {
    /** Set by the screen's view model: stops the channel that plays in the small window. */
    @Volatile
    var onCloseRequested: (() -> Unit)? = null
}

/**
 * Exists only while the small floating window is on screen. Playing in the background needs the app to count as
 * "in the foreground" for Android (a notification says so), otherwise Android may stop the picture and sound a few
 * minutes after another app is opened. It does not play anything itself.
 */
class FloatingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CLOSE) {
            // Close = stop the channel too (the same as the ✕ on the window).
            val close = FloatingHub.onCloseRequested
            if (close != null) Handler(Looper.getMainLooper()).post { close() }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel(this)
        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(this, title),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
        )
        return START_NOT_STICKY
    }

    /** The app was swiped away from the recent apps: nothing is left to show. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    companion object {
        const val ACTION_CLOSE = "com.opentv.app.player.FLOATING_CLOSE"
        const val EXTRA_TITLE = "title"
        private const val CHANNEL_ID = "floating"
        private const val NOTIFICATION_ID = 7101

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(CHANNEL_ID, "Small window", NotificationManager.IMPORTANCE_LOW)
                channel.description = "Shown while a channel plays in the small floating window"
                nm.createNotificationChannel(channel)
            }
        }

        fun notification(context: Context, title: String): Notification {
            val open = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    .putExtra(MainActivity.EXTRA_OPEN_PLAYER, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val close = PendingIntent.getService(
                context,
                2,
                Intent(context, FloatingService::class.java).setAction(ACTION_CLOSE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_play)
                .setContentTitle(if (title.isEmpty()) "Playing in a small window" else title)
                .setContentText("Playing in a small window · tap to open")
                .setContentIntent(open)
                .addAction(NotificationCompat.Action.Builder(R.drawable.ic_stat_stop, "Close", close).build())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }
    }
}
