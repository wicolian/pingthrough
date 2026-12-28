package io.github.wicolian.pingthrough

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Every message from the phone goes through [offer]. It is the only place that decides what is sent. */
object Forwarder {
    private const val GIVE_UP_AFTER = 120_000L // a sign-in code is dead by then
    private const val SAME_MESSAGE = 300_000L
    private val pool = Executors.newCachedThreadPool()
    private val recent = HashMap<String, Long>()

    /** [done] is called when the message is finished with, on any thread. */
    fun offer(context: Context, message: Server.Message, done: () -> Unit = {}) {
        val app = context.applicationContext
        val store = Store(app)
        val link = store.link
        if (link == null || !ForwardService.isOn(app)) return done()

        val code = Filter.findCode(message.text)
        val whole = store.serverKeepsAll && message.appId in store.wholeApps
        if (message.text.isBlank() || (code == null && !whole)) return done()
        // The same text message comes twice: from the phone itself, and as a notification of the messages app.
        if (!isNew(code ?: "${message.appId} ${message.sender} ${message.text}")) return done()
        if (Filter.isPrivate(message.app, message.appId, message.sender, message.subtitle, message.text)) {
            store.remember(message.app, message.appId, Result.HELD_BACK)
            return done()
        }

        val lock = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pingthrough:send")
        lock.acquire(GIVE_UP_AFTER + 25_000)
        pool.execute {
            try {
                val result = deliver(app, store, link, message)
                // Unpaired or paired with another server meanwhile: that history is gone.
                if (result != null && store.link?.url == link.url) store.remember(message.app, message.appId, result)
            } finally {
                if (lock.isHeld) lock.release()
                done()
            }
        }
    }

    /** Tries for two minutes. Null if the person paused or unpaired while it was trying. */
    private fun deliver(context: Context, store: Store, link: Link, message: Server.Message): Result? {
        val start = SystemClock.elapsedRealtime()
        var wait = 1_000L
        while (true) {
            if (store.link?.url != link.url || !ForwardService.isOn(context)) return null
            try {
                val answer = Server.send(link, message)
                if (answer.status in 200..299) return resultOf(answer)
                if (answer.status in 300..499 && answer.status !in listOf(408, 429)) return Result.FAILED
            } catch (e: IOException) {
                // No network yet, or the server is away. Try again.
            }
            if (SystemClock.elapsedRealtime() - start + wait > GIVE_UP_AFTER) return Result.FAILED
            Thread.sleep(wait)
            wait = minOf(wait * 2, 15_000)
        }
    }

    fun resultOf(answer: Server.Answer) = when (answer.body.optString("result")) {
        "kept" -> Result.KEPT
        "duplicate" -> Result.DUPLICATE
        "held-back" -> Result.HELD_BACK
        "no-code", "empty" -> Result.NOT_KEPT
        else -> Result.FAILED // something answered, but it is not a pingthrough server
    }

    /** Remembers a hash in memory for five minutes, never the text. */
    @Synchronized
    private fun isNew(text: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        recent.values.removeAll { now - it > SAME_MESSAGE }
        val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        return recent.put(hash, recent[hash] ?: now) == null
    }
}
