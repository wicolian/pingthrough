package io.github.wicolian.pingthrough

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.io.IOException
import java.text.DateFormat
import kotlin.concurrent.thread
import kotlin.random.Random

/** The one main screen: how to pair, then the setup one step at a time, then the state of the forwarding. */
class MainActivity : Activity() {
    private lateinit var store: Store
    private val onChange = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> runOnUiThread { draw() } }

    /** The step that Android refused, and whether the person has been to App info since. */
    private var refused: Need? = null
    private var sawAppInfo = false

    private enum class Test { NONE, SENDING, ARRIVED, FAILED }
    private var test = Test.NONE
    private var testText = ""

    private var wholeHistory = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refused = savedInstanceState?.getString("refused")?.let(Need::valueOf)
        sawAppInfo = savedInstanceState?.getBoolean("sawAppInfo") ?: false
        store = Store(this)
        setScreen(R.layout.main)
        val paste = findViewById<EditText>(R.id.paste)
        paste.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable) { findViewById<Button>(R.id.pasteContinue).isEnabled = s.isNotBlank() }
        })
        click(R.id.pasteContinue) { openPasted() }
        click(R.id.pause) { ForwardService.setPaused(this, !store.paused) }
        click(R.id.test) { sendTest() }
        click(R.id.hiddenShow) {
            findViewById<View>(R.id.hiddenHow).show(true)
            findViewById<View>(R.id.hiddenShow).show(false)
        }
        click(R.id.copyCommand) {
            getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("command", getString(R.string.hidden_command)))
        }
        click(R.id.enhanced) {
            try {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_ASSISTANT_SETTINGS))
            } catch (e: android.content.ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
        click(R.id.historyAll) { wholeHistory = true; draw() }
        click(R.id.chooseApps) { startActivity(Intent(this, AppsActivity::class.java)) }
        click(R.id.unpair) { askUnpair() }
    }

    private fun click(id: Int, action: () -> Unit) = findViewById<Button>(id).setOnClickListener { action() }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putString("refused", refused?.name)
        state.putBoolean("sawAppInfo", sawAppInfo)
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

    private fun ask(need: Need) {
        // Android does not tell whether it blocked this one. If it is still missing afterwards, the help shows.
        if (need == Need.READ && Build.VERSION.SDK_INT >= 33 && refused != need) {
            refused = need
            sawAppInfo = false
        }
        store.skipped -= need.name
        Needs.ask(this, need)
    }

    private fun skip(need: Need) {
        store.skipped += need.name
    }

    private fun draw() {
        val link = store.link
        val setup = link != null && !store.setUp && !store.paused
        findViewById<View>(R.id.unpaired).show(link == null)
        findViewById<View>(R.id.setup).show(setup)
        findViewById<View>(R.id.daily).show(link != null && !setup)
        findViewById<View>(R.id.step).show(setup)
        when {
            link == null -> drawStart()
            setup -> drawSetup(link)
            else -> drawDaily(link)
        }
    }

    private fun title(text: Int, color: Int = R.color.ink) = findViewById<TextView>(R.id.title).run {
        setTextColor(getColor(color))
        if (this.text != getString(text)) setText(text) // a screen reader reads it out again on every change
    }

    private fun drawStart() {
        title(R.string.start_title)
        findViewById<RouteView>(R.id.startRoute).show(listOf(RouteView.Stop.NOW, RouteView.Stop.LATER), 0)
    }

    /** One step at a time. Each step makes the line longer, and the last one shows that a code really arrives. */
    private fun drawSetup(link: Link) {
        val steps = Needs.all(this)
        val next = steps.firstOrNull { !Needs.has(this, it) && it.name !in store.skipped }
        val position = if (next == null) steps.size else steps.indexOf(next)
        title(if (next != null) R.string.setup_title else if (test == Test.ARRIVED) R.string.setup_works else R.string.setup_last)
        findViewById<TextView>(R.id.step).text = getString(R.string.setup_step, position + 1, steps.size + 1)

        val route = findViewById<RouteView>(R.id.setupRoute)
        route.removeAllViews()
        row(route, getString(R.string.setup_connected, link.host), done = true)
        for (need in steps) needRow(route, need, need == next)
        testRow(route, next == null)
        val stops = steps.map {
            if (Needs.has(this, it)) RouteView.Stop.DONE else if (it == next) RouteView.Stop.NOW else RouteView.Stop.LATER
        }
        val last = when {
            next != null -> RouteView.Stop.LATER
            test == Test.ARRIVED -> RouteView.Stop.DONE
            else -> RouteView.Stop.NOW
        }
        route.show(listOf(RouteView.Stop.DONE) + stops + last, position + 1)
    }

    private fun row(list: ViewGroup, title: String, done: Boolean = false, now: Boolean = false): View {
        val row = LayoutInflater.from(this).inflate(R.layout.step_row, list, false)
        row.findViewById<TextView>(R.id.title).apply {
            text = title
            if (done) setTextColor(getColor(R.color.quiet))
            if (now) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        row.findViewById<View>(R.id.now).show(now)
        // Room for the line. A margin that is set after addView is not measured.
        if (list is RouteView) {
            (row.layoutParams as LinearLayout.LayoutParams).marginStart = resources.getDimensionPixelSize(R.dimen.beside_line)
        }
        list.addView(row)
        return row
    }

    private fun needRow(list: ViewGroup, need: Need, now: Boolean) {
        val title = getString(need.title)
        val has = Needs.has(this, need)
        val row = row(list, title, has, now)
        fun set(id: Int, label: Int, action: () -> Unit) = row.findViewById<Button>(id).apply {
            show(true)
            setText(label)
            contentDescription = "${getString(label)}: $title"
            setOnClickListener { action() }
        }
        if (!now) {
            if (!has) set(R.id.small, need.button) { ask(need) }
            return
        }
        val why = row.findViewById<TextView>(R.id.why)
        if (refused != need) {
            why.setText(need.why)
            set(R.id.main, need.button) { ask(need) }
            if (Needs.canSkip(this, need)) set(R.id.other, R.string.skip) { skip(need) }
            else row.findViewById<View>(R.id.other).show(false)
            return
        }
        // Android said no. Say what to do, and make the next tap the large button.
        why.setTextColor(getColor(R.color.ink))
        why.text = if (Build.VERSION.SDK_INT >= 33) getString(R.string.restricted, getString(need.button)) else getString(R.string.refused)
        val appInfo = { sawAppInfo = true; Needs.openAppInfo(this) }
        set(if (sawAppInfo) R.id.main else R.id.other, need.button) { ask(need) }
        set(if (sawAppInfo) R.id.other else R.id.main, R.string.app_info) { appInfo() }
    }

    private fun testRow(list: ViewGroup, now: Boolean) {
        val row = row(list, getString(R.string.setup_test), now = now)
        if (!now) return
        row.findViewById<TextView>(R.id.why).text = if (test == Test.NONE) getString(R.string.setup_test_why) else testText
        val finish = {
            test = Test.NONE
            store.setUp = true
        }
        val main = row.findViewById<Button>(R.id.main)
        val other = row.findViewById<Button>(R.id.other)
        main.isEnabled = test != Test.SENDING
        other.show(test != Test.ARRIVED)
        other.setText(R.string.skip)
        other.setOnClickListener { finish() }
        if (test == Test.ARRIVED) {
            main.setText(R.string.done)
            main.setOnClickListener { finish() }
        } else {
            main.setText(R.string.test)
            main.setOnClickListener { sendTest() }
        }
    }

    private fun drawDaily(link: Link) {
        val on = ForwardService.isOn(this)
        when {
            store.paused -> title(R.string.status_paused, R.color.held)
            on -> title(R.string.status_on, R.color.signal)
            else -> title(R.string.status_off, R.color.held)
        }
        findViewById<RouteView>(R.id.route)
            .show(listOf(RouteView.Stop.END, RouteView.Stop.FILTER, RouteView.Stop.END), if (on) 2 else 0)
        findViewById<TextView>(R.id.host).text = link.host
        // While all is well there is nothing to do, so no button is loud. While it is paused, Resume is.
        findViewById<Button>(R.id.pause).apply {
            setText(if (store.paused) R.string.resume else R.string.pause)
            setBackgroundResource(if (store.paused) R.drawable.button_main else R.drawable.button_plain)
            setTextColor(getColor(if (store.paused) R.color.on_signal else R.color.ink))
        }
        findViewById<Button>(R.id.test).isEnabled = test != Test.SENDING
        findViewById<TextView>(R.id.testResult).apply {
            show(test != Test.NONE)
            text = testText
            setTextColor(getColor(if (test == Test.FAILED) R.color.failed else R.color.ink))
        }

        val (skipped, missing) = Needs.all(this).filterNot { Needs.has(this, it) }.partition { it.name in store.skipped }
        drawNeeds(R.id.needs, R.id.needsList, missing, missing.firstOrNull())
        drawNeeds(R.id.skipped, R.id.skippedList, skipped, null)
        // Not every Android 15 or later hides codes, so this help shows only after it happened.
        val hidden = store.history.any { it.result == Result.HIDDEN } && !Needs.canSeeHiddenCodes(this)
        findViewById<View>(R.id.hidden).show(hidden)

        val apps = store.wholeApps.size
        findViewById<TextView>(R.id.wholeText).text = when {
            !store.serverKeepsAll -> getString(R.string.whole_server_codes_only)
            apps == 0 -> getString(R.string.whole_none)
            else -> resources.getQuantityString(R.plurals.whole_some, apps, apps)
        }
        findViewById<View>(R.id.chooseApps).show(store.serverKeepsAll)
        drawHistory()
    }

    private fun drawNeeds(section: Int, list: Int, needs: List<Need>, now: Need?) {
        findViewById<View>(section).show(needs.isNotEmpty())
        val rows = findViewById<ViewGroup>(list)
        rows.removeAllViews()
        for (need in needs) needRow(rows, need, need == now)
    }

    private fun drawHistory() {
        val list = findViewById<ViewGroup>(R.id.history)
        list.removeAllViews()
        val entries = store.history
        val shown = if (wholeHistory) entries else entries.take(5)
        findViewById<TextView>(R.id.historyNote).setText(if (entries.isEmpty()) R.string.history_empty else R.string.history_note)
        findViewById<Button>(R.id.historyAll).apply {
            show(shown.size < entries.size)
            text = getString(R.string.history_all, entries.size)
        }
        for (entry in shown) {
            val row = LayoutInflater.from(this).inflate(R.layout.history_row, list, false)
            // The time for today, the date for older ones.
            row.findViewById<TextView>(R.id.time).text = DateUtils.formatSameDayTime(
                entry.time, System.currentTimeMillis(), DateFormat.SHORT, DateFormat.SHORT,
            )
            row.findViewById<TextView>(R.id.app).text = entry.app
            row.findViewById<TextView>(R.id.result).apply {
                setText(entry.result.label)
                setTextColor(getColor(entry.result.color))
            }
            list.addView(row)
        }
    }

    /** A pasted link gets the same question as an opened one. */
    private fun openPasted() {
        val text = findViewById<EditText>(R.id.paste).text.toString()
        startActivity(Intent(this, PairActivity::class.java).setData(Uri.parse(text.trim())))
    }

    private fun sendTest() {
        val link = store.link ?: return
        showTest(Test.SENDING, getString(R.string.test_sending))
        val code = Random.nextInt(100_000, 1_000_000)
        val message = Server.Message(getString(R.string.app_name), packageName, "Test", "", "$code is your pingthrough test code")
        thread {
            val (state, text) = try {
                val answer = Server.send(link, message)
                when {
                    answer.status == 403 -> Test.FAILED to getString(R.string.link_removed, link.host)
                    Forwarder.resultOf(answer) == Result.KEPT -> Test.ARRIVED to getString(R.string.test_kept, link.host, code)
                    else -> Test.FAILED to getString(R.string.test_other, link.host, answer.status)
                }
            } catch (e: IOException) {
                Test.FAILED to getString(R.string.unreachable, link.host)
            }
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= 30) {
                    window.decorView.performHapticFeedback(
                        if (state == Test.ARRIVED) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT,
                    )
                }
                showTest(state, text)
            }
        }
    }

    private fun showTest(state: Test, text: String) {
        test = state
        testText = text
        draw()
    }

    private fun askServerWhatItKeeps() {
        val link = store.link ?: return
        thread {
            val answer = try { Server.check(link) } catch (e: IOException) { return@thread }
            val all = answer.body.optString("keep") == "all"
            if (answer.status == 200 && store.link?.url == link.url && all != store.serverKeepsAll) store.serverKeepsAll = all
        }
    }

    private fun askUnpair() {
        val host = store.link?.host ?: return
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.unpair_title, host))
            .setMessage(R.string.unpair_text)
            .setPositiveButton(R.string.unpair) { _, _ ->
                test = Test.NONE
                store.unpair()
                ForwardService.sync(this)
                draw()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
            .getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(getColor(R.color.failed))
    }
}
