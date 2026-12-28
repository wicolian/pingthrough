package io.github.wicolian.pingthrough

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/**
 * Where the capsule is in the tube. All sizes are for a picture that is 390 wide and 480 high, as in design/screens.css.
 * [lift] moves the picture up, [top] is where the capsule or the ring begins that has to be seen, [bottom] is where the words may begin.
 */
enum class Picture(val id: Int, val lift: Int, val top: Int, val bottom: Int = 365) {
    EMPTY(R.drawable.tube_empty, 0, 80),
    TOP(R.drawable.tube_top, 0, 80),
    LEFT(R.drawable.tube_on, 0, 180),
    LOW(R.drawable.move_17, 0, 200),
    START(R.drawable.move_02, 0, 180),
    OUT(R.drawable.tube_out, 0, 180, 400),
    ON(R.drawable.tube_on, 34, 175),
    PAUSED(R.drawable.tube_paused, 34, 80),
    MANY(R.drawable.tube_many, 0, 80),
    IN(R.drawable.tube_in, 0, 180, 380),
    GATE(R.drawable.tube_gate, 0, 112),
    ALARM(R.drawable.tube_alarm, 0, 80),
    PEEK(R.drawable.tube_peek, 150, 200),
}

/** The column of every screen, with the tube drawn behind it. The picture ends in plain sky under the words. */
class Stage(context: Context, attributes: AttributeSet?) : LinearLayout(context, attributes) {
    private var picture: Picture? = null
    private var now: Bitmap? = null
    private var before: Bitmap? = null
    private var liftBefore = 0
    private var blend = 1f
    private var fading: ValueAnimator? = null

    private var frames = arrayOfNulls<Bitmap>(0)
    private var moving: ValueAnimator? = null
    private var frame = -1f

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val fog = Paint()
    private var fogEnd = 0f
    private var fogSky = 0
    private val place = RectF()

    /** The plain colour the picture ends in. */
    var sky = context.getColor(R.color.sky)
        private set

    init {
        setWillNotDraw(false)
    }

    fun show(next: Picture) {
        if (next == picture) return
        val first = picture == null
        fading?.cancel()
        before = if (first) null else frames.getOrNull(frame.toInt()) ?: now
        liftBefore = picture?.lift ?: 0
        picture = next
        now = load(next.id)
        blend = 1f
        val skyBefore = sky
        val skyNext = context.getColor(
            when (next) { Picture.PAUSED -> R.color.sky_paused; Picture.ALARM -> R.color.alarm; else -> R.color.sky },
        )
        if (first || !ValueAnimator.areAnimatorsEnabled()) {
            before = null
            setSky(skyNext)
            invalidate()
            return
        }
        blend = 0f
        fading = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            interpolator = LinearInterpolator()
            addUpdateListener {
                blend = it.animatedValue as Float
                setSky(mix(skyBefore, skyNext, blend))
                invalidate() // the same sky again would not draw anything
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { before = null }
            })
            start()
        }
    }

    private fun setSky(color: Int) {
        sky = color
        setBackgroundColor(color)
    }

    /**
     * The capsule goes to the server, starting at frame [from] of 0 to 23, and then [then] runs.
     * With [next] the next capsule then comes to the resting place. Without animations nothing moves.
     */
    fun send(from: Int, next: Boolean = false, then: () -> Unit = {}) {
        if (!ValueAnimator.areAnimatorsEnabled() || !isAttachedToWindow || moving != null) return then()
        val ids = resources.obtainTypedArray(R.array.capsule)
        val files = IntArray(ids.length()) { ids.getResourceId(it, 0) }
        ids.recycle()
        thread {
            val loaded = arrayOfNulls<Bitmap>(files.size)
            for (i in files.indices) if (next || i >= from) loaded[i] = load(files[i])
            post {
                if (!isAttachedToWindow || moving != null) return@post then()
                frames = loaded
                move(from.toFloat(), files.size - 1f, 700, 0) {
                    then()
                    if (next) move(0f, REST, 650, 400) { still() } else still()
                }
            }
        }
    }

    private fun move(from: Float, to: Float, time: Long, wait: Long, end: () -> Unit) {
        moving = ValueAnimator.ofFloat(from, to).apply {
            duration = time
            startDelay = wait
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener { frame = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    moving = null
                    end()
                }
            })
            start()
        }
    }

    private fun still() {
        frames = arrayOfNulls(0)
        frame = -1f
        invalidate()
    }

    override fun onDetachedFromWindow() {
        moving?.cancel()
        fading?.cancel()
        super.onDetachedFromWindow()
    }

    private fun load(id: Int): Bitmap? =
        BitmapFactory.decodeResource(resources, id, BitmapFactory.Options().apply { inScaled = false })

    override fun onDraw(canvas: Canvas) {
        val picture = picture ?: return
        val unit = width / 390f
        val density = resources.displayMetrics.density
        val words = findViewById<View>(R.id.body)?.top?.toFloat() ?: height.toFloat()

        // A tall phone gets a larger picture instead of an empty sky, a short one the part with the capsule.
        val lift = picture.lift * unit
        val zoom = if (picture == Picture.PEEK) 1f else ((words - 140 * unit) / (picture.bottom * unit - lift)).coerceIn(1f, 1.3f)
        val size = unit * zoom
        val high = min(-picture.lift * size, words - 30 * unit - picture.bottom * size)
        val low = 64 * density - picture.top * size
        val y = if (picture == Picture.PEEK) high else max(high, min(low, 0f))
        val crowded = y > high
        val end = min(480 * size + y, words + (if (crowded) 8 else 82) * unit)

        fun draw(bitmap: Bitmap?, lifted: Float, alpha: Float) {
            if (bitmap == null || alpha <= 0f) return
            val x = (width - 390 * size) / 2
            place.set(x, lifted, x + 390 * size, lifted + 480 * size)
            paint.alpha = (alpha * 255).toInt()
            canvas.drawBitmap(bitmap, null, place, paint)
        }

        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), end)
        if (frame >= 0 && frames.isNotEmpty()) {
            val i = frame.toInt().coerceAtMost(frames.size - 1)
            draw(frames[i], y, 1f)
        } else {
            if (blend < 1f) draw(before, y + (picture.lift - liftBefore) * size, 1f)
            draw(now, y, blend)
        }
        val clear = sky and 0xFFFFFF
        val start = end - (if (crowded) 44 else 106) * unit // with little room the capsule stays clear
        if (fogEnd != end || fogSky != sky) {
            fogEnd = end
            fogSky = sky
            fog.shader = LinearGradient(0f, start, 0f, end, clear, sky, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, start, width.toFloat(), end + 1, fog)
        canvas.restore()
    }

    companion object {
        /** The frame in which the capsule rests at home. */
        const val REST = 13.5f
    }

    private fun mix(a: Int, b: Int, part: Float): Int {
        fun one(shift: Int) = ((a shr shift and 255) + ((b shr shift and 255) - (a shr shift and 255)) * part).toInt() shl shift
        return (255 shl 24) or one(16) or one(8) or one(0)
    }
}

/** A short line for each step of the setup. */
class StepsView(context: Context, attributes: AttributeSet?) : View(context, attributes) {
    private val unit = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var step = 0
    private var steps = 0

    fun show(step: Int, steps: Int) {
        this.step = step
        this.steps = steps
        contentDescription = context.getString(R.string.setup_step, step, steps)
        requestLayout()
        invalidate()
    }

    override fun onMeasure(width: Int, height: Int) =
        setMeasuredDimension((steps * 28 * unit).toInt(), getDefaultSize(suggestedMinimumHeight, height))

    override fun onDraw(canvas: Canvas) {
        val right = layoutDirection == LAYOUT_DIRECTION_RTL
        for (i in 0 until steps) {
            val x = (if (right) steps - 1 - i else i) * 28 * unit
            paint.color = context.getColor(R.color.ink)
            paint.alpha = if (i < step) 255 else 56
            val y = height / 2f
            canvas.drawRoundRect(x, y - 2.5f * unit, x + 22 * unit, y + 2.5f * unit, 3 * unit, 3 * unit, paint)
        }
    }
}
