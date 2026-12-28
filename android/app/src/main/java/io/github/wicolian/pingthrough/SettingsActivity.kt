package io.github.wicolian.pingthrough

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.TextView

/** Everything rare: what is sent, what Android allows, and the server. */
class SettingsActivity : Activity() {
    private lateinit var store: Store

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        setPage()
    }

    override fun onResume() {
        super.onResume()
        ForwardService.sync(this)
        draw()
    }

    private fun draw() {
        val link = store.link ?: return finish()
        show(
            Page(
                picture = Picture.PEEK,
                title = getString(R.string.settings_title, link.name),
                titleSize = 34f,
                back = ::finish,
                sheet = { drawSheet(it, link) },
                tallSheet = true,
            ),
        )
    }

    private fun drawSheet(list: ViewGroup, link: Link) {
        row(list, symbol(R.drawable.ic_code), getString(R.string.sent_codes), getString(R.string.sent_codes_text), state = getString(R.string.on))
        row(
            list, logo(R.drawable.logo_google_authenticator), getString(R.string.accounts_row), getString(R.string.accounts_row_text),
            button = Act(getString(R.string.add)) { startActivity(Intent(this, ImportActivity::class.java)) }, loud = true,
        )
        val apps = store.wholeApps.size
        val all = store.serverKeepsAll
        row(
            list, symbol(R.drawable.ic_bell), getString(R.string.whole_title),
            when {
                !all -> getString(R.string.whole_server_codes_only)
                apps == 0 -> getString(R.string.whole_none)
                else -> resources.getQuantityString(R.plurals.whole_some, apps, apps)
            },
            state = if (all) null else getString(R.string.off),
            button = if (all) Act(getString(R.string.choose_apps)) { startActivity(Intent(this, AppsActivity::class.java)) } else null,
        )
        if (Hub.hasFeed) row(
            list, symbol(R.drawable.ic_moon), getString(R.string.ring_row), getString(R.string.ring_row_text),
            button = Act(getString(R.string.choose)) { startActivity(Intent(this, TopicsActivity::class.java)) },
        )
        row(list, symbol(R.drawable.ic_lock), getString(R.string.stays_title), getString(R.string.stays_text), state = getString(R.string.always))

        words(list, getString(R.string.allowed_section), section = true)
        for (need in Needs.all(this)) {
            val has = Needs.has(this, need)
            row(
                list, symbol(need.icon), getString(need.label),
                when { has -> ""; need.name in store.skipped -> getString(R.string.skipped); else -> getString(R.string.missing) },
                state = if (has) getString(R.string.allowed) else null,
                button = if (has) null else Act(getString(R.string.allow)) { ask(need) },
            )
        }

        words(list, getString(R.string.server_section), section = true)
        row(list, symbol(R.drawable.ic_server), link.name, if (link.host == link.name) "" else link.host, button = Act(getString(R.string.unpair)) { askUnpair(link) })
            .findViewById<TextView>(R.id.rowButton).run {
                setTextColor(getColor(R.color.failed))
                contentDescription = null
            }
        row(
            list, null, getString(R.string.about, BuildConfig.VERSION_NAME), "",
            button = Act(getString(R.string.licences)) { startActivity(Intent(this, LicencesActivity::class.java)) },
        )
    }

    /** The main screen says what it is for, and what to do when Android refuses. */
    private fun ask(need: Need) = startActivity(MainActivity.intent(this, need))

    private fun askUnpair(link: Link) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.unpair_title, link.name))
            .setMessage(R.string.unpair_text)
            .setPositiveButton(R.string.unpair) { _, _ ->
                store.unpair()
                Hub.forget(this)
                ForwardService.sync(this)
                finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
            .getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(getColor(R.color.failed))
    }
}

/** What to do when Android 15 or later replaced a code by its own words. */
class HiddenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setPage()
        show(
            Page(
                picture = Picture.PEEK,
                title = getString(R.string.hidden_title),
                titleSize = 34f,
                text = getString(R.string.hidden_text),
                back = ::finish,
                sheet = ::drawSheet,
                tallSheet = true,
            ),
        )
    }

    private fun drawSheet(list: ViewGroup) {
        way(list, R.string.hidden_adb_title, R.string.hidden_adb, getString(R.string.hidden_command), R.string.copy_command) {
            copy(getString(R.string.hidden_command))
        }
        way(list, R.string.hidden_enhanced_title, R.string.hidden_enhanced, null, R.string.open_enhanced) {
            try {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_ASSISTANT_SETTINGS))
            } catch (e: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }

    private fun way(list: ViewGroup, title: Int, text: Int, command: String?, button: Int, run: () -> Unit) {
        val way = layoutInflater.inflate(R.layout.way, list, false)
        way.findViewById<TextView>(R.id.wayTitle).setText(title)
        way.findViewById<TextView>(R.id.wayText).setText(text)
        way.findViewById<TextView>(R.id.wayCommand).run { show(command != null); this.text = command }
        way.findViewById<TextView>(R.id.wayButton).run { setText(button); setOnClickListener { run() } }
        list.addView(way)
    }
}

/** The typeface and the QR reader are the work of others. */
class LicencesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setPage()
        show(
            Page(
                picture = Picture.PEEK,
                title = getString(R.string.licences),
                titleSize = 34f,
                back = ::finish,
                sheet = { list -> words(list, resources.openRawResource(R.raw.licences).bufferedReader().use { it.readText() }) },
                tallSheet = true,
            ),
        )
    }
}
