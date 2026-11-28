package dev.glasskeys

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

enum class Tone { KEY, AUX, PILL, ACTIVE, SHIFT, FLAT }

/**
 * Keeps key output in the order the fingers went down, even when keys that wait for a
 * long-press decision (accent letters) overlap with fast keys. Fast typists roll their
 * fingers, so this prevents "ta" being typed as "at".
 */
class KeyQueue {
    class Ticket(val run: () -> Unit) {
        var ready = false
        var dead = false
    }

    private val line = ArrayList<Ticket>()

    fun open(ready: Boolean, run: () -> Unit): Ticket {
        val t = Ticket(run)
        t.ready = ready
        line.add(t)
        flush()
        return t
    }

    fun release(t: Ticket) { t.ready = true; flush() }
    fun cancel(t: Ticket) { t.dead = true; flush() }

    private fun flush() {
        while (line.isNotEmpty()) {
            val head = line[0]
            if (head.dead) {
                line.removeAt(0)
            } else if (head.ready) {
                line.removeAt(0)
                head.run()
            } else break
        }
    }
}

/** One glass key: draws itself, animates a liquid squish + splash, and handles its own touches. */
class GlassKeyView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density

    var tone: Tone = Tone.KEY
        set(value) { field = value; rebuild(); invalidate() }
    var label: String = ""
        set(value) { if (field != value) { field = value; invalidate() } }
    var icon: Drawable? = null
        set(value) {
            field = value?.mutate()
            field?.setTint(ink)
            invalidate()
        }
    var textSp = 22f
    var insetX = 0f
    var insetY = 0f
    var preview = false
    var queue: KeyQueue? = null
    var action: (() -> Unit)? = null
    var deferred = false          // wait for finger-up (keys with a long-press alternative)
    var scrollable = false        // lives in a scroll view: commit on up, allow parent to scroll
    var repeating = false         // hold to repeat (backspace)
    var longPress: (() -> Boolean)? = null
    var onDown: ((GlassKeyView) -> Unit)? = null
    var onUp: ((GlassKeyView) -> Unit)? = null

    private val ink: Int
        get() = when (tone) {
            Tone.ACTIVE -> Color.WHITE
            Tone.SHIFT -> 0xFF1C1C1E.toInt()
            else -> 0xFFF2F2F7.toInt()
        }

    private val body = RectF()
    private val rimRect = RectF()
    private var corner = 0f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * d
    }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2E000000 }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val splashPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val clip = Path()
    private val mx = Matrix()
    private var splashShader: RadialGradient? = null

    // animation state
    private var squish = 0f      // negative = pressed in, positive = overshoot
    private var glow = 0f        // 0..1 brightening while pressed
    private var splash = 1f      // 0..1 splash progress, 1 = finished
    private var touchX = 0f
    private var touchY = 0f
    private var squishAnim: ValueAnimator? = null
    private var splashAnim: ValueAnimator? = null

    // touch state
    private var ticket: KeyQueue.Ticket? = null
    private var downActive = false
    private var longFired = false
    private var repeatCount = 0

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuild()
    }

    private fun rebuild() {
        if (width <= 0 || height <= 0) return
        body.set(insetX, insetY, width - insetX, height - insetY)
        val h = body.height()
        corner = if (tone == Tone.PILL || tone == Tone.ACTIVE || tone == Tone.FLAT) h / 2f
        else min(9f * d, h / 2f)
        val half = rim.strokeWidth / 2f
        rimRect.set(body.left + half, body.top + half, body.right - half, body.bottom - half)

        val (top, bot) = when (tone) {
            Tone.KEY -> Pair(0x5AFFFFFF, 0x38FFFFFF)
            Tone.AUX -> Pair(0x3CFFFFFF, 0x26FFFFFF)
            Tone.PILL -> Pair(0x66FFFFFF, 0x46FFFFFF)
            Tone.ACTIVE -> Pair(0xF2468DFF.toInt(), 0xF21B5FD8.toInt())
            Tone.SHIFT -> Pair(0xF8FFFFFF.toInt(), 0xE2EDEDF7.toInt())
            Tone.FLAT -> Pair(0, 0)
        }
        fill.shader = LinearGradient(0f, body.top, 0f, body.bottom, top, bot, Shader.TileMode.CLAMP)
        // specular sheen on the upper half, like the lit top edge of liquid glass
        shine.shader = LinearGradient(
            0f, body.top, 0f, body.top + h * 0.55f,
            0x70FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP
        )
        // bright rim top-left and bottom-right, nearly clear in between
        rim.shader = LinearGradient(
            body.left, body.top, body.right, body.bottom,
            intArrayOf(0xE0FFFFFF.toInt(), 0x18FFFFFF, 0x10FFFFFF, 0x70FFFFFF),
            floatArrayOf(0f, 0.38f, 0.62f, 1f), Shader.TileMode.CLAMP
        )
        icon?.setTint(ink)
    }

    override fun onDraw(c: Canvas) {
        if (body.isEmpty) return
        val cx = body.centerX()
        val cy = body.centerY()
        val sx = 1f + squish * 0.7f
        val sy = 1f + squish
        c.save()
        c.scale(sx, sy, cx, cy)

        if (tone != Tone.FLAT) {
            c.drawRoundRect(
                body.left, body.top + 1.5f * d, body.right, body.bottom + 1.5f * d,
                corner, corner, shadow
            )
            c.drawRoundRect(body, corner, corner, fill)
            if (glow > 0f) {
                glowPaint.alpha = (glow * 52f).toInt()
                c.drawRoundRect(body, corner, corner, glowPaint)
            }
            c.drawRoundRect(body, corner, corner, shine)
            c.drawRoundRect(rimRect, corner, corner, rim)
        } else if (glow > 0f) {
            glowPaint.alpha = (glow * 40f).toInt()
            c.drawRoundRect(body, corner, corner, glowPaint)
        }

        val shader = splashShader
        if (splash < 1f && shader != null) {
            clip.reset()
            clip.addRoundRect(body, corner, corner, Path.Direction.CW)
            c.save()
            c.clipPath(clip)
            val rad = body.width() * (0.2f + 1.1f * splash)
            mx.setScale(rad, rad)
            mx.postTranslate(touchX, touchY)
            shader.setLocalMatrix(mx)
            splashPaint.shader = shader
            splashPaint.alpha = ((1f - splash) * 255f).toInt()
            c.drawCircle(touchX, touchY, rad, splashPaint)
            c.restore()
        }

        val ic = icon
        if (ic != null) {
            val s = (24f * d).toInt()
            val ix = (cx - s / 2f).toInt()
            val iy = (cy - s / 2f).toInt()
            ic.setBounds(ix, iy, ix + s, iy + s)
            ic.draw(c)
        } else if (label.isNotEmpty()) {
            textPaint.color = ink
            textPaint.textSize = textSp * d
            val w = textPaint.measureText(label)
            val avail = body.width() - 6f * d
            if (w > avail && w > 0f) textPaint.textSize = textSp * d * avail / w
            val fm = textPaint.fontMetrics
            c.drawText(label, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)
        }
        c.restore()
    }

    // ---- animation ----

    private fun pressDown() {
        if (splashShader == null) {
            splashShader = RadialGradient(
                0f, 0f, 1f,
                intArrayOf(0xB8FFFFFF.toInt(), 0x66FFFFFF, 0x00FFFFFF),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
        }
        splashAnim?.cancel()
        splash = 0f
        splashAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 460L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { splash = it.animatedValue as Float; invalidate() }
            start()
        }
        squishAnim?.cancel()
        squishAnim = ValueAnimator.ofFloat(squish, -0.1f).apply {
            duration = 60L
            addUpdateListener {
                squish = it.animatedValue as Float
                glow = min(1f, -squish / 0.1f)
                invalidate()
            }
            start()
        }
    }

    private fun pressUp() {
        squishAnim?.cancel()
        val from = squish
        val strength = min(1f, max(0f, -from / 0.1f))
        squishAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 540L
            addUpdateListener {
                val f = it.animatedFraction
                val t = f * 0.54f
                squish = if (f >= 1f) 0f else from * exp(-5f * t) * cos(18f * t)
                glow = max(0f, 1f - 2.2f * f) * strength
                invalidate()
            }
            start()
        }
    }

    // ---- touch ----

    private val longRun = Runnable {
        if (downActive && !longFired) {
            if (longPress?.invoke() == true) {
                longFired = true
                finishTouch(release = false)
            }
        }
    }
    private val repeatTick = object : Runnable {
        override fun run() {
            if (!downActive) return
            action?.invoke()
            repeatCount++
            postDelayed(this, if (repeatCount > 12) 30L else 58L)
        }
    }
    private val repeatStart = Runnable { if (downActive) repeatTick.run() }

    private fun stopTimers() {
        removeCallbacks(longRun)
        removeCallbacks(repeatStart)
        removeCallbacks(repeatTick)
    }

    private fun finishTouch(release: Boolean) {
        stopTimers()
        downActive = false
        val t = ticket
        ticket = null
        val q = queue
        if (t != null && q != null) {
            if (release) q.release(t) else q.cancel(t)
        }
        pressUp()
        onUp?.invoke(this)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopTimers()
                downActive = true
                longFired = false
                repeatCount = 0
                touchX = e.x
                touchY = e.y
                if (!scrollable) parent?.requestDisallowInterceptTouchEvent(true)
                pressDown()
                onDown?.invoke(this)
                if (repeating) postDelayed(repeatStart, 380L)
                if (longPress != null) postDelayed(longRun, 350L)
                val a = action
                val q = queue
                // Keep this last: running the action may rebuild the keyboard.
                if (a != null && q != null) ticket = q.open(!(deferred || scrollable), a)
            }
            MotionEvent.ACTION_MOVE -> {
                if (downActive) {
                    val slop = 14f * d
                    val inside = e.x >= -slop && e.x <= width + slop &&
                        e.y >= -slop && e.y <= height + slop
                    if (!inside) finishTouch(release = false)
                }
            }
            MotionEvent.ACTION_UP -> if (downActive) finishTouch(release = !longFired)
            MotionEvent.ACTION_CANCEL -> if (downActive) finishTouch(release = false)
        }
        return true
    }

    // Accessibility services (TalkBack) activate the key through performClick.
    override fun performClick(): Boolean {
        action?.invoke()
        return super.performClick()
    }

    override fun onDetachedFromWindow() {
        stopTimers()
        squishAnim?.cancel()
        splashAnim?.cancel()
        val t = ticket
        val q = queue
        if (t != null && q != null) q.cancel(t)
        ticket = null
        downActive = false
        super.onDetachedFromWindow()
    }
}

/** The magnified key preview that pops above the finger, drawn on an overlay so it can cover the suggestion bar. */
class BubbleView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * d
        color = 0x66FFFFFF
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40000000 }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = 0xFFF2F2F7.toInt()
    }
    private val path = Path()
    private val neck = Path()
    private var text: String? = null
    private var textX = 0f
    private var textY = 0f

    fun show(label: String, kl: Float, kt: Float, kr: Float, kb: Float) {
        val w = width.toFloat()
        val bw = (kr - kl) + 26f * d
        val bl = max(2f * d, min(w - bw - 2f * d, (kl + kr) / 2f - bw / 2f))
        val bb = kt - 3f * d
        val bt = max(0f, bb - 56f * d)
        val r = 13f * d
        path.reset()
        path.addRoundRect(RectF(bl, bt, bl + bw, bb), r, r, Path.Direction.CW)
        neck.reset()
        neck.addRoundRect(RectF(kl, bb - r, kr, kb), 9f * d, 9f * d, Path.Direction.CW)
        path.op(neck, Path.Op.UNION)
        fillPaint.shader = LinearGradient(
            0f, bt, 0f, kb, 0xFF625C7E.toInt(), 0xFF443F5B.toInt(), Shader.TileMode.CLAMP
        )
        textPaint.textSize = 30f * d
        val fm = textPaint.fontMetrics
        textX = bl + bw / 2f
        textY = (bt + bb) / 2f - (fm.ascent + fm.descent) / 2f
        text = label
        invalidate()
    }

    fun hide() {
        if (text != null) {
            text = null
            invalidate()
        }
    }

    override fun onDraw(c: Canvas) {
        val t = text ?: return
        c.save()
        c.translate(0f, 2f * d)
        c.drawPath(path, shadowPaint)
        c.restore()
        c.drawPath(path, fillPaint)
        c.drawPath(path, rimPaint)
        c.drawText(t, textX, textY, textPaint)
    }
}

/** Dark base with soft purple/blue light blooms, so the translucent glass keys have something to catch. */
class BackdropDrawable : Drawable() {
    private val base = Paint()
    private val bloomA = Paint()
    private val bloomB = Paint()
    private val bloomC = Paint()

    override fun onBoundsChange(b: Rect) {
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        base.shader = LinearGradient(
            0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
            0xFF2A2140.toInt(), 0xFF110E18.toInt(), Shader.TileMode.CLAMP
        )
        bloomA.shader = RadialGradient(
            w * 0.2f, b.top + h * 0.12f, max(w, h) * 0.6f,
            0x70A55BFF, 0x00A55BFF, Shader.TileMode.CLAMP
        )
        bloomB.shader = RadialGradient(
            w * 0.88f, b.top + h * 0.5f, w * 0.55f,
            0x504B7BFF, 0x004B7BFF, Shader.TileMode.CLAMP
        )
        bloomC.shader = RadialGradient(
            w * 0.45f, b.top + h * 0.95f, w * 0.5f,
            0x40E65BC8, 0x00E65BC8, Shader.TileMode.CLAMP
        )
    }

    override fun draw(c: Canvas) {
        val b = bounds
        c.drawRect(b, base)
        c.drawRect(b, bloomA)
        c.drawRect(b, bloomB)
        c.drawRect(b, bloomC)
    }

    override fun setAlpha(alpha: Int) {
        base.alpha = alpha
        bloomA.alpha = alpha
        bloomB.alpha = alpha
        bloomC.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
