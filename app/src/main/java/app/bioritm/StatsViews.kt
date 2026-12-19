package app.bioritm

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Слоты по дням: самый длинный сон с подъёмом в этот день. */
private fun slotsFor(nights: List<Night>, days: Int): Array<Night?> {
    val today = Stats.startOfDay(System.currentTimeMillis())
    val res = arrayOfNulls<Night>(days)
    for (n in nights) {
        val idx = days - 1 - ((today - Stats.startOfDay(n.wakeAt)) / 86_400_000L).toInt()
        if (idx in 0 until days && (res[idx]?.sleptMin ?: -1) < n.sleptMin) res[idx] = n
    }
    return res
}

private fun dayLabel(days: Int, idx: Int): String {
    val ms = Stats.startOfDay(System.currentTimeMillis()) - (days - 1 - idx) * 86_400_000L
    return if (days <= 7) SimpleDateFormat("EE", Locale("ru")).format(Date(ms)).take(2).replaceFirstChar { it.uppercase() }
    else SimpleDateFormat("d", Locale("ru")).format(Date(ms))
}

private fun moodColor(m: Int?): Int = when (m) {
    1 -> D.SUCCESS
    0 -> D.LAVENDER
    -1 -> D.DANGER
    else -> Color.TRANSPARENT
}

// ======================================================================
// Столбики длительности сна по дням, с линией цели
// ======================================================================
class DurationBarsView(ctx: Context) : View(ctx) {
    var onNight: ((Night) -> Unit)? = null
    private val d = ctx.resources.displayMetrics.density
    private var slots: Array<Night?> = arrayOfNulls(7)
    private var days = 7
    private var goalMin = 450
    private var progress = 0f
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.withAlpha(Color.WHITE, 0.06f) }
    private val goal = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.withAlpha(D.GOLD, 0.7f); strokeWidth = 1.5f * d; pathEffect = DashPathEffect(floatArrayOf(5f * d, 5f * d), 0f) }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = D.font(ctx, 600); textAlign = Paint.Align.CENTER }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    fun set(nights: List<Night>, periodDays: Int, goal: Int) {
        days = periodDays; goalMin = goal; slots = slotsFor(nights, periodDays)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900; interpolator = D.EASE_OUT
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun maxMin() = max(goalMin + 60, (slots.maxOfOrNull { it?.sleptMin ?: 0 } ?: 0) + 30)

    override fun onDraw(c: Canvas) {
        val left = 2f * d; val right = width - 2f * d
        val top = 14f * d; val bottom = height - 22f * d
        val slotW = (right - left) / days
        val bw = min(slotW * (if (days <= 7) 0.5f else 0.62f), 26f * d)
        val mx = maxMin().toFloat()
        fun y(m: Int) = bottom - (bottom - top) * (m / mx)

        for (i in 0 until days) {
            val cx = left + slotW * (i + 0.5f)
            val n = slots[i]
            // поочерёдное «вырастание» столбиков
            val local = ((progress * (days + 4) - i) / 4f).coerceIn(0f, 1f)
            r.set(cx - bw / 2, top, cx + bw / 2, bottom)
            c.drawRoundRect(r, bw / 2, bw / 2, empty)
            if (n != null && n.sleptMin > 0) {
                val yy = bottom - (bottom - y(n.sleptMin)) * D.EASE_OUT.getInterpolation(local)
                r.set(cx - bw / 2, yy, cx + bw / 2, bottom)
                bar.shader = LinearGradient(0f, yy, 0f, bottom,
                    if (n.sleptMin >= goalMin) D.GOLD else D.LAVENDER, D.LAVENDER_DEEP, Shader.TileMode.CLAMP)
                c.drawRoundRect(r, bw / 2, bw / 2, bar)
                if (n.mood != null && local > 0.9f) {
                    dot.color = moodColor(n.mood)
                    c.drawCircle(cx, yy - 7f * d, min(3.5f * d, bw / 3), dot)
                }
            }
            if (days <= 7 || i % 5 == 4 || i == days - 1) {
                txt.textSize = 11f * d
                txt.color = if (i == days - 1) Color.WHITE else D.TEXT3
                c.drawText(dayLabel(days, i), cx, height - 4f * d, txt)
            }
        }
        val gy = y(goalMin)
        c.drawLine(left, gy, right, gy, goal)
        txt.textAlign = Paint.Align.RIGHT
        txt.textSize = 10f * d
        txt.color = D.GOLD
        c.drawText("цель ${Fmt.duration(goalMin)}", right, gy - 4f * d, txt)
        txt.textAlign = Paint.Align.CENTER
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) return true
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            val slotW = (width - 4f * d) / days
            val i = ((e.x - 2f * d) / slotW).toInt().coerceIn(0, days - 1)
            slots[i]?.let { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onNight?.invoke(it) }
            return true
        }
        return super.onTouchEvent(e)
    }
}

// ======================================================================
// Режим: во сколько лёг и встал — вертикальные полосы на оси 20:00–12:00
// ======================================================================
class ScheduleView(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private var slots: Array<Night?> = arrayOfNulls(7)
    private var days = 7
    private var progress = 0f
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.withAlpha(Color.WHITE, 0.07f); strokeWidth = 1f * d }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = D.font(ctx, 600); color = D.TEXT3 }
    private val r = RectF()
    private val axisStart = 20 * 60   // 20:00
    private val axisSpan = 16 * 60    // до 12:00

    fun set(nights: List<Night>, periodDays: Int) {
        days = periodDays; slots = slotsFor(nights, periodDays)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000; startDelay = 150; interpolator = D.EASE_OUT
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun pos(ms: Long): Float {
        val m = (Fmt.minOfDay(ms) - axisStart + 1440) % 1440
        return (m.coerceAtMost(axisSpan)).toFloat() / axisSpan
    }

    override fun onDraw(c: Canvas) {
        val left = 40f * d; val right = width - 2f * d
        val top = 6f * d; val bottom = height - 20f * d
        txt.textSize = 10f * d
        txt.textAlign = Paint.Align.LEFT
        for ((label, h) in listOf("22:00" to 22, "02:00" to 2, "06:00" to 6, "10:00" to 10)) {
            val m = (h * 60 - axisStart + 1440) % 1440
            val yy = top + (bottom - top) * m / axisSpan
            c.drawLine(left, yy, right, yy, grid)
            c.drawText(label, 0f, yy + 4f * d, txt)
        }
        val slotW = (right - left) / days
        val bw = min(slotW * 0.55f, 18f * d)
        txt.textAlign = Paint.Align.CENTER
        for (i in 0 until days) {
            val cx = left + slotW * (i + 0.5f)
            val n = slots[i]
            if (n != null && n.bedAt > 0) {
                val y1 = top + (bottom - top) * pos(n.bedAt)
                val y2full = top + (bottom - top) * pos(n.wakeAt)
                val y2 = y1 + (y2full - y1) * progress
                if (y2 > y1) {
                    r.set(cx - bw / 2, y1, cx + bw / 2, y2)
                    bar.shader = LinearGradient(0f, y1, 0f, y2full, D.LAVENDER_DEEP, D.GOLD, Shader.TileMode.CLAMP)
                    c.drawRoundRect(r, bw / 2, bw / 2, bar)
                }
            }
            if (days <= 7 || i % 5 == 4 || i == days - 1) {
                txt.color = if (i == days - 1) Color.WHITE else D.TEXT3
                c.drawText(dayLabel(days, i), cx, height - 4f * d, txt)
            }
        }
    }
}

// ======================================================================
// Полоса ночи: спокойные и беспокойные отрезки
// ======================================================================
class HypnoStripView(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private var restless = BooleanArray(0)
    private var progress = 0f
    private val calm = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.LAVENDER_DEEP }
    private val busy = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.GOLD }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.withAlpha(Color.WHITE, 0.06f) }
    private val r = RectF()

    fun set(r: BooleanArray) {
        restless = r
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1100; startDelay = 200; interpolator = D.EASE_OUT
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val w = width.toFloat()
        r.set(0f, 0f, w, h)
        c.drawRoundRect(r, h / 2, h / 2, bg)
        if (restless.isEmpty()) return
        c.save()
        val clip = android.graphics.Path().apply { addRoundRect(RectF(0f, 0f, w * progress, h), h / 2, h / 2, android.graphics.Path.Direction.CW) }
        c.clipPath(clip)
        val n = restless.size
        var i = 0
        while (i < n) {
            val v = restless[i]
            var j = i
            while (j < n && restless[j] == v) j++
            val x1 = w * i / n; val x2 = w * j / n
            // беспокойные отрезки ниже и тоньше — как «всплытие» к поверхности
            if (v) c.drawRect(x1, h * 0.15f, x2, h * 0.85f, busy)
            else c.drawRect(x1, 0f, x2, h, calm)
            i = j
        }
        c.restore()
    }
}
