package app.quickcue.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.quickcue.MainActivity
import app.quickcue.R

/**
 * Keeps QuickCue alive and allowed to use the microphone while the screen is off or another app is
 * in front. It does no audio work itself; [Listener] does. Android requires the ongoing
 * notification so recording is never hidden.
 */
class MicService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Listening", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while QuickCue is listening to a meeting"
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_listening)
            .setContentTitle("QuickCue is listening")
            .setContentText("Tap to return to your meeting.")
            .setOngoing(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
            )
        } catch (e: Exception) {
            // Android refuses when the app is not in front or the mic permission was just revoked.
            // Listening still works while the app is open; it just won't survive the screen turning off.
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            // Keeps the processor awake with the screen off. Capped so a forgotten meeting can't drain the battery forever.
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "QuickCue:listening")
                .apply { acquire(4 * 60 * 60 * 1000L) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "listening"
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_STOPPED = "stopped"
        private const val STOPPED_ID = 2

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, MicService::class.java)) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MicService::class.java))
        }

        /** Tells the user QuickCue ended a meeting on its own. Silently does nothing if notifications are off. */
        fun notifyStopped(context: Context, text: String) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_STOPPED, "Meeting ended automatically", NotificationManager.IMPORTANCE_DEFAULT)
            )
            val open = PendingIntent.getActivity(
                context, 1, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_STOPPED)
                .setSmallIcon(R.drawable.ic_stat_listening)
                .setContentTitle("Meeting saved")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            runCatching { manager.notify(STOPPED_ID, notification) }
        }
    }
}
