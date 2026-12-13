package com.voicepad.models

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/** Keeps a download running. */
interface KeepAlive {
    /** Runs [block] while holding on; it reports whole percents. */
    suspend fun <T> during(title: String, block: suspend (percent: (Int) -> Unit) -> T): T

    companion object {
        val NONE = object : KeepAlive {
            override suspend fun <T> during(title: String, block: suspend (percent: (Int) -> Unit) -> T) = block {}
        }
    }
}

/**
 * Holds a foreground service with a notification, and the CPU awake, while anything downloads.
 * Without it Android freezes the app a while after the screen locks, and the connection dies.
 *
 * Android can refuse (an app in the background may not start one); the download then simply runs
 * without it. [notificationId] must not be one the app uses itself.
 */
class NotificationKeepAlive(
    context: Context,
    internal val icon: Int,
    /** Shown in Android's notification settings, e.g. "Model downloads". */
    internal val channelName: String,
    /** Under the title, e.g. "Downloading". */
    internal val text: String,
    internal val notificationId: Int,
    internal val channelId: String = "model_downloads",
) : KeepAlive {
    private val app = context.applicationContext

    override suspend fun <T> during(title: String, block: suspend (percent: (Int) -> Unit) -> T): T {
        val mine = Any()
        var last = -1
        ModelDownloadService.hold(app, this, mine, title)
        try {
            return block { percent ->
                if (percent != last) { last = percent; ModelDownloadService.update(app, mine, percent) }
            }
        } finally {
            ModelDownloadService.release(mine)
        }
    }
}

/** Started by [NotificationKeepAlive]; nothing else should. */
class ModelDownloadService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(LOCK) {
            val style = style
            if (style == null) { stopSelf(); return START_NOT_STICKY }
            try {
                val shown = notification(this, style)
                if (Build.VERSION.SDK_INT >= 29) startForeground(style.notificationId, shown, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else startForeground(style.notificationId, shown)
                running = this
            } catch (_: Exception) {
                stopSelf()
                return START_NOT_STICKY
            }
            // Over before it began. Stopping any earlier would crash the app: Android insists
            // that a service started this way shows its notification first.
            if (held.isEmpty()) { finish(); return START_NOT_STICKY }
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voicepad:model-download")
                .apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        }
        return START_NOT_STICKY
    }

    /** Android 15 allows six hours a day, and closes an app that doesn't stop when told. */
    override fun onTimeout(startId: Int, fgsType: Int) = synchronized(LOCK) { finish() }

    override fun onDestroy() {
        synchronized(LOCK) { if (running === this) running = null }
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        super.onDestroy()
    }

    private fun finish() {
        running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private class Held(val title: String, var percent: Int = 0)

    internal companion object {
        private val LOCK = Any()
        private val held = LinkedHashMap<Any, Held>()
        private var style: NotificationKeepAlive? = null
        private var running: ModelDownloadService? = null

        fun hold(app: Context, look: NotificationKeepAlive, key: Any, title: String) = synchronized(LOCK) {
            style = look
            held[key] = Held(title)
            if (running == null) runCatching { app.startForegroundService(Intent(app, ModelDownloadService::class.java)) }
            Unit
        }

        fun update(app: Context, key: Any, percent: Int) = synchronized(LOCK) {
            held[key]?.percent = percent
            // Only while the service shows one: otherwise this would leave a notification behind.
            if (running != null) runCatching {
                app.getSystemService(NotificationManager::class.java).notify(style!!.notificationId, notification(app, style!!))
            }
            Unit
        }

        fun release(key: Any) = synchronized(LOCK) {
            held.remove(key)
            if (held.isEmpty()) running?.finish()
            Unit
        }

        private fun notification(context: Context, style: NotificationKeepAlive): Notification {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(style.channelId, style.channelName, NotificationManager.IMPORTANCE_LOW),
            )
            val shown = held.values.lastOrNull()
            return Notification.Builder(context, style.channelId)
                .setSmallIcon(style.icon)
                .setContentTitle(shown?.title ?: style.channelName)
                .setContentText(style.text + if (shown != null && shown.percent > 0) " · ${shown.percent}%" else "")
                .setProgress(100, shown?.percent ?: 0, shown == null || shown.percent == 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
        }
    }
}
