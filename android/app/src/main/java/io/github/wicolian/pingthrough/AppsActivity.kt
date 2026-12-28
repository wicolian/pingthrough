package io.github.wicolian.pingthrough

import android.app.Activity
import android.content.Intent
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
        setScreen(R.layout.apps)
        findViewById<View>(R.id.done).setOnClickListener { finish() }
        thread {
            val launchers = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            val apps = launchers.map { it.activityInfo.packageName }.distinct().filter { it != packageName }.map { id ->
                val name = appName(this, id) ?: id
                App(id, name, Filter.isPrivate(name, id))
            }.sortedBy { it.name.lowercase() }
            runOnUiThread { findViewById<ListView>(R.id.list).adapter = Adapter(apps) }
        }
    }

    override fun onStop() {
        super.onStop()
        ForwardService.sync(this) // its notification says how many apps
    }

    private inner class Adapter(private val apps: List<App>) : BaseAdapter() {
        private val store = Store(this@AppsActivity)
        override fun getCount() = apps.size
        override fun getItem(position: Int) = apps[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val row = old ?: layoutInflater.inflate(R.layout.app_row, parent, false)
            val app = apps[position]
            row.findViewById<TextView>(R.id.name).text = app.name
            row.findViewById<View>(R.id.stays).show(app.private)
            row.findViewById<ImageView>(R.id.icon).setImageDrawable(runCatching { packageManager.getApplicationIcon(app.id) }.getOrNull())
            val box = row.findViewById<CheckBox>(R.id.box)
            box.isChecked = !app.private && app.id in store.wholeApps
            box.isEnabled = !app.private
            row.isEnabled = !app.private
            row.setOnClickListener {
                if (app.private) return@setOnClickListener
                store.wholeApps = if (app.id in store.wholeApps) store.wholeApps - app.id else store.wholeApps + app.id
                box.isChecked = app.id in store.wholeApps
            }
            return row
        }
    }
}
