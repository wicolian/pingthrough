package io.github.wicolian.pingthrough

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import kotlin.concurrent.thread

/** Pick apps whose whole notifications are sent. Money and identity apps cannot be picked. */
class AppsActivity : Activity() {
    private class App(val id: String, val name: String, val private: Boolean)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lateinit var head: View
        setEdgeToEdge(R.layout.apps) { left, top, right, bottom, _ ->
            findViewById<View>(R.id.screen).setPadding(left, 0, right, 0)
            findViewById<View>(R.id.bottom).run { setPadding(paddingLeft, paddingTop, paddingRight, bottom + dp(14)) }
            head.setPadding(0, top, 0, 0)
        }
        val list = findViewById<ListView>(R.id.list)
        head = layoutInflater.inflate(R.layout.apps_head, list, false)
        head.findViewById<View>(R.id.back).setOnClickListener { finish() }
        if (Build.VERSION.SDK_INT >= 28) head.findViewById<View>(R.id.appsTitle).isAccessibilityHeading = true
        (head as Stage).show(Picture.PEEK)
        list.addHeaderView(head, null, false)
        findViewById<View>(R.id.done).setOnClickListener { finish() }
        list.adapter = Adapter(emptyList())
        thread {
            val launchers = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            val apps = launchers.map { it.activityInfo.packageName }.distinct().filter { it != packageName }.map { id ->
                val name = appName(this, id) ?: id
                App(id, name, Filter.isPrivate(name, id))
            }.sortedBy { it.name.lowercase() }
            runOnUiThread { list.adapter = Adapter(apps) }
        }
    }

    override fun onStop() {
        super.onStop()
        ForwardService.sync(this) // its notification says how many apps
    }

    private inner class Adapter(private val apps: List<App>) : BaseAdapter() {
        private val store = Store(this@AppsActivity)
        private val icons = HashMap<String, Drawable?>()
        override fun getCount() = apps.size
        override fun getItem(position: Int) = apps[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val row = old ?: layoutInflater.inflate(R.layout.app_row, parent, false)
            val app = apps[position]
            row.findViewById<TextView>(R.id.name).text = app.name
            row.findViewById<View>(R.id.stays).show(app.private)
            row.findViewById<ImageView>(R.id.icon).setImageDrawable(icons.getOrPut(app.id) { appIcon(app.id) })
            val box = row.findViewById<CheckBox>(R.id.box)
            fun tell(on: Boolean) {
                box.isChecked = on
                if (Build.VERSION.SDK_INT >= 30 && !app.private) row.stateDescription = getString(if (on) R.string.on else R.string.off)
            }
            box.visibility = if (app.private) View.INVISIBLE else View.VISIBLE
            tell(!app.private && app.id in store.wholeApps)
            row.isEnabled = !app.private
            row.setOnClickListener {
                if (app.private) return@setOnClickListener
                store.wholeApps = if (app.id in store.wholeApps) store.wholeApps - app.id else store.wholeApps + app.id
                tell(app.id in store.wholeApps)
            }
            return row
        }
    }
}
