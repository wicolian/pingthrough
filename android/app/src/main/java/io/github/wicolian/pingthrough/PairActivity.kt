package io.github.wicolian.pingthrough

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Asks before it connects. Any web page can open this screen, so it sends nothing and saves nothing
 * until the person taps the button.
 */
class PairActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setScreen(R.layout.pair)
        val title = findViewById<TextView>(R.id.title)
        val host = findViewById<TextView>(R.id.host)
        val body = findViewById<TextView>(R.id.body)
        val connect = findViewById<Button>(R.id.connect)
        val cancel = findViewById<Button>(R.id.cancel)
        cancel.setOnClickListener { finish() }

        val link = Link.parse(intent.dataString.orEmpty(), BuildConfig.DEBUG)
        if (link == null) {
            title.setText(R.string.pair_bad_title)
            body.setText(R.string.pair_bad_text)
            host.show(false)
            connect.show(false)
            cancel.setText(R.string.close)
            return
        }
        val old = Store(this).link
        host.text = link.host
        if (old != null) {
            title.setText(R.string.pair_replace_title)
            body.text = getString(R.string.pair_replace_text, old.host)
            connect.setText(R.string.replace)
        }
        // Another app cannot cover this button and steal the tap.
        connect.filterTouchesWhenObscured = true
        connect.setOnClickListener { connect(link, connect) }
    }

    private fun connect(link: Link, button: Button) {
        val problem = findViewById<TextView>(R.id.problem)
        val label = button.text
        button.isEnabled = false
        button.setText(R.string.connecting)
        problem.show(false)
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
                if (error != null) {
                    problem.text = error
                    problem.show(true)
                    button.isEnabled = true
                    button.text = label
                    return@runOnUiThread
                }
                Store(this).pair(link, keepsAll)
                ForwardService.sync(this)
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish()
            }
        }
    }
}
