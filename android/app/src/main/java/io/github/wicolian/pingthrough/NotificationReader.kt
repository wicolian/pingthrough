package io.github.wicolian.pingthrough

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Reads new notifications, once the person has allowed notification access. */
class NotificationReader : NotificationListenerService() {
    private var sawCodesAtConnect = false

    override fun onListenerConnected() {
        connected = this
        sawCodesAtConnect = Needs.canSeeHiddenCodes(this)
        ForwardService.sync(this)
    }

    override fun onListenerDisconnected() {
        if (connected === this) connected = null
    }

    override fun onNotificationPosted(posted: StatusBarNotification) {
        val notification = posted.notification
        val skip = Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
        if (posted.packageName == packageName || notification.flags and skip != 0) return
        if (posted.user != Process.myUserHandle()) return // a work profile belongs to the employer
        val extras = notification.extras ?: return
        val text = textOf(notification, extras)
        if (text.isBlank()) return
        val app = appName(this, posted.packageName) ?: posted.packageName
        if (text.trim() == hiddenText) return onHidden(posted.packageName, app)
        Forwarder.offer(
            this,
            Server.Message(
                app = app,
                appId = posted.packageName,
                sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
                subtitle = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty(),
                text = text,
            ),
        )
    }

    /** Android 15 and later replaced the text. Say so in the history, so a missing code is not a mystery. */
    private fun onHidden(packageName: String, app: String) {
        if (!ForwardService.isOn(this)) return
        if (packageName != Telephony.Sms.getDefaultSmsPackage(this)) return Store(this).remember(app, packageName, Result.HIDDEN)
        // The same text message normally comes through SmsReceiver, a few seconds sooner or later.
        val posted = SystemClock.elapsedRealtime()
        Handler(Looper.getMainLooper()).postDelayed({
            if (SmsReceiver.lastSms < posted - 15_000 && ForwardService.isOn(this)) Store(this).remember(app, packageName, Result.HIDDEN)
        }, 10_000)
    }

    companion object {
        @Volatile private var connected: NotificationReader? = null

        fun component(context: Context) = ComponentName(context, NotificationReader::class.java)

        /** Android decides what a reader may see when it connects, so a new permission needs a new connection. */
        fun reconnectIfAllowedMore(context: Context) {
            val reader = connected ?: return
            if (reader.sawCodesAtConnect || !Needs.canSeeHiddenCodes(context)) return
            reader.requestUnbind()
            Handler(Looper.getMainLooper()).postDelayed({ requestRebind(component(context)) }, 1_000)
        }

        /** What Android writes in place of a hidden text, in the language of the phone. */
        private val hiddenText: String? by lazy {
            val system = Resources.getSystem()
            val id = system.getIdentifier("redacted_notification_message", "string", "android")
            if (id == 0) null else system.getString(id).trim()
        }

        private fun textOf(notification: Notification, extras: Bundle): String {
            // A chat notification repeats the older messages. Only the newest one is new.
            val chat = extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull() as? Bundle
            chat?.getCharSequence("text")?.let { return it.toString() }
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
            val body = if (big.length > text.length) big else text
            return body.ifBlank {
                extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.lastOrNull()?.toString()
                    ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            }
        }
    }
}

/** The name under the app's icon, or null if this phone does not show it to us. */
fun appName(context: Context, packageName: String): String? = try {
    val manager = context.packageManager
    manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString()
} catch (e: PackageManager.NameNotFoundException) {
    null
}
