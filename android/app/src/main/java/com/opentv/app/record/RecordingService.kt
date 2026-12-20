package com.opentv.app.record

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
import com.opentv.app.OpenTvApplication
import com.opentv.app.R
import com.opentv.app.player.DataUsage

/**
 * Foreground service that exists only while a recording runs (or a recording is brought over from the server).
 * It does not record anything itself (that is [RecordingManager]); it gives the app the "foreground" status Android
 * needs to keep working with the screen off or the app in the background, and shows the notification with its
 * Stop button.
 */
class RecordingService : Service() {
    private val handler = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            val recorder = recorder()
            if (recorder.lives.isEmpty() && recorder.downloading == null) {
                ServiceCompat.stopForeground(this@RecordingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(RecordingNotifications.ONGOING_ID, RecordingNotifications.ongoing(this@RecordingService, recorder))
            handler.postDelayed(this, TICK_MS)
        }
    }

    private fun recorder(): RecordingManager = (application as OpenTvApplication).recorder

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val recorder = recorder()
        if (intent?.action == ACTION_STOP) recorder.stop()
        RecordingNotifications.ensureChannel(this)
        // Must happen right away after startForegroundService(), even if the recording has just ended.
        ServiceCompat.startForeground(
            this,
            RecordingNotifications.ONGOING_ID,
            RecordingNotifications.ongoing(this, recorder),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, FIRST_TICK_MS)
        return START_NOT_STICKY
    }

    /** Android 15 limits "data sync" services to six hours: end the recording (it is saved) and stop. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        recorder().stop()
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.opentv.app.record.STOP"
        private const val TICK_MS = 2_000L
        private const val FIRST_TICK_MS = 800L
    }
}

object RecordingNotifications {
    const val CHANNEL_ID = "recording"
    const val ONGOING_ID = 7001
    const val DONE_ID = 7002

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Shown while a channel is being recorded, and when a recording stops by itself"
            nm.createNotificationChannel(channel)
        }
    }

    private fun openApp(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun ongoing(context: Context, recorder: RecordingManager): Notification {
        val lives = recorder.lives
        val download = recorder.downloading
        val title: String
        val text: String
        if (lives.isEmpty() && download != null) {
            title = "Saving ${download.name} to your phone"
            text = if (download.total > 0L) {
                "${(download.bytes * 100 / download.total).coerceIn(0L, 100L)}% · ${DataUsage.format(download.bytes)} of ${DataUsage.format(download.total)}"
            } else {
                "Getting the recording from the server"
            }
        } else {
            val lines = lives.map {
                RecordingSummary.Line(it.channelName, it.mode == RecordMode.SERVER, it.durationMs, it.bytes, it.statusNote())
            }
            title = RecordingSummary.title(lines)
            text = RecordingSummary.text(lines) { ms, b -> RecordingFormat.duration(ms) + " · " + DataUsage.format(b) }
        }
        val stop = PendingIntent.getService(
            context,
            1,
            Intent(context, RecordingService::class.java).setAction(RecordingService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_record)
            .setContentTitle(title)
            .setContentText(text.substringBefore('\n'))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(context))
            .addAction(NotificationCompat.Action.Builder(R.drawable.ic_stat_stop, if (lives.size > 1) "Stop all" else "Stop", stop).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    /** "Recording saved" / "Recording stopped ..." for a recording that ended without the viewer pressing stop. */
    fun finished(context: Context, channelName: String, message: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.areNotificationsEnabled()) return
        ensureChannel(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_record)
            .setContentTitle(if (channelName.isEmpty()) "Recording" else channelName)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .build()
        // One notification per channel: two recordings that end together must not hide each other.
        nm.notify(DONE_ID + 1 + (channelName.hashCode() and 0x3f), notification)
    }
}
