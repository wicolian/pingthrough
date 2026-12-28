package io.github.wicolian.pingthrough

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** What a button says and does. */
class Act(val label: String, val enabled: Boolean = true, val run: () -> Unit)

class Note(val icon: Drawable?, val title: String, val text: String, val time: String)

/** Who says this, above the sentence. */
class Who(val icon: Drawable?, val name: String, val time: String)

/** One screen: a picture, one sentence that says what is true, and one main button. The rest is there when it is needed. */
class Page(
    val picture: Picture,
    val title: String,
    val text: CharSequence? = null,
    /** 38 on the way in, 34 above a list, 30 below a huge number. */
    val titleSize: Float = 38f,
    val hint: String? = null,
    val huge: String? = null,
    val hugeSize: Int = 94,
    val note: Note? = null,
    val who: Who? = null,
    val shots: Boolean = false,
    val command: String? = null,
    val paste: Boolean = false,
    val problem: String? = null,
    val main: Act? = null,
    val left: Act? = null,
    val right: Act? = null,
    /** The right one is the main one, as in "No" and "Yes". */
    val rightFirst: Boolean = false,
    /** As many buttons as there are, below each other. With [equal] none of them stands out. */
    val choices: List<Act> = emptyList(),
    val equal: Boolean = false,
    val other: Act? = null,
    val extra: Act? = null,
    /** Step and number of steps, and what the phone is connected to. */
    val step: Pair<Int, Int>? = null,
    val connected: String? = null,
    val back: (() -> Unit)? = null,
    val settings: (() -> Unit)? = null,
    /** Fills the white sheet at the bottom. */
    val sheet: ((ViewGroup) -> Unit)? = null,
    /** The sheet takes the room, not the picture. */
    val tallSheet: Boolean = false,
    /** The page itself fills the screen, and the sheet only looks in from below. */
    val lowSheet: Boolean = false,
)

fun View.show(visible: Boolean) {
    visibility = if (visible) View.VISIBLE else View.GONE
}

/** Draws behind the status bar and the navigation bar on every Android, and tells how much room both take. */
fun Activity.setEdgeToEdge(layout: Int, onInsets: (left: Int, top: Int, right: Int, bottom: Int, keyboard: Int) -> Unit) {
    setContentView(layout)
    if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    if (Build.VERSION.SDK_INT >= 30) {
        window.setDecorFitsSystemWindows(false)
    } else {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }
    findViewById<View>(R.id.screen).setOnApplyWindowInsetsListener { _, insets ->
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
            onInsets(bars.left, bars.top, bars.right, bars.bottom, maxOf(0, keyboard - bars.bottom))
        } else {
            @Suppress("DEPRECATION")
            insets.run { onInsets(systemWindowInsetLeft, systemWindowInsetTop, systemWindowInsetRight, systemWindowInsetBottom, 0) }
        }
        insets
    }
}

/** The screen that every [Page] is shown on. */
fun Activity.setPage() {
    // What scrolls up must not run into the clock.
    val shade = View(this)
    shade.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    fillPage(shade)
    addContentView(shade, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
    val screen = findViewById<View>(R.id.screen)
    screen.setOnScrollChangeListener { _, _, y, _, _ ->
        shade.setBackgroundColor(findViewById<Stage>(R.id.stage).sky)
        shade.alpha = (y / (24f * resources.displayMetrics.density)).coerceIn(0f, 1f)
    }
    shade.alpha = 0f
}

private fun Activity.fillPage(shade: View) = setEdgeToEdge(R.layout.page) { left, top, right, bottom, keyboard ->
    shade.layoutParams?.let {
        it.height = top
        shade.requestLayout()
    }
    fun margin(id: Int, change: (ViewGroup.MarginLayoutParams) -> Unit) = findViewById<View>(id).run {
        change(layoutParams as ViewGroup.MarginLayoutParams)
        requestLayout()
    }
    margin(R.id.top) { it.topMargin = top }
    findViewById<View>(R.id.stage).run { setPadding(left, 0, right, 0) }
    val sheet = findViewById<View>(R.id.sheet)
    sheet.setPadding(sheet.paddingLeft, sheet.paddingTop, sheet.paddingRight, bottom + dp(14))
    if (sheet.visibility != View.VISIBLE) findViewById<View>(R.id.body).run { setPadding(paddingLeft, 0, paddingRight, bottom + dp(18)) }
    findViewById<View>(R.id.screen).setPadding(0, 0, 0, keyboard)
}

fun Context.dp(value: Int) = (value * resources.displayMetrics.density).toInt()

/** Two buttons side by side stop fitting when the text is large. */
private val Context.largeText get() = resources.configuration.fontScale > 1.25f

fun Activity.show(page: Page) {
    fun text(id: Int, value: CharSequence?) = findViewById<TextView>(id).run {
        show(value != null)
        if (value != null && text.toString() != value.toString()) text = value // a screen reader reads out every change
    }
    val paused = page.picture == Picture.PAUSED
    val alarm = page.picture == Picture.ALARM
    val ink = getColor(if (alarm) R.color.alarm_ink else R.color.ink)
    val dim = getColor(if (alarm) R.color.alarm_dim else R.color.dim)
    for (id in listOf(R.id.title, R.id.whoName, R.id.other, R.id.extra)) findViewById<TextView>(id).setTextColor(ink)
    for (id in listOf(R.id.text, R.id.whoTime)) findViewById<TextView>(id).setTextColor(dim)
    darkBarIcons(alarm || resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES)
    fun button(id: Int, act: Act?) = findViewById<TextView>(id).run {
        show(act != null)
        if (act == null) return@run
        text(id, act.label)
        isEnabled = act.enabled
        setOnClickListener { act.run() }
        if (id == R.id.main) {
            setBackgroundResource(
                when { alarm -> R.drawable.button_alarm; paused && act.enabled -> R.drawable.button_yellow; else -> R.drawable.button_main },
            )
            setTextColor(
                getColor(when { alarm -> R.color.alarm_on_button; paused && act.enabled -> R.color.on_yellow; else -> R.color.on_button }),
            )
        }
        if (id == R.id.left || id == R.id.right) stand(this, out = (id == R.id.right) == page.rightFirst)
    }
    text(R.id.title, page.title)
    findViewById<TextView>(R.id.title).run {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, page.titleSize)
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }
    if (title != page.title) title = page.title
    text(R.id.text, page.text)
    text(R.id.hint, page.hint)
    text(R.id.problem, page.problem)

    findViewById<TextView>(R.id.huge).run {
        // The font has much air above and below. The box needs it to draw, the page does not.
        val height = dp(page.hugeSize * 130 / 100)
        if (layoutParams.height != height) {
            (layoutParams as ViewGroup.MarginLayoutParams).run {
                this.height = height
                topMargin = -dp(page.hugeSize * 18 / 100)
                bottomMargin = dp(if (page.hugeSize > 100) -10 else 5)
            }
            setAutoSizeTextTypeUniformWithConfiguration(32, page.hugeSize, 1, TypedValue.COMPLEX_UNIT_DIP)
        }
    }
    text(R.id.huge, page.huge)

    findViewById<View>(R.id.note).show(page.note != null)
    page.note?.let {
        findViewById<ImageView>(R.id.noteIcon).setImageDrawable(it.icon)
        text(R.id.noteTitle, it.title)
        text(R.id.noteText, it.text)
        text(R.id.noteTime, it.time)
    }
    val short = resources.configuration.screenHeightDp < 700
    findViewById<View>(R.id.shots).run {
        show(page.shots)
        layoutParams.width = minOf(dp(326), resources.displayMetrics.widthPixels - 2 * resources.getDimensionPixelSize(R.dimen.side))
    }
    findViewById<View>(R.id.who).show(page.who != null)
    page.who?.let {
        findViewById<ImageView>(R.id.whoIcon).setImageDrawable(it.icon)
        text(R.id.whoName, it.name)
        text(R.id.whoTime, it.time)
    }
    findViewById<View>(R.id.command).show(page.command != null)
    page.command?.let { command ->
        text(R.id.commandText, command)
        findViewById<View>(R.id.commandCopy).setOnClickListener { copy(command) }
    }
    findViewById<EditText>(R.id.paste).show(page.paste)

    findViewById<LinearLayout>(R.id.choices).run {
        show(page.choices.isNotEmpty())
        // The same buttons stay, so that a finger or a screen reader does not lose one when only the time changed.
        while (childCount > page.choices.size) removeViewAt(childCount - 1)
        while (childCount < page.choices.size) layoutInflater.inflate(R.layout.choice, this)
        page.choices.forEachIndexed { i, act ->
            val view = getChildAt(i) as TextView
            if (view.text.toString() != act.label) view.text = act.label
            view.isEnabled = act.enabled
            view.setOnClickListener { act.run() }
            stand(view, out = i == 0 && !page.equal)
        }
    }
    button(R.id.main, page.main)
    button(R.id.left, page.left)
    button(R.id.right, page.right)
    button(R.id.other, page.other)
    button(R.id.extra, page.extra)
    pair(R.id.two, page.left != null || page.right != null)
    pair(R.id.quiet, page.other != null || page.extra != null)

    findViewById<View>(R.id.progress).show(page.step != null)
    page.step?.let { (step, steps) -> findViewById<StepsView>(R.id.steps).show(step, steps) }
    text(R.id.connected, page.connected)
    findViewById<View>(R.id.back).run {
        show(page.back != null)
        setOnClickListener { page.back?.invoke() }
    }
    findViewById<View>(R.id.gear).run {
        show(page.settings != null)
        setOnClickListener { page.settings?.invoke() }
    }

    val sheet = findViewById<LinearLayout>(R.id.sheet)
    sheet.show(page.sheet != null)
    sheet.removeAllViews()
    page.sheet?.invoke(sheet)
    // With a sheet below, the body has no navigation bar to keep clear of.
    findViewById<View>(R.id.body).run {
        val bottom = if (page.sheet != null) 0 else maxOf(sheet.paddingBottom + dp(4), dp(18))
        if (paddingBottom != bottom) setPadding(paddingLeft, paddingTop, paddingRight, bottom)
    }
    findViewById<View>(R.id.room).run {
        (layoutParams as LinearLayout.LayoutParams).run {
            weight = if (page.tallSheet) 0f else 1f
            height = if (page.tallSheet) dp(if (short) 80 else 130) else 0
        }
        minimumHeight = dp(
            when {
                short -> if (page.choices.size > 2) 80 else if (page.shots) 110 else 150
                page.lowSheet -> if (page.huge != null) 310 else 290
                page.note != null || page.shots -> 190
                else -> 150
            },
        )
    }
    (sheet.layoutParams as LinearLayout.LayoutParams).weight = if (page.tallSheet) 1f else 0f
    sheet.minimumHeight = dp(if (page.tallSheet) 0 else 190)
    findViewById<Stage>(R.id.stage).run {
        show(page.picture)
        requestLayout()
        invalidate()
    }
}

/** The main button of the page, or one that stays behind it. */
private fun Activity.stand(button: TextView, out: Boolean) {
    button.setBackgroundResource(if (out) R.drawable.button_main else R.drawable.button_glass)
    button.filterTouchesWhenObscured = true // another app could lie over the question
    button.setTextColor(getColor(if (out) R.color.on_button else R.color.ink))
}

/** The red page is bright by night too, so the clock on it has to be dark. */
private fun Activity.darkBarIcons(dark: Boolean) {
    if (Build.VERSION.SDK_INT >= 30) {
        val both = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (dark) both else 0, both)
    } else {
        @Suppress("DEPRECATION")
        val both = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        @Suppress("DEPRECATION")
        window.decorView.run { systemUiVisibility = if (dark) systemUiVisibility or both else systemUiVisibility and both.inv() }
    }
}

/** Puts the two buttons below each other when the text is large. */
private fun Activity.pair(id: Int, visible: Boolean) = findViewById<LinearLayout>(id).run {
    show(visible)
    val stack = context.largeText
    orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
    for (i in 0 until childCount) getChildAt(i).takeIf { it is TextView }?.let {
        val size = it.layoutParams as LinearLayout.LayoutParams
        size.width = if (stack) ViewGroup.LayoutParams.MATCH_PARENT else 0
        size.weight = if (stack) 0f else 1f
    }
}

fun Activity.copy(text: String) =
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("pingthrough", text))

/** One line of a sheet: an icon, a name, what is true about it, and a time or a small button. */
fun Activity.row(
    list: ViewGroup, icon: Drawable?, title: String, text: String,
    time: String? = null, button: Act? = null, state: String? = null, loud: Boolean = false, say: String? = null,
): View {
    val row = LayoutInflater.from(this).inflate(R.layout.row, list, false)
    row.findViewById<ImageView>(R.id.icon).run { show(icon != null); setImageDrawable(icon) }
    row.findViewById<TextView>(R.id.rowTitle).text = title
    row.findViewById<TextView>(R.id.rowText).run { show(text.isNotEmpty()); this.text = text }
    row.findViewById<TextView>(R.id.rowTime).run { show(time != null || state != null); this.text = time ?: state }
    row.findViewById<TextView>(R.id.rowButton).run {
        show(button != null)
        if (button == null) return@run
        this.text = button.label
        if (loud) {
            val (side, high) = paddingLeft to paddingTop // a new background brings its own padding
            setBackgroundResource(R.drawable.pill_yellow)
            setPadding(side, high, side, high)
            setTextColor(getColor(R.color.on_yellow))
        }
        contentDescription = if (button.label.length < 8) "${button.label}: $title" else null
        setOnClickListener { button.run() }
    }
    if (say != null) row.contentDescription = say
    if (button == null) row.isFocusable = true // read out as one thing
    // Large text needs the width, so the button goes below.
    if (largeText && button != null) {
        val box = row.findViewById<View>(R.id.rowText).parent as LinearLayout
        val small = row.findViewById<View>(R.id.rowButton)
        (row as ViewGroup).removeView(small)
        box.addView(small)
        (small.layoutParams as LinearLayout.LayoutParams).marginStart = 0
    }
    list.addView(row)
    return row
}

/** A few words in the sheet, above or below the rows. */
fun Activity.words(list: ViewGroup, text: String, section: Boolean = false) {
    val view = TextView(this, null, 0, if (section) R.style.Section else R.style.RowText)
    view.text = text
    view.setPadding(0, dp(if (section) 20 else 10), 0, dp(if (section) 2 else 10))
    if (section && Build.VERSION.SDK_INT >= 28) view.isAccessibilityHeading = true
    list.addView(view)
}

/** A plain symbol on a soft tile, for what is not an app. */
fun Context.symbol(id: Int): Drawable {
    val icon = getDrawable(id)!!.mutate()
    icon.setTint(getColor(R.color.ink))
    return LayerDrawable(arrayOf(getDrawable(R.drawable.tile), InsetDrawable(icon, dp(9))))
}

/** The icon of an installed app as it is, with the corners of our list. Null if the app is not there. */
fun Context.appIcon(id: String): Drawable? {
    val icon = runCatching { packageManager.getApplicationIcon(id) }.getOrNull() ?: return null
    return rounded(icon)
}

/** A logo from the app's own files, for an example. Never redrawn or recoloured, see design/logos. */
fun Context.logo(id: Int): Drawable = rounded(getDrawable(id)!!)

private fun Context.rounded(icon: Drawable): Drawable {
    val size = dp(42)
    val whole = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(whole)
    if (icon is AdaptiveIconDrawable) {
        // Its two layers are larger than what shows: 108 of 72.
        val more = size / 4
        for (layer in listOfNotNull(icon.background, icon.foreground)) {
            layer.setBounds(-more, -more, size + more, size + more)
            layer.draw(canvas)
        }
    } else {
        icon.setBounds(0, 0, size, size)
        icon.draw(canvas)
    }
    val cut = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(whole, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    val round = dp(12).toFloat()
    Canvas(cut).run {
        drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), round, round, paint)
        // A hair line, so that a white icon has an edge on a white sheet.
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = resources.displayMetrics.density; color = 0x140B1A2B }
        drawRoundRect(.5f, .5f, size - .5f, size - .5f, round, round, line)
    }
    return BitmapDrawable(resources, cut)
}
