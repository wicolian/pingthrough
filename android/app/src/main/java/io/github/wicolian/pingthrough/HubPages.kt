package io.github.wicolian.pingthrough

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.PopupMenu
import android.widget.TextView
import java.io.IOException
import java.util.Calendar
import kotlin.concurrent.thread

/** "nightly-backup" reads "Nightly backup". Messages for one phone have no topic of their own, only a title. */
fun nameOf(context: Context, message: Message): String =
    if (message.topic == "pushover" && message.title.isNotEmpty()) message.title else nameOf(context, message.topic)

fun nameOf(context: Context, topic: String): String = when {
    topic == "pushover" -> context.getString(R.string.to_this_phone)
    else -> topic.replace(Regex("[-_]+"), " ").trim().replaceFirstChar(Char::uppercase).ifEmpty { context.getString(R.string.an_agent) }
}

/** The real logo of a sender we know, or a plain symbol for what it is about. */
fun Context.senderIcon(name: String): Drawable {
    val words = name.lowercase().split(Regex("[^a-z0-9]+")).toSet()
    fun has(vararg some: String) = some.any { it in words }
    return when {
        has("claude") -> logo(R.drawable.logo_claude)
        has("github") -> logo(R.drawable.logo_github)
        has("gmail") -> logo(R.drawable.logo_gmail)
        has("backup", "backups", "disk", "database", "storage") -> symbol(R.drawable.ic_disk, R.color.tile_disk)
        has("door", "doorbell", "bell", "home", "alarm") -> symbol(R.drawable.ic_bell, R.color.tile_door)
        has("shop", "site", "web", "website", "uptime", "status") -> symbol(R.drawable.ic_globe, R.color.tile_site)
        else -> symbol(R.drawable.ic_message)
    }
}

/** White on a full colour, where the colour tells one sender from another in a list. */
private fun Context.symbol(id: Int, color: Int): Drawable {
    val tile = getDrawable(R.drawable.tile)!!.mutate().apply { setTint(getColor(color)) }
    return LayerDrawable(arrayOf(tile, InsetDrawable(getDrawable(id)!!.mutate(), dp(9))))
}

/** The only red screen. */
fun Activity.alarmPage(message: Message, problem: String?, take: () -> Unit, quiet: () -> Unit) = Page(
    picture = Picture.ALARM,
    who = Who(
        senderIcon(message.topic), nameOf(this, message),
        getString(R.string.since, DateUtils.formatDateTime(this, message.time * 1000, DateUtils.FORMAT_SHOW_TIME)),
    ),
    title = headline(message),
    text = listOf(rest(message), getString(R.string.alarm_rings)).filter(String::isNotEmpty).joinToString(" "),
    problem = problem,
    main = Act(getString(R.string.alarm_take), run = take),
    other = Act(getString(R.string.alarm_quiet), run = quiet),
)

/** An alarm that was on the screen ended without this person: who has it, or that it is over. */
fun Activity.closedPage(message: Message, done: () -> Unit) = Page(
    picture = Picture.ON,
    who = Who(senderIcon(message.topic), nameOf(this, message), DateUtils.formatDateTime(this, message.time * 1000, DateUtils.FORMAT_SHOW_TIME)),
    title = ending(message).orEmpty(),
    text = headline(message),
    main = Act(getString(R.string.done), run = done),
)

/** What became of an alarm, or null while it is open or if it is an ordinary message. */
fun Activity.ending(message: Message): String? {
    val receipt = message.receipt?.takeIf { !it.open } ?: return null
    return when {
        Hub.isMine(message) -> getString(R.string.you_have_it)
        receipt.by.isNotEmpty() -> getString(R.string.has_it, receipt.by)
        receipt.acknowledged -> getString(R.string.somebody_has_it)
        else -> getString(R.string.alarm_over)
    }
}

/** The alarm of [before] as it is now, if somebody else ended it. */
fun endedElsewhere(before: String?): Message? =
    Hub.inbox.messages.find { it.id == before }?.takeIf { it.receipt?.open == false && !Hub.isMine(it) }

/** The title of the message, or a short text itself. */
fun Activity.headline(message: Message) = when {
    message.title.isNotEmpty() -> message.title
    message.text.length in 1..90 -> message.text
    message.text.isEmpty() && message.file.isNotEmpty() -> message.file
    else -> nameOf(this, message)
}

private fun Activity.rest(message: Message) = message.text.takeIf { it != headline(message) }.orEmpty()

fun Activity.timeLeft(question: Question): String {
    val seconds = maxOf(0, (question.end - SystemClock.elapsedRealtime()) / 1000)
    return if (seconds < 60) getString(R.string.seconds_left, seconds) else getString(R.string.minutes_left, (seconds + 30) / 60)
}

/** An alarm above the lock screen, like an alarm clock. It shows nothing but the alarm. */
class AlarmActivity : Activity() {
    private val onChange = { draw() }
    private var problem: String? = null
    private var shown: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        shown = intent.getStringExtra("id")
        setPage()
    }

    override fun onResume() {
        super.onResume()
        Hub.watch(onChange)
        draw()
    }

    override fun onPause() {
        Hub.unwatch(onChange)
        super.onPause()
    }

    private fun draw() {
        val alarm = Hub.alarm(this)
        if (alarm == null) {
            val over = endedElsewhere(shown) ?: return finish()
            return show(closedPage(over) { finish() })
        }
        if (alarm.id != shown) problem = null
        shown = alarm.id
        show(alarmPage(alarm, problem, take = { take(alarm) }, quiet = { Hub.quietForAnHour(this, alarm) }))
    }

    private fun take(alarm: Message) = Hub.takeAlarm(this, alarm) { closed ->
        problem = if (closed) null else getString(R.string.alarm_not_taken)
        if (!isDestroyed) draw()
    }
}

/** All of one message, and what can be done with it. */
class MessageActivity : Activity() {
    private val onChange = { draw() }
    private var message: Message? = null
    private var problem: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setPage()
        message = Hub.inbox.messages.find { it.id == intent.getStringExtra("id") }
        val message = message
        if (message == null) {
            // The phone started again meanwhile. The list at home has it in a moment.
            startActivity(Intent(this, MainActivity::class.java))
            return finish()
        }
        if (!message.isAlarm(System.currentTimeMillis() / 1000)) Hub.read(this, message)
        draw()
    }

    override fun onResume() {
        super.onResume()
        Hub.watch(onChange)
        draw()
    }

    override fun onPause() {
        Hub.unwatch(onChange)
        super.onPause()
    }

    private fun draw() {
        val message = message?.let { old -> Hub.inbox.messages.find { it.id == old.id } ?: old } ?: return
        val alarm = message.isAlarm(System.currentTimeMillis() / 1000)
        val acts = ArrayList<Act>()
        if (alarm) acts += Act(getString(R.string.alarm_take)) {
            Hub.takeAlarm(this, message) { closed ->
                problem = if (closed) null else getString(R.string.alarm_not_taken)
                if (!isDestroyed) draw()
            }
        }
        for (button in message.buttons) if (button.label.isNotEmpty()) acts += Act(button.label) { tap(message, button) }
        publicLink(message.link)?.let { link -> acts += Act(getString(R.string.open_link, Uri.parse(link).host)) { open(link) } }
        if (message.file.isNotEmpty()) {
            val here = message.fileLink.endsWith("/file/${message.id}")
            val link = publicLink(message.fileLink)
            if (here) acts += Act(getString(R.string.save_file, message.file)) { chooseFile(message) }
            else if (link != null) acts += Act(getString(R.string.open_link, Uri.parse(link).host)) { open(link) }
        }
        show(
            Page(
                picture = Picture.OUT,
                who = Who(senderIcon(message.topic), nameOf(this, message), ago(message.time * 1000)),
                title = headline(message),
                titleSize = if (headline(message).length > 60) 26f else 34f,
                text = message.text.takeIf { it != headline(message) && it.isNotEmpty() },
                hint = ending(message),
                problem = problem,
                choices = acts.ifEmpty { listOf(Act(getString(R.string.done), run = ::finish)) },
                back = ::finish,
            ),
        )
    }

    private fun after(good: Boolean) {
        problem = if (good) null else getString(R.string.no_connection)
        if (!isDestroyed) draw()
    }

    /** The server hears of every tap. A web request behind a button never runs on this phone. */
    private fun tap(message: Message, button: Message.Button) {
        when (button.kind) {
            "view" -> publicLink(button.value)?.let(::open)
            "copy" -> copy(button.value)
        }
        Hub.tapped(this, message, button) { status -> if (status == 200 && button.kind != "view" && button.kind != "copy") finish() else after(status == 200) }
    }

    private fun open(link: String) = try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (e: ActivityNotFoundException) {
        copy(link)
    }

    private fun chooseFile(message: Message) = startActivityForResult(
        Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
            .putExtra(Intent.EXTRA_TITLE, message.file.replace('/', '-')), 1,
    )

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val to = data?.data ?: return
        val message = message ?: return
        val link = Store(this).link ?: return
        thread {
            val good = try {
                contentResolver.openOutputStream(to)!!.use { Server.download(link, message.id, it) }
                true
            } catch (e: IOException) {
                false
            }
            runOnUiThread { after(good) }
        }
    }
}

/** How long ago, as short as a list needs it. */
internal fun Context.ago(time: Long): String {
    val minutes = (System.currentTimeMillis() - time) / 60_000
    return when {
        minutes < 1 -> getString(R.string.now)
        minutes < 60 -> getString(R.string.minutes, minutes)
        minutes < 24 * 60 -> getString(R.string.hours, minutes / 60)
        else -> DateUtils.formatDateTime(this, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
    }
}

/** "Who may ring this phone?" */
class TopicsActivity : Activity() {
    private var problem: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setPage()
        draw()
        Hub.refreshTopics(this) { good ->
            problem = if (good) null else getString(R.string.no_connection)
            if (!isDestroyed) draw()
        }
    }

    private fun draw() = show(
        Page(
            picture = Picture.PEEK,
            title = getString(R.string.ring_title),
            titleSize = 34f,
            problem = problem,
            back = ::finish,
            sheet = ::drawSheet,
            tallSheet = true,
        ),
    )

    private fun drawSheet(list: ViewGroup) {
        for (topic in Hub.topics) {
            val quiet = topic.quiet
            val state = when { topic.mute -> R.string.silent; quiet != null -> R.string.daytime; else -> R.string.always }
            val text = when {
                topic.mute -> getString(R.string.silent_text)
                quiet != null -> getString(R.string.daytime_text, local(quiet.second), local(quiet.first))
                else -> getString(R.string.always_text)
            }
            val row = row(
                list, senderIcon(topic.name), nameOf(this, topic.name), text,
                button = Act(getString(state)) { }, loud = !topic.mute && quiet == null,
            )
            row.findViewById<TextView>(R.id.rowButton).run {
                if (topic.mute) setTextColor(getColor(R.color.sub))
                setOnClickListener { choose(this, topic) }
            }
        }
        words(list, getString(if (Hub.topics.isEmpty()) R.string.ring_empty else R.string.ring_note))
    }

    private fun local(minute: Int): String {
        val at = Math.floorMod(minute + offsetNow(), 1440)
        val day = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, at / 60); set(Calendar.MINUTE, at % 60) }
        return DateUtils.formatDateTime(this, day.timeInMillis, DateUtils.FORMAT_SHOW_TIME)
    }

    private fun choose(view: TextView, topic: Topic) = PopupMenu(this, view, Gravity.END).run {
        val chosen = when { topic.mute -> R.string.silent; topic.quiet != null -> R.string.daytime; else -> R.string.always }
        for (state in listOf(R.string.always, R.string.daytime, R.string.silent)) menu.add(0, state, 0, state)
        menu.setGroupCheckable(0, true, true)
        menu.findItem(chosen).isChecked = true
        setOnMenuItemClickListener { item ->
            val next = when (item.itemId) {
                R.string.always -> Topic(topic.name, false, null)
                R.string.daytime -> Topic(topic.name, false, nightInUtc(offsetNow()))
                else -> Topic(topic.name, true, topic.quiet)
            }
            Hub.setTopic(this@TopicsActivity, next) { status ->
                problem = if (status == 200) null else getString(R.string.no_connection)
                if (!isDestroyed) draw()
            }
            true
        }
        show()
    }
}

/** The countdown on a question. */
class Tick(private val run: () -> Unit) : Runnable {
    private val handler = Handler(Looper.getMainLooper())
    fun start() { handler.removeCallbacks(this); handler.postDelayed(this, 1000) }
    fun stop() = handler.removeCallbacks(this)
    override fun run() { run.invoke() }
}
