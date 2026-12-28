package io.github.wicolian.pingthrough

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.SystemClock

/**
 * The notifications for messages, questions and alarms. None of them has a button: a question is answered on its own
 * screen, where the person sees all of it.
 */
object Alerts {
    private const val QUESTIONS = "questions"
    private const val MESSAGES = "messages"
    private const val QUIET = "quiet"
    private const val ALARMS = "alarms"
    private const val TAG = "hub:"

    private fun manager(context: Context): NotificationManager {
        val manager = context.getSystemService(NotificationManager::class.java)
        fun channel(id: String, name: Int, importance: Int, more: NotificationChannel.() -> Unit = {}) =
            manager.createNotificationChannel(NotificationChannel(id, context.getString(name), importance).apply(more))
        channel(QUESTIONS, R.string.channel_questions, NotificationManager.IMPORTANCE_HIGH)
        channel(MESSAGES, R.string.channel_messages, NotificationManager.IMPORTANCE_DEFAULT)
        channel(QUIET, R.string.channel_quiet, NotificationManager.IMPORTANCE_LOW)
        channel(ALARMS, R.string.channel_alarms, NotificationManager.IMPORTANCE_HIGH) {
            val alarm = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), alarm)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 600, 300, 600, 300, 600)
        }
        return manager
    }

    fun message(context: Context, message: Message, kind: Alert) {
        val name = nameOf(context, message)
        val channel = when (kind) { Alert.ALARM -> ALARMS; Alert.SILENT -> QUIET; else -> MESSAGES }
        val screen = if (kind == Alert.ALARM) AlarmActivity::class.java else MessageActivity::class.java
        val notification = base(context, channel, message.id, Intent(context, screen).putExtra("id", message.id))
            .setContentTitle(if (message.title.isEmpty() || message.title == name) name else "$name: ${message.title}")
            .setContentText(message.text.ifEmpty { message.file })
            .setStyle(Notification.BigTextStyle().bigText(message.text.ifEmpty { message.file }))
            .setWhen(message.time * 1000)
        if (kind == Alert.ALARM) {
            notification.setCategory(Notification.CATEGORY_ALARM).setOngoing(true).setColor(context.getColor(R.color.alarm))
                .setFullScreenIntent(open(context, message.id, Intent(context, screen)), true)
        }
        manager(context).notify(TAG + message.id, 0, notification.build())
    }

    /** With the app [open] the question is on the screen already: a sound, but nothing that lies over it. */
    fun question(context: Context, question: Question, open: Boolean) = manager(context).notify(
        TAG + question.id, 0,
        base(context, if (open) MESSAGES else QUESTIONS, question.id, Intent(context, MainActivity::class.java))
            .setContentTitle(context.getString(R.string.asks, question.from))
            .setContentText(question.text)
            .setStyle(Notification.BigTextStyle().bigText(question.text))
            .setTimeoutAfter(maxOf(1, question.end - SystemClock.elapsedRealtime()))
            .build(),
    )

    fun notice(context: Context, notice: Told) = manager(context).notify(
        TAG + notice.id, 0,
        base(context, MESSAGES, notice.id, Intent(context, MainActivity::class.java))
            .setContentTitle(notice.from).setContentText(notice.text)
            .setStyle(Notification.BigTextStyle().bigText(notice.text))
            .build(),
    )

    fun cancel(context: Context, id: String) = context.getSystemService(NotificationManager::class.java).cancel(TAG + id, 0)

    fun cancelAll(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        for (shown in manager.activeNotifications) shown.tag?.takeIf { it.startsWith(TAG) }?.let { manager.cancel(it, 0) }
    }

    private fun open(context: Context, id: String, intent: Intent): PendingIntent = PendingIntent.getActivity(
        context, id.hashCode(), intent.putExtra("id", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun base(context: Context, channel: String, id: String, intent: Intent) = Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setColor(context.getColor(R.color.notification))
        .setContentIntent(open(context, id, intent))
        .setAutoCancel(true)
}
