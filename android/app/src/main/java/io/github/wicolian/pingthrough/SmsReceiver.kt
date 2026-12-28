package io.github.wicolian.pingthrough

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Telephony

/** Gets a text message from the phone itself. Android 15 and later hide codes in notifications, but not here. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        lastSms = SystemClock.elapsedRealtime()
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)?.filterNotNull().orEmpty()
        if (parts.isEmpty()) return
        ForwardService.sync(context)
        val messagesApp = Telephony.Sms.getDefaultSmsPackage(context).orEmpty()
        val pending = goAsync()
        // Android gives a receiver about ten seconds. The send may take longer; the service keeps it alive.
        val finish = OnlyOnce { pending.finish() }
        android.os.Handler(context.mainLooper).postDelayed(finish, 8_000)
        Forwarder.offer(
            context,
            Server.Message(
                app = appName(context, messagesApp) ?: "Messages",
                appId = messagesApp,
                sender = parts[0].displayOriginatingAddress.orEmpty(),
                subtitle = "",
                text = parts.joinToString("") { it.displayMessageBody.orEmpty() },
            ),
            finish::run,
        )
    }

    private class OnlyOnce(private val action: () -> Unit) : Runnable {
        private val used = java.util.concurrent.atomic.AtomicBoolean()
        override fun run() {
            if (used.compareAndSet(false, true)) action()
        }
    }

    companion object {
        /** When the last text message came this way, in time since boot. */
        @Volatile var lastSms = -60_000L
    }
}
