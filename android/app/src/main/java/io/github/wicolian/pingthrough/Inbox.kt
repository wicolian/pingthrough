package io.github.wicolian.pingthrough

import org.json.JSONObject
import java.net.URI
import java.util.TimeZone

/** What became of an alarm that somebody has to take. [by] is the name of the phone that took it. */
class Receipt(val id: String, val acknowledged: Boolean = false, val expired: Boolean = false, val by: String = "") {
    val open get() = !acknowledged && !expired
}

/** A message from an agent or a program. Everything in it is plain text that somebody else wrote. */
class Message(
    val id: String, val event: String, val time: Long, val topic: String, val title: String, val text: String, val priority: Int,
    val read: Boolean = false, val sequence: String = "", val receipt: Receipt? = null, val silent: Boolean = false, val expires: Long = 0,
    val link: String = "", val buttons: List<Button> = emptyList(), val file: String = "", val fileLink: String = "",
) {
    class Button(val id: String, val label: String, val kind: String, val value: String)

    /** Somebody has to take it: it rings until then. A closed receipt ends it, whoever closed it. */
    fun isAlarm(now: Long) = priority >= 5 && !read && receipt?.open != false && now - time < 24 * 3600 && (expires == 0L || expires > now)

    fun asRead() = with(receipt, true)

    fun with(receipt: Receipt?, read: Boolean = this.read) =
        Message(id, event, time, topic, title, text, priority, read, sequence, receipt, silent, expires, link, buttons, file, fileLink)

    companion object {
        fun of(json: JSONObject): Message? {
            fun text(name: String, most: Int) = if (json.isNull(name)) "" else plain(json.optString(name), most)
            val id = text("id", 100)
            if (id.isEmpty()) return null
            val buttons = json.optJSONArray("actions")
            val file = json.optJSONObject("attachment")
            val receipt = json.optJSONObject("receipt")
            return Message(
                id = id, event = text("event", 20), time = json.optLong("time"), topic = text("topic", 100), title = text("title", 200),
                text = if (json.optString("encoding") == "base64") "" else text("message", 8000),
                priority = json.optInt("priority", 3), read = json.optBoolean("read"), sequence = text("sequence_id", 200),
                receipt = receipt?.let {
                    Receipt(it.optString("id"), it.optBoolean("acknowledged"), it.optBoolean("expired"), if (it.isNull("by")) "" else plain(it.optString("by"), 40))
                },
                silent = json.optString("sound") == "none", expires = json.optLong("expires"),
                link = text("click", 2000),
                buttons = (0 until minOf(buttons?.length() ?: 0, 3)).mapNotNull { buttons!!.optJSONObject(it) }.map {
                    Button(it.optString("id"), plain(it.optString("label"), 60), it.optString("action"), it.optString("value").ifEmpty { it.optString("url") })
                },
                file = plain(file?.optString("name").orEmpty(), 120), fileLink = file?.optString("url").orEmpty(),
            )
        }
    }
}

/** An agent waits for the answer. [end] is on the clock of this phone that also counts while it sleeps. */
class Question(val id: String, val text: String, val from: String, val choices: List<String>, val end: Long)

/** What was asked or told before. A plain message has no [answer]. */
class Told(val id: String, val text: String, val from: String, val time: Long, val answer: String, val choice: String)

/** Who may ring: always, or not in the [quiet] hours, or never. The hours are in UTC, as the server wants them. */
class Topic(val name: String, val mute: Boolean, val quiet: Pair<Int, Int>?) {
    fun isQuiet(minute: Int) = quiet != null && quiet.let { (from, to) -> if (from < to) minute in from until to else minute >= from || minute < to }
}

enum class Alert { NONE, SILENT, SOUND, ALARM }

/** The messages of the server, newest last. Only in memory. */
class Inbox {
    var messages = emptyList<Message>()
        private set

    /** Takes in what the server sent. True if this is news to the person: a new message, or an alarm that is sent again. */
    @Synchronized
    fun take(message: Message): Boolean {
        fun same(other: Message) = other.id == message.id ||
            message.sequence.isNotEmpty() && other.topic == message.topic && (other.sequence == message.sequence || other.id == message.sequence)
        val old = messages.find { it.id == message.id }
        when (message.event) {
            "message" -> Unit
            "delete" -> { messages = messages.filterNot(::same); return false }
            "clear" -> { messages = messages.map { if (same(it)) it.asRead() else it }; return false }
            else -> return false
        }
        // An answer that was on its way may still call an alarm open that is over. Over stays over.
        val receipt = old?.receipt?.takeIf { !it.open && message.receipt?.open == true } ?: message.receipt
        messages = (messages.filterNot(::same) + message.with(receipt, message.read || old?.read == true)).sortedBy { it.time }.takeLast(200)
        return if (receipt == null) old == null else receipt.open && old?.read != true
    }

    /** What the person did here is true at once. The server says the same a moment later. */
    @Synchronized
    fun close(id: String, by: String = "") {
        messages = messages.map { if (it.id == id && it.receipt?.open == true) it.with(Receipt(it.receipt.id, acknowledged = true, by = by)) else it }
    }

    @Synchronized
    fun markRead(id: String) { messages = messages.map { if (it.id == id) it.asRead() else it } }

    @Synchronized
    fun clear() { messages = emptyList() }
}

/** How a message may make itself heard. The same rules as on the server, which has them for its own web page. */
fun alertFor(message: Message, topic: Topic?, minute: Int) = when {
    message.read || message.priority <= 1 || topic?.mute == true -> Alert.NONE
    message.priority >= 5 -> Alert.ALARM
    message.priority == 4 -> Alert.SOUND
    message.silent || message.priority == 2 || topic?.isQuiet(minute) == true -> Alert.SILENT
    else -> Alert.SOUND
}

/** Night on this phone, 22:00 to 7:00, as minutes of the day in UTC. */
fun nightInUtc(offsetMinutes: Int) = Math.floorMod(22 * 60 - offsetMinutes, 1440) to Math.floorMod(7 * 60 - offsetMinutes, 1440)

fun offsetNow(): Int = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000

fun clock(minute: Int) = "%02d:%02d".format(java.util.Locale.ROOT, minute / 60, minute % 60)

fun minuteOf(clock: String): Int? = Regex("([01]\\d|2[0-3]):([0-5]\\d)").matchEntire(clock)?.run { groupValues[1].toInt() * 60 + groupValues[2].toInt() }

/** Without signs that nobody sees or that turn the text around, so that it reads as what it is. */
fun plain(text: String, most: Int): String =
    text.replace(Regex("[\\p{Cc}\\p{Cf}\\p{Co}&&[^\\n]]"), "").replace(Regex("\\n{3,}"), "\n\n").trim().take(most)

/** A link in a message may only go to a public https address, never into the network that the phone is in. */
fun publicLink(link: String): String? {
    val uri = runCatching { URI(link.trim()) }.getOrNull() ?: return null
    val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
    val end = host.substringAfterLast('.', "")
    val inside = end.isEmpty() || end.none { it.isLetter() } || end in setOf("local", "localhost", "internal", "lan", "home", "arpa")
    return if (uri.scheme.equals("https", true) && uri.rawUserInfo == null && !inside && ':' !in host) uri.toString() else null
}
