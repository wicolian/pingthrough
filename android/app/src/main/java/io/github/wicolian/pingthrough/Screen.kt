package io.github.wicolian.pingthrough

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowInsets

/** Android 15 and later draw the app behind the status bar and the navigation bar. Keep the content clear of both. */
fun Activity.setScreen(layout: Int) {
    setContentView(layout)
    if (Build.VERSION.SDK_INT < 30) return
    findViewById<View>(R.id.screen).setOnApplyWindowInsetsListener { view, insets ->
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        insets
    }
}

fun View.show(visible: Boolean) {
    visibility = if (visible) View.VISIBLE else View.GONE
}
