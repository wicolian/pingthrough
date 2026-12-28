package io.github.wicolian.pingthrough

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * What agents say and ask, see docs/phone-api.md. Kept in memory only, like on the server: after a restart the phone
 * asks again. Questions and messages never mix: only [questions] can be answered, and they come only from /now.
 */
@SuppressLint("StaticFieldLeak") // the context of the app, not of a screen
object Hub {
    val inbox = Inbox()
    @Volatile var questions = emptyList<Question>()
        private set
    @Volatile var told = emptyList<Told>()
        private set
    @Volatile var topics = emptyList<Topic>()
        private set

    /** One line that a program keeps up to date: a name, a text and a number. */
    @Volatile var glance: Triple<String, String, String>? = null
        private set

    /** The server can send messages to phones. An older one only has questions, or nothing. */
    @Volatile var hasFeed = false
        private set

    private val screens = CopyOnWriteArraySet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newSingleThreadExecutor()
    private var running: Thread? = null

    /** The home screen, which shows a question at once, is in front. */
    @Volatile var isOpen = false

    fun watch(screen: () -> Unit) { screens += screen }
    fun unwatch(screen: () -> Unit) { screens -= screen }
    private fun changed() { main.post { screens.forEach { it() } } }

    private fun epoch() = System.currentTimeMillis() / 1000

    /** The alarm that nobody took yet, unless the person asked for an hour of quiet. */
    fun alarm(context: Context): Message? = inbox.messages.lastOrNull { isRinging(context, it) }

    private fun isRinging(context: Context, message: Message) =
        message.isAlarm(epoch()) && topicOf(message)?.mute != true && Store(context).quietUntil(message.id) < System.currentTimeMillis()

    fun question(): Question? = questions.firstOrNull { it.end > SystemClock.elapsedRealtime() }

    private fun topicOf(message: Message) = topics.find { it.name == message.topic }

    // ---- listening, for as long as the service runs

    @Synchronized
    fun start(context: Context) {
        if (running?.isAlive == true) return
        val app = context.applicationContext
        running = thread(name = "hub") { listen(app) }
    }

    @Synchronized
    fun stop() {
        running?.interrupt()
        running = null
    }

    /** Another server, or none: nothing of the old one stays. */
    @Synchronized
    fun forget(context: Context) {
        stop()
        inbox.clear()
        questions = emptyList()
        told = emptyList()
        topics = emptyList()
        glance = null
        hasFeed = false
        Alerts.cancelAll(context)
        changed()
    }

    private fun listen(context: Context) {
        val me = Thread.currentThread()
        val store = Store(context)
        val link = store.link ?: return
        fun mine() = running === me && store.link?.url == link.url
        var wait = 2_000L
        while (mine()) {
            try {
                val now = refreshNow(context, link)
                if (now == 403) return // this phone was removed on the server
                if (store.hasHub != (now == 200)) store.hasHub = now == 200
                val feed = refreshFeed(context, link)
                wait = 2_000
                if (feed) {
                    val last = inbox.messages.lastOrNull()?.id ?: "all"
                    Server.listen(link, "/stream?since=$last") { event ->
                        if (!mine()) return@listen false
                        // An open question is not in the stream, so every line, also an empty one, is a moment to ask.
                        awake(context) {
                            event?.let(Message::of)?.let { heard(context, it, stream = true) }
                            refreshNow(context, link)
                            ringAgain(context)
                        }
                        mine()
                    }
                } else {
                    // Without a stream, ask now and then. Without questions there is nothing to ask for.
                    val screen = context.getSystemService(PowerManager::class.java).isInteractive
                    rest(if (now == 404) 15 * 60_000L else if (screen) 15_000L else 60_000L)
                }
            } catch (e: IOException) {
                try { rest(wait) } catch (e: InterruptedException) { return }
                wait = minOf(wait * 2, 60_000)
            } catch (e: InterruptedException) {
                return
            }
        }
    }

    private val bell = Object()

    @Throws(InterruptedException::class)
    private fun rest(time: Long) = synchronized(bell) { bell.wait(time) }

    /** The person looks at the app: no more waiting before the next try. */
    fun wake() = synchronized(bell) { bell.notifyAll() }

    private fun awake(context: Context, run: () -> Unit) {
        val lock = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pingthrough:hub")
        lock.acquire(30_000)
        try { run() } finally { if (lock.isHeld) lock.release() }
    }

    /** From the [stream], an open alarm that comes again rings again. A look at the list is only a look. */
    private fun heard(context: Context, message: Message, stream: Boolean = false) {
        val news = inbox.take(message)
        if (message.receipt?.open == false) {
            Alerts.cancel(context, message.id)
            Store(context).see(message.id)
        }
        if (message.event == "clear" || message.event == "delete") {
            Alerts.cancel(context, message.id)
            if (message.sequence.isNotEmpty()) Alerts.cancel(context, message.sequence)
        }
        if (news) alert(context, message, again = stream && message.receipt != null)
        if (message.receipt?.open == true) lookAfterAlarm(context)
        if (message.event == "message" || message.event == "clear" || message.event == "delete") changed()
    }

    private fun alert(context: Context, message: Message, again: Boolean = false) {
        val seen = Store(context).see(message.id)
        if (seen && !again) return
        val kind = alertFor(message, topicOf(message), (epoch() / 60 % 1440).toInt())
        if (kind == Alert.ALARM && !isRinging(context, message)) return
        if (kind == Alert.ALARM) lastRing[message.id] = SystemClock.elapsedRealtime()
        if (kind != Alert.NONE) Alerts.message(context, message, kind)
    }

    private val lastRing = ConcurrentHashMap<String, Long>()
    private val clock = Executors.newSingleThreadScheduledExecutor()
    private val looking = AtomicBoolean()

    /** The stream does not say when an alarm runs out, and it can be silent. So the phone asks as long as one is open. */
    private fun lookAfterAlarm(context: Context) {
        if (!looking.compareAndSet(false, true)) return
        clock.schedule({
            looking.set(false)
            val link = Store(context).link
            if (link != null) {
                try { lookAtAlarms(context, link) } catch (e: IOException) { /* later again */ }
                if (openAlarm() != null) lookAfterAlarm(context)
            }
        }, 10, TimeUnit.SECONDS)
    }

    private fun openAlarm() = inbox.messages.firstOrNull { it.receipt?.open == true && it.isAlarm(epoch()) }

    @Throws(IOException::class)
    private fun lookAtAlarms(context: Context, link: Link) {
        val since = openAlarm()?.time ?: return
        val answer = Server.get(link, "/feed?since=$since")
        if (answer.status != 200 || Store(context).link?.url != link.url) return
        for (json in answer.body.optJSONArray("messages").objects()) Message.of(json)?.let { heard(context, it) }
        changed() // also when its time is over without a word from the server
    }

    /** The server sends an alarm with a receipt again by itself, until somebody has it. For any other the phone does that. */
    private fun ringAgain(context: Context) {
        for (message in inbox.messages) {
            if (!isRinging(context, message) || message.receipt != null || epoch() - message.time > 30 * 60) continue
            if (SystemClock.elapsedRealtime() - (lastRing[message.id] ?: 0) > 55_000) alert(context, message, again = true)
        }
    }

    @Throws(IOException::class)
    private fun refreshFeed(context: Context, link: Link): Boolean {
        val answer = Server.get(link, "/feed?since=all")
        val list = answer.body.optJSONArray("messages")
        val there = answer.status == 200 && list != null
        if (answer.status >= 500 || answer.status == 429) throw IOException("later")
        if (there != hasFeed) { hasFeed = there; changed() }
        if (!there) return false
        loadTopics(link)
        moveNight(context, link)
        // What was there before this phone knew the server is not news.
        val first = !Store(context).knowsMessages
        for (json in list!!.objects()) {
            val message = Message.of(json) ?: continue
            if (first && !message.isAlarm(epoch())) Store(context).see(message.id)
            heard(context, message)
        }
        Store(context).knowsMessages = true
        val glances = Server.get(link, "/glances").body.optJSONObject("glances")
        glance = glances?.takeIf { it.length() > 0 }?.let {
            fun text(name: String) = if (it.isNull(name)) "" else plain(it.optString(name), 100)
            val number = text("count").ifEmpty { text("percent").let { part -> if (part.isEmpty()) "" else "$part%" } }
            Triple(text("title"), listOf(text("text"), text("subtext")).filter(String::isNotEmpty).joinToString(". "), number)
        }?.takeIf { it.first.isNotEmpty() || it.second.isNotEmpty() }
        changed()
        return true
    }

    /** The open questions, and what was told. Returns the status. */
    @Throws(IOException::class)
    private fun refreshNow(context: Context, link: Link): Int {
        val answer = Server.get(link, "/now")
        if (answer.status == 429 || answer.status >= 500) throw IOException("later")
        if (answer.status != 200) return answer.status
        val clock = SystemClock.elapsedRealtime()
        val open = answer.body.optJSONArray("questions").objects().map {
            Question(
                it.optString("id"), plain(it.optString("text"), 500), plain(it.optString("from"), 40),
                it.optJSONArray("choices")?.let { list -> (0 until list.length()).map(list::getString) }.orEmpty(),
                clock + (it.optDouble("seconds_left", 0.0) * 1000).toLong(),
            )
        }.filter { it.id.isNotEmpty() && it.text.isNotEmpty() }
        val before = told
        told = answer.body.optJSONArray("recent").objects().map {
            fun text(name: String) = if (it.isNull(name)) "" else plain(it.optString(name), 500)
            val id = text("id")
            // The server says how long ago. The time of a line that is known already stays as it is.
            val time = before.find { old -> old.id == id }?.time ?: (epoch() - it.optDouble("seconds_ago", 0.0).toLong())
            Told(id, text("text"), text("from"), time, text("answer"), text("choice"))
        }
        val gone = questions.filter { old -> open.none { it.id == old.id } }
        val same = gone.isEmpty() && open.size == questions.size && before.map { it.id } == told.map { it.id }
        questions = open.map { new -> questions.find { it.id == new.id } ?: new }
        val store = Store(context)
        val first = !store.knowsTold
        for (question in open) if (!store.see(question.id)) Alerts.question(context, question, open = isOpen)
        for (question in gone) Alerts.cancel(context, question.id)
        for (notice in told) if (notice.answer.isEmpty() && !store.see(notice.id) && !first) Alerts.notice(context, notice)
        store.knowsTold = true
        if (!same) changed()
        return 200
    }

    private fun JSONArray?.objects(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this!!.optJSONObject(it) }

    // ---- what the person does. [done] gets the status on the main thread, or 0 without a connection.

    private fun post(context: Context, path: String, body: JSONObject, done: (Int) -> Unit) {
        val link = Store(context).link ?: return
        pool.execute {
            val status = try { Server.post(link, path, body).status } catch (e: IOException) { 0 }
            main.post { done(status) }
        }
    }

    /** Only for an open question, and only after a tap on this very question. */
    fun answer(context: Context, question: Question, answer: String, choice: String? = null, done: (Int) -> Unit) {
        val body = JSONObject().put("id", question.id).put("answer", answer)
        if (choice != null) body.put("choice", choice)
        post(context, "/answer", body) { status ->
            if (status == 200 || status == 409) {
                questions = questions.filter { it.id != question.id }
                Alerts.cancel(context, question.id)
                if (status == 200) told = listOf(Told(question.id, question.text, question.from, epoch(), answer, choice.orEmpty())) + told
            }
            done(status)
            changed()
        }
    }

    /** The alarms that were taken on this phone. For all others the person wants to know who has it. */
    private val mine = ConcurrentHashMap.newKeySet<String>()

    fun isMine(message: Message) = message.id in mine

    /** "I have it". The server stops ringing everywhere. [done] gets false if the alarm is still open. */
    fun takeAlarm(context: Context, message: Message, done: (Boolean) -> Unit) {
        val body = JSONObject().put("id", message.id)
        if (message.receipt == null) return post(context, "/read", body) { status ->
            if (status == 200) { mine += message.id; read(context, message) }
            done(status == 200)
        }
        post(context, "/ack", body) { status ->
            if (status == 200) mine += message.id
            if (status == 200 || status == 409) {
                // 409: somebody was faster, or its time is over. The list says which.
                inbox.close(message.id)
                Alerts.cancel(context, message.id)
                if (status == 200) read(context, message)
                val link = Store(context).link
                if (status == 409 && link != null) pool.execute { try { lookAgain(context, link, message) } catch (e: IOException) { /* it is closed anyway */ } }
            }
            done(status == 200 || status == 409)
            changed()
        }
    }

    @Throws(IOException::class)
    private fun lookAgain(context: Context, link: Link, message: Message) {
        val answer = Server.get(link, "/feed?since=${message.time}")
        for (json in answer.body.optJSONArray("messages").objects()) Message.of(json)?.takeIf { it.id == message.id }?.let { heard(context, it) }
    }

    fun quietForAnHour(context: Context, message: Message) {
        Store(context).setQuiet(message.id, System.currentTimeMillis() + 3_600_000)
        Alerts.cancel(context, message.id)
        changed()
    }

    fun read(context: Context, message: Message) {
        Alerts.cancel(context, message.id)
        if (message.read) return
        inbox.markRead(message.id)
        post(context, "/read", JSONObject().put("id", message.id)) {}
        changed()
    }

    /** Tells the server which button was tapped. It never answers a question. */
    fun tapped(context: Context, message: Message, button: Message.Button, done: (Int) -> Unit) =
        post(context, "/act", JSONObject().put("id", message.id).put("action", button.id), done)

    @Throws(IOException::class)
    private fun loadTopics(link: Link) {
        val answer = Server.get(link, "/topics")
        if (answer.status != 200) return
        topics = answer.body.optJSONArray("topics").objects().map {
            val quiet = it.optJSONArray("quiet")
            val from = minuteOf(quiet?.optString(0).orEmpty())
            val to = minuteOf(quiet?.optString(1).orEmpty())
            Topic(it.optString("topic"), it.optBoolean("mute"), if (from != null && to != null) from to to else null)
        }.filter { it.name.isNotEmpty() }
    }

    /** The server has the quiet hours in UTC. After a flight, or when summer time starts, they have to move. */
    @Throws(IOException::class)
    private fun moveNight(context: Context, link: Link) {
        val store = Store(context)
        val old = nightInUtc(store.nightOffset)
        val new = nightInUtc(offsetNow())
        if (old == new) return
        for (topic in topics.filter { it.quiet == old }) {
            val body = JSONObject().put("topic", topic.name).put("mute", topic.mute)
            Server.post(link, "/topics", body.put("quiet", JSONArray(listOf(clock(new.first), clock(new.second)))))
        }
        store.nightOffset = offsetNow()
        loadTopics(link)
    }

    /** Asks for the list of who may ring. [done] gets false without a connection. */
    fun refreshTopics(context: Context, done: (Boolean) -> Unit) {
        val link = Store(context).link ?: return
        pool.execute {
            val good = try { loadTopics(link); true } catch (e: IOException) { false }
            main.post { done(good) }
        }
    }

    fun setTopic(context: Context, topic: Topic, done: (Int) -> Unit) {
        val quiet = topic.quiet?.let { JSONArray(listOf(clock(it.first), clock(it.second))) }
        val body = JSONObject().put("topic", topic.name).put("mute", topic.mute).put("quiet", quiet ?: JSONObject.NULL)
        post(context, "/topics", body) { status ->
            if (status == 200) {
                topics = topics.map { if (it.name == topic.name) topic else it }
                if (topic.quiet != null) Store(context).nightOffset = offsetNow()
            }
            done(status)
            changed()
        }
    }
}
