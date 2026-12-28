package io.github.wicolian.pingthrough

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Asks before it connects. Any web page can open this screen, so it sends nothing and saves nothing
 * until the person taps the button.
 */
class PairActivity : Activity() {
    private var connecting = false
    private var problem: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setPage()
        // Another app cannot cover this button and steal the tap.
        findViewById<View>(R.id.main).filterTouchesWhenObscured = true
        draw()
    }

    private fun draw() {
        val link = Link.parse(intent.dataString.orEmpty(), BuildConfig.DEBUG)
        if (link == null) return show(
            Page(
                picture = Picture.EMPTY,
                title = getString(R.string.pair_bad_title),
                text = getString(R.string.pair_bad_text),
                main = Act(getString(R.string.close)) { finish() },
            ),
        )
        val old = Store(this).link
        val label = when {
            connecting -> R.string.connecting
            old != null -> R.string.replace
            else -> R.string.connect
        }
        // The full host, because this is where a wrong server must be noticed.
        show(
            Page(
                picture = Picture.START,
                title = getString(if (old == null) R.string.pair_question else R.string.pair_replace_title),
                titleSize = 34f,
                text = if (old == null) getString(R.string.pair_text) else getString(R.string.pair_replace_text, old.host),
                hint = getString(R.string.pair_hint).takeIf { old == null },
                command = link.host,
                problem = problem,
                main = Act(getString(label), !connecting) { connect(link) },
                other = Act(getString(R.string.cancel)) { finish() },
            ),
        )
        findViewById<View>(R.id.commandCopy).show(false)
    }

    private fun connect(link: Link) {
        connecting = true
        problem = null
        draw()
        thread {
            var keepsAll = false
            val error = try {
                val answer = Server.check(link)
                keepsAll = answer.body.optString("keep") == "all"
                when {
                    answer.status == 200 && answer.body.optBoolean("ok") -> null
                    answer.status == 403 -> getString(R.string.link_removed, link.host)
                    else -> getString(R.string.pair_not_pingthrough, link.host, answer.status)
                }
            } catch (e: IOException) {
                getString(R.string.unreachable, link.host)
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread // the person tapped Cancel meanwhile
                connecting = false
                if (error != null) {
                    problem = error
                    return@runOnUiThread draw()
                }
                Hub.forget(this)
                Store(this).pair(link, keepsAll)
                ForwardService.sync(this)
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish()
            }
        }
    }
}
