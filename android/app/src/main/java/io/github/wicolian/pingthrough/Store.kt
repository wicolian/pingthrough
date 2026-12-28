package io.github.wicolian.pingthrough

import android.content.Context
import android.content.SharedPreferences

/** One line of the on-screen history. There is no field for the message on purpose. */
class Entry(val time: Long, val app: String, val appId: String, val result: Result)

enum class Result(val label: Int, val color: Int) {
    KEPT(R.string.result_kept, R.color.sub),
    DUPLICATE(R.string.result_duplicate, R.color.sub),
    NOT_KEPT(R.string.result_not_kept, R.color.sub),
    HELD_BACK(R.string.result_held_back, R.color.sub),
    HIDDEN(R.string.result_hidden, R.color.held),
    FAILED(R.string.result_failed, R.color.failed),
}

/** Everything the app remembers: the link, the choices, and the last results. Never a message. */
class Store(context: Context) {
    val prefs: SharedPreferences = context.applicationContext.getSharedPreferences("pingthrough", Context.MODE_PRIVATE)

    val link: Link? get() = prefs.getString("url", null)?.let { Link.parse(it, BuildConfig.DEBUG) }

    var paused: Boolean
        get() = prefs.getBoolean("paused", false)
        set(value) = prefs.edit().putBoolean("paused", value).apply()

    /** The person went through the setup to its end. */
    var setUp: Boolean
        get() = prefs.getBoolean("setUp", false)
        set(value) = prefs.edit().putBoolean("setUp", value).apply()

    /** What the person chose not to allow during the setup, by name of [Need]. */
    var skipped: Set<String>
        get() = prefs.getStringSet("skipped", emptySet())!!.toSet()
        set(value) = prefs.edit().putStringSet("skipped", value).apply()

    /** The server has questions for this phone. Then the phone also listens while it is paused. */
    var hasHub: Boolean
        get() = prefs.getBoolean("hub", false)
        set(value) = prefs.edit().putBoolean("hub", value).apply()

    /** Since when a message or a notice is news: not before the first look at what the server has. */
    var knowsMessages: Boolean
        get() = prefs.getBoolean("knowsMessages", false)
        set(value) = prefs.edit().putBoolean("knowsMessages", value).apply()
    var knowsTold: Boolean
        get() = prefs.getBoolean("knowsTold", false)
        set(value) = prefs.edit().putBoolean("knowsTold", value).apply()

    /** The offset from UTC, in minutes, that the quiet hours on the server were made with. */
    var nightOffset: Int
        get() = prefs.getInt("nightOffset", 0)
        set(value) = prefs.edit().putInt("nightOffset", value).apply()

    /** Remembers the number of a message, never its text, so that it rings once. True if it was there before. */
    @Synchronized
    fun see(id: String): Boolean {
        val seen = prefs.getString("seen", "")!!.lines()
        if (id in seen) return true
        prefs.edit().putString("seen", (listOf(id) + seen).take(400).joinToString("\n")).apply()
        return false
    }

    /** One alarm at a time can be quiet for an hour. */
    fun quietUntil(id: String): Long = if (prefs.getString("quietAlarm", null) == id) prefs.getLong("quietUntil", 0) else 0
    fun setQuiet(id: String, until: Long) = prefs.edit().putString("quietAlarm", id).putLong("quietUntil", until).apply()

    /** The server keeps whole notifications too. It says so in its answer to a link check. */
    var serverKeepsAll: Boolean
        get() = prefs.getBoolean("keepAll", false)
        set(value) = prefs.edit().putBoolean("keepAll", value).apply()

    /** Package names of the apps whose whole notifications are sent. */
    var wholeApps: Set<String>
        get() = prefs.getStringSet("wholeApps", emptySet())!!.toSet()
        set(value) = prefs.edit().putStringSet("wholeApps", value).apply()

    /** A new server starts with the safest choices: codes only, no apps. */
    fun pair(link: Link, keepsAll: Boolean) =
        prefs.edit().clear().putString("url", link.url).putBoolean("keepAll", keepsAll).apply()

    fun unpair() = prefs.edit().clear().apply()

    val history: List<Entry>
        get() = prefs.getString("history", "")!!.lines().mapNotNull { line ->
            val part = line.split('\t')
            val result = Result.entries.find { it.name == part.getOrNull(1) }
            // Lines from the first version of the app have no id of the app.
            if (part.size in 3..4 && result != null) Entry(part[0].toLong(), part[2], part.getOrElse(3) { "" }, result) else null
        }

    @Synchronized
    fun remember(app: String, appId: String, result: Result) {
        val line = "${System.currentTimeMillis()}\t$result\t${app.replace(Regex("\\s"), " ").take(40)}\t$appId"
        val old = prefs.getString("history", "")!!.lines().filter { it.isNotEmpty() }
        prefs.edit().putString("history", (listOf(line) + old).take(30).joinToString("\n")).apply()
    }
}
