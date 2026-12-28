package io.github.wicolian.pingthrough

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Shows "Sending to HOST" for as long as the app forwards. It also keeps the network open while the screen is off.
 * No notification, no forwarding: see [isOn].
 */
class ForwardService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PAUSE -> setPaused(this, true)
            RESUME -> setPaused(this, false)
        }
        // Android wants every started foreground service to show itself, even one that stops at once.
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        val notification = if (isOn(this)) sending(this) else paused(this, stays = true)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification, type) else startForeground(ID, notification)
        if (isOn(this) || isListening(this)) {
            if (Store(this).setUp) Hub.start(this)
            return START_STICKY
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Hub.stop()
        super.onDestroy()
    }

    companion object {
        private const val ID = 1
        private const val PAUSED_ID = 2
        private const val CHANNEL = "sending"
        private const val PAUSE = "pause"
        private const val RESUME = "resume"

        /** Paired, not paused, allowed to read something, and visible to the person. Checked before every single send. */
        fun isOn(context: Context): Boolean {
            val store = Store(context)
            return store.link != null && !store.paused && Needs.canRead(context) && canShow(context)
        }

        /** Questions and messages also come while no codes are sent. Nothing leaves the phone for that but its answers. */
        private fun isListening(context: Context): Boolean {
            val store = Store(context)
            return store.link != null && store.setUp && store.hasHub && canShow(context)
        }

        fun canShow(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            makeChannel(context, manager)
            return manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }

        /** Starts or stops the service to match the settings. Safe to call at any time. */
        fun sync(context: Context) {
            val intent = Intent(context, ForwardService::class.java)
            if (!isOn(context) && !isListening(context)) {
                context.stopService(intent)
                return
            }
            context.getSystemService(NotificationManager::class.java).cancel(PAUSED_ID)
            try {
                context.startForegroundService(intent)
            } catch (e: IllegalStateException) {
                // Android refuses this from the background at some moments. The next message or screen tries again.
            }
        }

        fun setPaused(context: Context, paused: Boolean) {
            Store(context).paused = paused
            val manager = context.getSystemService(NotificationManager::class.java)
            if (paused && canShow(context) && !isListening(context)) manager.notify(PAUSED_ID, paused(context)) else manager.cancel(PAUSED_ID)
            sync(context)
        }

        private fun sending(context: Context): Notification {
            val store = Store(context)
            val apps = if (store.serverKeepsAll) store.wholeApps.size else 0
            return base(context)
                .setContentTitle(context.getString(R.string.sending_to, store.link?.host.orEmpty()))
                .setContentText(
                    if (apps == 0) context.getString(R.string.mode_codes)
                    else context.resources.getQuantityString(R.plurals.mode_apps, apps, apps),
                )
                .setOngoing(true)
                // From Android 14 a person can swipe this away. While the app still sends, it comes back.
                .setDeleteIntent(command(context, "show"))
                .addAction(action(context, R.string.pause, PAUSE))
                .build()
        }

        /** With [stays] it is the notification of the service, which still listens for questions. */
        private fun paused(context: Context, stays: Boolean = false): Notification {
            val paused = Store(context).paused
            return base(context)
                .setContentTitle(context.getString(if (paused) R.string.paused_title else R.string.listening_title))
                .setContentText(context.getString(if (paused) R.string.paused_text else R.string.listening_text))
                .setAutoCancel(!stays)
                .setOngoing(stays)
                .apply { if (paused) addAction(action(context, R.string.resume, RESUME)) }
                .build()
        }

        private fun base(context: Context) = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.notification))
            .setShowWhen(false)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }

        private fun action(context: Context, label: Int, name: String) =
            Notification.Action.Builder(null, context.getString(label), command(context, name)).build()

        private fun command(context: Context, name: String) = PendingIntent.getForegroundService(
            context, name.hashCode(), Intent(context, ForwardService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE,
        )

        private fun makeChannel(context: Context, manager: NotificationManager) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.channel), NotificationManager.IMPORTANCE_LOW)
                    .apply { setShowBadge(false) },
            )
        }
    }
}

/** After a restart or an update of the app, carry on as before. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            ForwardService.sync(context)
        }
    }
}
