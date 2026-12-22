package com.example.myvpn

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * حلقه گرافیکی دور دکمه پاور: نشانه‌های ساعتی، کمان پیشرفت (حالت اتصال هوشمند)
 * و کمان کامل با نقطه‌ی متحرک (حالت متصل).
 */
class PowerRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode { IDLE, SEARCHING, CONNECTED }

    private var mode = Mode.IDLE
    private var shownProgress = 0f
    private var clock = 0f
    private var scaleTarget: View? = null

    private var progressAnimator: ValueAnimator? = null
    private var clockAnimator: ValueAnimator? = null

    private val density = resources.displayMetrics.density
    private val ticks = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    private fun col(id: Int): Int = ContextCompat.getColor(context, id)

    // ابعاد طراحی (dp)؛ کل شکل در 2*DESIGN_R جا می‌شود و برای صفحه‌های کوچک‌تر کوچک می‌شود
    private val designR = 156f
    private val arcRadius = 128f
    private val arcStroke = 10f

    init {
        // خود View شفاف است؛ بدون شتاب‌دهنده سخت‌افزاری مشکلی ندارد
        setWillNotDraw(false)
    }

    fun setScaleTarget(v: View?) {
        scaleTarget = v
        applyScale()
    }

    fun setMode(m: Mode) {
        if (mode == m) return
        mode = m
        if (m != Mode.SEARCHING) setProgressImmediate(0f)
        restartClock()
        invalidate()
    }

    fun setProgress(percent: Int) {
        val target = percent.coerceIn(0, 100).toFloat()
        progressAnimator?.cancel()
        val va = ValueAnimator.ofFloat(shownProgress, target)
        va.duration = 450
        va.interpolator = DecelerateInterpolator()
        va.addUpdateListener {
            shownProgress = it.animatedValue as Float
            invalidate()
        }
        progressAnimator = va
        va.start()
    }

    private fun setProgressImmediate(p: Float) {
        progressAnimator?.cancel()
        shownProgress = p
    }

    private fun restartClock() {
        clockAnimator?.cancel()
        clockAnimator = null
        if (mode == Mode.IDLE || !isAttachedToWindow) return
        val va = ValueAnimator.ofFloat(0f, 1f)
        va.duration = if (mode == Mode.CONNECTED) 60_000L else 1_400L
        va.repeatCount = ValueAnimator.INFINITE
        va.interpolator = LinearInterpolator()
        va.addUpdateListener {
            clock = it.animatedValue as Float
            invalidate()
        }
        clockAnimator = va
        va.start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restartClock()
    }

    override fun onDetachedFromWindow() {
        clockAnimator?.cancel()
        progressAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyScale()
    }

    private fun scaleFactor(): Float {
        val avail = min(width, height).toFloat()
        val need = 2f * designR * density
        return if (avail <= 0f) 1f else min(1f, avail / need)
    }

    private fun applyScale() {
        val s = scaleFactor()
        scaleTarget?.scaleX = s
        scaleTarget?.scaleY = s
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val s = scaleFactor() * density   // dp طراحی -> پیکسل
        val sweepDeg = 360f * shownProgress / 100f

        // ---------- نشانه‌های ساعتی ----------
        val n = 60
        for (i in 0 until n) {
            val deg = i * 6f
            val rad = Math.toRadians((deg - 90f).toDouble())
            val long = i % 5 == 0
            val r1 = (if (long) 140f else 143f) * s
            val r2 = (if (long) 154f else 150f) * s
            ticks.strokeWidth = (if (long) 2.4f else 1.5f) * s
            ticks.color = when {
                mode == Mode.CONNECTED -> col(R.color.ring_tick_on)
                mode == Mode.SEARCHING && deg <= sweepDeg -> gradientAt(deg / 360f)
                else -> col(R.color.ring_tick)
            }
            ticks.alpha = if (mode == Mode.IDLE) 140 else 255
            canvas.drawLine(
                cx + (r1 * cos(rad)).toFloat(), cy + (r1 * sin(rad)).toFloat(),
                cx + (r2 * cos(rad)).toFloat(), cy + (r2 * sin(rad)).toFloat(), ticks
            )
        }

        // ---------- حلقه ----------
        val rr = arcRadius * s
        val sw = arcStroke * s
        rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
        track.strokeWidth = sw
        track.color = col(R.color.ring_track)
        canvas.drawCircle(cx, cy, rr, track)

        when (mode) {
            Mode.IDLE -> Unit
            Mode.SEARCHING -> {
                if (sweepDeg > 0.5f) {
                    arc.strokeWidth = sw
                    arc.shader = searchShader(cx, cy)
                    canvas.drawArc(rect, -90f, sweepDeg, false, arc)
                    arc.shader = null
                }
                // نقطه جلودار با ضربان
                val ang = Math.toRadians((-90f + sweepDeg).toDouble())
                val pulse = 0.85f + 0.3f * (0.5f + 0.5f * sin(clock * 2f * Math.PI).toFloat())
                drawDot(canvas, cx + (rr * cos(ang)).toFloat(), cy + (rr * sin(ang)).toFloat(), sw * 0.78f * pulse, gradientAt(sweepDeg / 360f), s)
            }
            Mode.CONNECTED -> {
                arc.strokeWidth = sw
                arc.shader = connectedShader(cx, cy)
                canvas.drawArc(rect, -90f, 360f, false, arc)
                arc.shader = null
                // نقطه‌ای که آرام دور حلقه می‌چرخد (هر ۶۰ ثانیه یک دور)
                val ang = Math.toRadians((-90f + clock * 360f).toDouble())
                drawDot(canvas, cx + (rr * cos(ang)).toFloat(), cy + (rr * sin(ang)).toFloat(), sw * 0.78f, col(R.color.ring_green_b), s)
            }
        }
    }

    private fun drawDot(canvas: Canvas, x: Float, y: Float, r: Float, color: Int, s: Float) {
        dotFill.color = Color.WHITE
        canvas.drawCircle(x, y, r, dotFill)
        dotStroke.color = color
        dotStroke.strokeWidth = 3f * s
        canvas.drawCircle(x, y, r, dotStroke)
    }

    private fun searchColors(): IntArray =
        intArrayOf(col(R.color.ring_sage), col(R.color.ring_orange), col(R.color.ring_pink), col(R.color.ring_pink), col(R.color.ring_sage))

    private val searchPositions = floatArrayOf(0f, 0.30f, 0.62f, 0.90f, 1f)

    private fun searchShader(cx: Float, cy: Float): SweepGradient {
        val sg = SweepGradient(cx, cy, searchColors(), searchPositions)
        val m = Matrix()
        m.setRotate(-90f, cx, cy)
        sg.setLocalMatrix(m)
        return sg
    }

    private fun connectedShader(cx: Float, cy: Float): SweepGradient {
        val a = col(R.color.ring_green_a)
        val b = col(R.color.ring_green_b)
        val sg = SweepGradient(cx, cy, intArrayOf(b, a, b, a, b), floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f))
        val m = Matrix()
        m.setRotate(-90f, cx, cy)
        sg.setLocalMatrix(m)
        return sg
    }

    // رنگ نقطه‌ای از گرادیان جستجو (برای نشانه‌ها و نقطه جلودار)
    private fun gradientAt(t: Float): Int {
        val colors = searchColors()
        val pos = searchPositions
        val x = t.coerceIn(0f, 1f)
        for (i in 0 until pos.size - 1) {
            if (x <= pos[i + 1]) {
                val f = (x - pos[i]) / (pos[i + 1] - pos[i])
                return blend(colors[i], colors[i + 1], f)
            }
        }
        return colors.last()
    }

    private fun blend(a: Int, b: Int, f: Float): Int {
        val r = (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt()
        val g = (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt()
        val bl = (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt()
        return Color.rgb(r, g, bl)
    }
}
