package io.github.wicolian.pingthrough

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.text.Editable
import android.text.SpannableString
import android.text.TextPaint
import android.text.TextWatcher
import android.text.format.DateUtils
import android.text.style.MetricAffectingSpan
import android.view.HapticFeedbackConstants
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.random.Random

/** Connect, then the setup one step at a time, then home: what is true now, and what came through last. */
class MainActivity : Activity() {
    private lateinit var store: Store
    private val onChange = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> runOnUiThread { draw() } }

    /** The person pastes the link instead of scanning it. */
    private var pasting = false

    /** The step that Android refused, and whether the person has been to App info since. */
    private var refused: Need? = null
    private var sawAppInfo = false

    private enum class Test { NONE, SENDING, ARRIVED, FAILED }
    private var test = Test.NONE
    private var testCode = ""
    private var testProblem = ""

    private var wholeHistory = false

    /** One permission that the person wants to look at now, from the settings or from the list at home. */
    private var focus: Need? = null

    /** The time of the newest line that was on the screen, so that the capsule moves once for each code. */
    private var newest = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refused = savedInstanceState?.getString("refused")?.let(Need::valueOf)
        sawAppInfo = savedInstanceState?.getBoolean("sawAppInfo") ?: false
        pasting = savedInstanceState?.getBoolean("pasting") ?: false
        focus = (savedInstanceState?.getString("focus") ?: intent.getStringExtra("need"))?.let(Need::valueOf)
        store = Store(this)
        newest = store.history.firstOrNull()?.time ?: 0
        setPage()
        findViewById<EditText>(R.id.paste).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable) = draw()
        })
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putString("refused", refused?.name)
        state.putBoolean("sawAppInfo", sawAppInfo)
        state.putBoolean("pasting", pasting)
        state.putString("focus", focus?.name)
    }

    /** Opened again, for example from its notification: back to what is true now. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (store.setUp && test != Test.SENDING) test = Test.NONE
        focus = intent.getStringExtra("need")?.let(Need::valueOf)
    }

    override fun onResume() {
        super.onResume()
        store.prefs.registerOnSharedPreferenceChangeListener(onChange)
        ForwardService.sync(this)
        NotificationReader.reconnectIfAllowedMore(this)
        draw()
        askServerWhatItKeeps()
    }

    override fun onPause() {
        store.prefs.unregisterOnSharedPreferenceChangeListener(onChange)
        super.onPause()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        // Android does not show its question again after two refusals, or for a restricted app. Then only settings help.
        val forGood = permissions.zip(results.toList()).any { (name, result) ->
            result != PackageManager.PERMISSION_GRANTED && !shouldShowRequestPermissionRationale(name)
        }
        if (forGood && code == Need.SHOW.ordinal) Needs.openNotificationSettings(this)
        if (forGood && code == Need.SMS.ordinal) {
            refused = Need.SMS
            sawAppInfo = false
        }
        ForwardService.sync(this)
        draw()
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code == SCAN) ScanActivity.take().firstOrNull()?.let(::openLink)
    }

    private fun ask(need: Need) {
        // Android does not tell whether it blocked this one. If it is still missing afterwards, the help shows.
        if (need == Need.READ && Build.VERSION.SDK_INT >= 33 && refused != need) {
            refused = need
            sawAppInfo = false
        }
        store.skipped -= need.name
        Needs.ask(this, need)
    }

    private fun draw() {
        val link = store.link
        val focused = focus?.takeIf { link != null && !Needs.has(this, it) }
        focus = focused
        listenForBack()
        show(
            when {
                link == null -> if (pasting) pastePage() else startPage()
                test == Test.ARRIVED -> arrivedPage(link)
                focused != null -> needPage(focused, link, ::leave)
                !store.setUp && !store.paused -> setupPage(link)
                else -> homePage(link)
            },
        )
        val last = store.history.firstOrNull()
        if (last != null && last.time > newest) {
            newest = last.time
            if (link != null && store.setUp && test == Test.NONE && last.result == Result.KEPT && !store.paused) {
                findViewById<Stage>(R.id.stage).send(Stage.REST.toInt(), next = true)
            }
        }
    }

    // ---- the back gesture: out of a page that lies on top of another, before it leaves the app

    private fun canLeave() = when {
        store.link == null -> pasting
        else -> focus != null || test == Test.ARRIVED && store.setUp
    }

    private fun leave() {
        pasting = false
        focus = null
        if (test == Test.ARRIVED) test = Test.NONE
        draw()
    }

    private var backListener: Any? = null

    private fun listenForBack() {
        if (Build.VERSION.SDK_INT < 33 || canLeave() == (backListener != null)) return
        val old = backListener as OnBackInvokedCallback?
        if (old != null) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(old)
        backListener = if (old != null) null else OnBackInvokedCallback { leave() }.also {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
        }
    }

    @SuppressLint("GestureBackNavigation") // newer ones use listenForBack
    @Deprecated("Only for Android 12 and older")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (canLeave()) leave() else super.onBackPressed()
    }

    // ---- connect

    private fun startPage() = Page(
        picture = Picture.EMPTY,
        title = getString(R.string.start_title),
        text = getString(R.string.start_text),
        command = getString(R.string.start_command),
        main = Act(getString(R.string.open_camera)) { startActivityForResult(ScanActivity.intent(this, accounts = false), SCAN) },
        other = Act(getString(R.string.paste_instead)) { pasting = true; draw() },
    )

    private fun pastePage(): Page {
        val pasted = findViewById<EditText>(R.id.paste).text.toString()
        return Page(
            picture = Picture.EMPTY,
            title = getString(R.string.paste_title),
            text = getString(R.string.paste_text),
            paste = true,
            main = Act(getString(R.string.paste_continue), pasted.isNotBlank()) { openLink(pasted) },
            other = Act(getString(R.string.use_camera)) { pasting = false; draw() },
        )
    }

    /** A scanned or pasted link gets the same question as an opened one. */
    private fun openLink(text: String) =
        startActivity(Intent(this, PairActivity::class.java).setData(Uri.parse(text.trim())))

    // ---- setup

    /** One step at a time. Each step moves the capsule on, and the last one shows that a code really arrives. */
    private fun setupPage(link: Link): Page {
        val steps = Needs.all(this)
        val next = steps.firstOrNull { !Needs.has(this, it) && it.name !in store.skipped }
        val position = if (next == null) steps.size else steps.indexOf(next)
        val step = position + 1 to steps.size + 1
        val connected = getString(R.string.setup_connected, link.host)
        if (next != null) return needPage(next, link, null, step, connected)
        return Page(
            picture = Picture.START,
            title = getString(R.string.setup_last),
            text = getString(R.string.setup_test_why),
            problem = testProblem.takeIf { test == Test.FAILED },
            main = testAct(),
            other = Act(getString(R.string.skip)) { finishSetup() },
            step = step,
            connected = connected,
        )
    }

    private fun finishSetup() {
        test = Test.NONE
        if (store.setUp) draw() else store.setUp = true
    }

    /**
     * The question for one permission: what it is for, before Android asks. In the setup, at home when it went
     * missing, or on its own. Then [leave] goes back.
     */
    private fun needPage(need: Need, link: Link, leave: (() -> Unit)? = null, step: Pair<Int, Int>? = null, connected: String? = null): Page {
        val home = step == null && leave == null
        val settings = if (home) ::openSettings else null
        val sheet: ((ViewGroup) -> Unit)? = if (home) ::drawSheet else null
        val button = Act(getString(need.button)) { ask(need) }
        if (refused == need) {
            // Android said no. Say what to do, and make the next tap the large button.
            val appInfo = Act(getString(R.string.app_info)) { sawAppInfo = true; Needs.openAppInfo(this); draw() }
            return Page(
                picture = need.picture,
                title = getString(R.string.refused_title),
                titleSize = 34f,
                text = if (Build.VERSION.SDK_INT >= 33) getString(R.string.restricted, getString(need.button)) else getString(R.string.refused),
                main = if (sawAppInfo) button else appInfo,
                other = if (sawAppInfo) appInfo else button,
                back = leave, step = step, connected = connected, settings = settings, sheet = sheet,
            )
        }
        // Skipping one way to read codes makes the other one necessary. Then this leads back.
        val skipped = Need.SMS.takeIf { need == Need.READ && it.name in store.skipped }
        return Page(
            picture = need.picture,
            title = getString(need.title),
            titleSize = if (home) 34f else 38f,
            text = getString(need.why),
            note = if (home) null else example(need, link),
            main = button,
            other = when {
                leave != null -> Act(getString(R.string.not_now), run = leave)
                Needs.canSkip(this, need) -> Act(getString(R.string.skip)) { store.skipped += need.name }
                skipped != null -> Act(getString(skipped.button)) { store.skipped -= skipped.name }
                else -> null
            },
            back = leave, step = step, connected = connected, settings = settings, sheet = sheet,
        )
    }

    /** What the permission is about, as the person sees it on the phone. */
    private fun example(need: Need, link: Link): Note? {
        val now = getString(R.string.now)
        val code = getString(R.string.sample_code)
        val sender = getString(R.string.sample_sender)
        return when (need) {
            Need.SHOW -> Note(appIcon(packageName), getString(R.string.sending_to, link.name), getString(R.string.mode_codes), now)
            Need.SMS -> Note(
                Telephony.Sms.getDefaultSmsPackage(this)?.let(::appIcon) ?: logo(R.drawable.logo_messages), sender, code, now,
            )
            Need.READ -> Note(appIcon("com.google.android.gm") ?: logo(R.drawable.logo_gmail), sender, code, now)
            Need.BATTERY -> null
        }
    }

    // ---- the test

    private fun testAct() = Act(getString(if (test == Test.SENDING) R.string.test_sending else R.string.test), test != Test.SENDING) { sendTest() }

    private fun arrivedPage(link: Link) = Page(
        picture = Picture.OUT,
        title = getString(R.string.setup_works),
        titleSize = 30f,
        text = bold(getString(R.string.setup_works_text, link.name), link.name),
        huge = testCode,
        main = Act(getString(R.string.done)) { finishSetup() },
        step = if (store.setUp) null else (Needs.all(this).size + 1).let { it to it },
    )

    private fun sendTest() {
        val link = store.link ?: return
        test = Test.SENDING
        draw()
        val code = Random.nextInt(100_000, 1_000_000)
        val message = Server.Message(getString(R.string.app_name), packageName, "Test", "", "$code is your pingthrough test code")
        thread {
            val problem = try {
                val answer = Server.send(link, message)
                when {
                    answer.status == 403 -> getString(R.string.link_removed, link.host)
                    Forwarder.resultOf(answer) == Result.KEPT -> null
                    else -> getString(R.string.test_other, link.host, answer.status)
                }
            } catch (e: IOException) {
                getString(R.string.unreachable, link.host)
            }
            runOnUiThread {
                if (isDestroyed || store.link?.url != link.url) return@runOnUiThread
                val stage = findViewById<Stage>(R.id.stage)
                if (problem == null) stage.send(if (store.setUp) Stage.REST.toInt() else 2) {
                    testCode = code.toString().chunked(3).joinToString(" ")
                    finishTest(Test.ARRIVED, "")
                } else finishTest(Test.FAILED, problem)
            }
        }
    }

    private fun finishTest(result: Test, problem: String) {
        if (isDestroyed) return
        if (Build.VERSION.SDK_INT >= 30) {
            window.decorView.performHapticFeedback(
                if (result == Test.ARRIVED) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT,
            )
        }
        test = result
        testProblem = problem
        draw()
    }

    // ---- home

    private fun homePage(link: Link): Page {
        val on = ForwardService.isOn(this)
        if (store.paused) return Page(
            picture = Picture.PAUSED,
            title = getString(R.string.home_paused),
            titleSize = 34f,
            main = Act(getString(R.string.resume)) { ForwardService.setPaused(this, false) },
            settings = ::openSettings,
            sheet = ::drawSheet,
        )
        if (!on) missing().firstOrNull()?.let { return needPage(it, link) }
        return Page(
            picture = Picture.ON,
            title = getString(R.string.home_on, link.name),
            titleSize = 34f,
            problem = testProblem.takeIf { test == Test.FAILED },
            left = Act(getString(R.string.pause)) { ForwardService.setPaused(this, true) },
            right = testAct(),
            settings = ::openSettings,
            sheet = ::drawSheet,
        )
    }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))

    /** What Android does not allow (any more), without what the person skipped on purpose. If that stops all, those too. */
    private fun missing(): List<Need> {
        val all = Needs.all(this).filterNot { Needs.has(this, it) }
        val open = all.filter { it.name !in store.skipped }
        return if (ForwardService.isOn(this) || open.any { it != Need.BATTERY }) open else all
    }

    private fun drawSheet(list: ViewGroup) {
        // First what needs the person, then what came through.
        if (ForwardService.isOn(this)) for (need in missing()) {
            row(list, symbol(need.icon), getString(need.label), getString(R.string.missing), button = Act(getString(R.string.allow)) { focus = need; draw() }, loud = true)
        }
        // Not every Android 15 or later hides codes, so this help shows only after it happened.
        val history = store.history
        if (history.any { it.result == Result.HIDDEN } && !Needs.canSeeHiddenCodes(this)) {
            row(
                list, symbol(R.drawable.ic_eye_off), getString(R.string.hidden_row), getString(R.string.hidden_row_text),
                button = Act(getString(R.string.hidden_show)) { startActivity(Intent(this, HiddenActivity::class.java)) }, loud = true,
            )
        }
        val shown = if (wholeHistory) history else history.take(4)
        val icons = HashMap<String, Drawable?>()
        for (entry in shown) historyRow(list, entry, icons)
        if (history.isEmpty()) words(list, getString(R.string.history_empty))
        if (shown.size < history.size) {
            val more = layoutInflater.inflate(R.layout.more, list, false) as TextView
            more.text = getString(R.string.history_all, history.size)
            more.setOnClickListener { wholeHistory = true; draw() }
            list.addView(more)
        }
        words(list, getString(R.string.history_note))
    }

    private fun historyRow(list: ViewGroup, entry: Entry, icons: HashMap<String, Drawable?>) {
        val held = entry.result == Result.HELD_BACK
        val clock = DateUtils.formatDateTime(this, entry.time, DateUtils.FORMAT_SHOW_TIME or
            if (DateUtils.isToday(entry.time)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
        val icon = if (held) symbol(R.drawable.ic_lock) else icons.getOrPut(entry.appId) { appIcon(entry.appId) } ?: symbol(R.drawable.ic_code)
        val title = if (held) getString(R.string.held_title) else entry.app
        val result = if (held) getString(R.string.held_from, entry.app) else getString(entry.result.label)
        // The full list is for looking something up, so it has the exact time.
        val row = row(list, icon, title, result, time = if (wholeHistory) clock else ago(entry.time), say = "$title. $result. $clock")
        row.findViewById<TextView>(R.id.rowText).setTextColor(getColor(entry.result.color))
    }

    private fun ago(time: Long): String {
        val minutes = (System.currentTimeMillis() - time) / 60_000
        return when {
            minutes < 1 -> getString(R.string.now)
            minutes < 60 -> getString(R.string.minutes, minutes)
            minutes < 24 * 60 -> getString(R.string.hours, minutes / 60)
            else -> DateUtils.formatDateTime(this, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
        }
    }

    private fun askServerWhatItKeeps() {
        val link = store.link ?: return
        thread {
            val answer = try { Server.check(link) } catch (e: IOException) { return@thread }
            val all = answer.body.optString("keep") == "all"
            if (answer.status == 200 && store.link?.url == link.url && all != store.serverKeepsAll) store.serverKeepsAll = all
        }
    }

    companion object {
        private const val SCAN = 100

        /** Opens the main screen at the question for one permission. */
        fun intent(context: Context, need: Need): Intent = Intent(context, MainActivity::class.java)
            .putExtra("need", need.name).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}

/** The name of the server stands out in a sentence. */
fun bold(text: String, part: String): CharSequence = SpannableString(text).apply {
    val start = text.indexOf(part)
    if (start < 0) return@apply
    val heavy = object : MetricAffectingSpan() {
        override fun updateMeasureState(paint: TextPaint) { paint.fontVariationSettings = "'wght' 700" }
        override fun updateDrawState(paint: TextPaint) = updateMeasureState(paint)
    }
    setSpan(heavy, start, start + part.length, 0)
}
