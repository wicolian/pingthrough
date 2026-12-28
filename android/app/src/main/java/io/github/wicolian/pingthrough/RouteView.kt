package io.github.wicolian.pingthrough

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The way from this phone to the server, as a line. Each child is one stop.
 * During the setup every finished step makes the line longer. After it, the line is whole while messages go
 * through, and broken while they do not.
 */
class RouteView(context: Context, attributes: AttributeSet?) : LinearLayout(context, attributes) {
    enum class Stop { END, FILTER, DONE, NOW, LATER }

    private val unit = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2 * unit
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val broken = DashPathEffect(floatArrayOf(2 * unit, 6 * unit), 0f)
    private val tick = Path()
    private val box = Rect()

    private var stops = emptyList<Stop>()
    private var target = -1
    private var reached = 0f
    private var animator: ValueAnimator? = null

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
    }

    /** The line is whole as far as stop number [reach]. */
    fun show(stops: List<Stop>, reach: Int) {
        this.stops = stops
        invalidate()
        if (reach == target) return
        val first = target < 0
        target = reach
        animator?.cancel()
        if (first) {
            reached = reach.toFloat()
            return
        }
        // Takes no time when the person turned animations off.
        animator = ValueAnimator.ofFloat(reached, reach.toFloat()).apply {
            duration = 500
            interpolator = DecelerateInterpolator(2f)
            addUpdateListener { reached = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - 10 * unit else 10 * unit
        val heights = (0 until childCount).mapNotNull { firstLine(getChildAt(it)) }
        val on = context.getColor(R.color.signal)
        val off = context.getColor(R.color.quiet)
        val paper = context.getColor(R.color.paper)

        for (i in 0 until heights.lastIndex) {
            val (from, to) = heights[i] to heights[i + 1]
            val middle = from + (to - from) * (reached - i).coerceIn(0f, 1f)
            stroke.color = off
            stroke.pathEffect = broken
            if (middle < to) canvas.drawLine(x, middle, x, to, stroke)
            stroke.color = on
            stroke.pathEffect = null
            if (middle > from) canvas.drawLine(x, from, x, middle, stroke)
        }
        heights.zip(stops).forEachIndexed { i, (y, stop) ->
            val color = if (stop == Stop.NOW || stop == Stop.DONE || (reached > 0 && i <= reached)) on else off
            val size = when (stop) { Stop.DONE, Stop.NOW -> 9 * unit; Stop.LATER -> 5 * unit; else -> 6 * unit }
            val solid = stop == Stop.DONE || stop == Stop.END
            stroke.color = if (stop == Stop.LATER) off else color
            // A ring of paper keeps the line off the stop.
            fill.color = paper
            canvas.drawCircle(x, y, size + 3 * unit, fill)
            if (solid) fill.color = color
            canvas.drawCircle(x, y, size, fill)
            if (!solid) canvas.drawCircle(x, y, size - unit, stroke)
            if (stop == Stop.NOW) {
                fill.color = color
                canvas.drawCircle(x, y, 3.5f * unit, fill)
            }
            if (stop == Stop.DONE) {
                stroke.color = paper
                tick.rewind()
                tick.moveTo(x - 4 * unit, y)
                tick.lineTo(x - unit, y + 3 * unit)
                tick.lineTo(x + 4 * unit, y - 3 * unit)
                canvas.drawPath(tick, stroke)
            }
        }
    }

    /** The middle of the first line of text, so that a stop stays next to its words at every text size. */
    private fun firstLine(child: View): Float? {
        val text = firstText(child) ?: return null
        val layout = text.layout ?: return null
        text.getDrawingRect(box)
        offsetDescendantRectToMyCoords(text, box)
        return box.top + text.totalPaddingTop + (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f
    }

    private fun firstText(view: View): TextView? = when (view) {
        is TextView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { firstText(view.getChildAt(it)) }
        else -> null
    }
}
