package app.bioritm

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

// ======================================================================
// Небо: ночь со звёздами, а на главном экране — по времени суток
// (рассвет, солнечный день, тёплый вечер). Плавно меняется в течение дня.
// ======================================================================
class StarfieldView(ctx: Context) : View(ctx) {
    /** 0 — ночь, 1 — рассвет (утренний экран после будильника). */
    var warmth = 0f
        set(v) { field = v; invalidate() }
    /** Сколько затемнить (0..1), для ночного экрана. */
    var dim = 0f
        set(v) { field = v; invalidate() }
    /** 0 — всегда ночь, 1 — небо по текущему времени. */
    var auto = 0f
        set(v) { field = v; invalidate() }

    /** Ключевой кадр неба: минута суток, 3 цвета, звёзды, высота солнца (0 — верх, >1 — за горизонтом), облака, теплота солнца. */
    private class K(val min: Int, val top: Int, val mid: Int, val bot: Int, val stars: Float, val sunY: Float, val clouds: Float, val warm: Float)

    private val keys = listOf(
        K(0, D.NIGHT_TOP, D.NIGHT_MID, D.NIGHT_BOT, 1f, 1.4f, 0f, 1f),
        K(5 * 60, D.NIGHT_TOP, D.NIGHT_MID, D.NIGHT_BOT, 1f, 1.4f, 0f, 1f),
        K(6 * 60 + 30, c("#151838"), c("#3A2448"), c("#6B3A44"), 0.35f, 0.95f, 0.25f, 1f),
        K(8 * 60 + 30, c("#132654"), c("#2A3B6B"), c("#5A4458"), 0f, 0.66f, 0.5f, 0.6f),
        K(12 * 60, c("#0E2A60"), c("#163D7C"), c("#1F4E8C"), 0f, 0.24f, 0.6f, 0f),
        K(16 * 60 + 30, c("#102B60"), c("#1B3E77"), c("#2A4C7E"), 0f, 0.42f, 0.55f, 0.2f),
        K(18 * 60 + 30, c("#181A48"), c("#43254A"), c("#6E3A2C"), 0.05f, 0.86f, 0.4f, 1f),
        K(20 * 60, c("#0B0E2E"), c("#231A42"), c("#3E2238"), 0.55f, 1.15f, 0.15f, 1f),
        K(21 * 60 + 30, D.NIGHT_TOP, D.NIGHT_MID, D.NIGHT_BOT, 1f, 1.4f, 0f, 1f),
        K(24 * 60, D.NIGHT_TOP, D.NIGHT_MID, D.NIGHT_BOT, 1f, 1.4f, 0f, 1f)
    )

    private fun c(s: String) = Color.parseColor(s)

    private val rnd = Random(7)
    private val n = 120
    private val sx = FloatArray(n) { rnd.nextFloat() }
    private val sy = FloatArray(n) { rnd.nextFloat().pow(1.6f) }
    private val sr = FloatArray(n) { 0.6f + rnd.nextFloat() * 1.6f }
    private val sp = FloatArray(n) { rnd.nextFloat() * 6.28f }
    private val ss = FloatArray(n) { 0.4f + rnd.nextFloat() * 1.6f }
    private val cloudX = FloatArray(6) { rnd.nextFloat() }
    private val cloudY = FloatArray(6) { 0.02f + rnd.nextFloat() * 0.16f }
    private val cloudS = FloatArray(6) { 0.7f + rnd.nextFloat() * 0.8f }
    private val cloudV = FloatArray(6) { 0.004f + rnd.nextFloat() * 0.008f }

    private val bg = Paint()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val star = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val sunGlow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sun = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cloud = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val moon = Paint(Paint.ANTI_ALIAS_FLAG)
    private val vignette = Paint()
    private val streak = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val density = ctx.resources.displayMetrics.density
    private var nextShootAt = SystemClock.uptimeMillis() + 4000L
    private var shootStart = 0L
    private var shootX = 0f
    private var shootY = 0f
    private var shaderKey = ""

    /** Текущее «небо по времени»: интерполяция между ключевыми кадрами. */
    private fun timeSky(): K {
        val cal = java.util.Calendar.getInstance()
        val m = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE) + cal.get(java.util.Calendar.SECOND) / 60f
        var i = 0
        while (i < keys.size - 2 && keys[i + 1].min <= m) i++
        val a = keys[i]; val b = keys[i + 1]
        val t = ((m - a.min) / (b.min - a.min).toFloat()).coerceIn(0f, 1f)
        val e = D.EASE_IN_OUT.getInterpolation(t)
        return K(m.toInt(), D.lerpColor(a.top, b.top, e), D.lerpColor(a.mid, b.mid, e), D.lerpColor(a.bot, b.bot, e),
            D.lerp(a.stars, b.stars, e), D.lerp(a.sunY, b.sunY, e), D.lerp(a.clouds, b.clouds, e), D.lerp(a.warm, b.warm, e))
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val ts = if (auto > 0f) timeSky() else null
        val mix = auto
        val nTop = D.lerpColor(D.NIGHT_TOP, D.DAWN_TOP, warmth)
        val nMid = D.lerpColor(D.NIGHT_MID, D.DAWN_MID, warmth)
        val nBot = D.lerpColor(D.NIGHT_BOT, D.DAWN_BOT, warmth)
        val top = if (ts != null) D.lerpColor(nTop, ts.top, mix) else nTop
        val mid = if (ts != null) D.lerpColor(nMid, ts.mid, mix) else nMid
        val bot = if (ts != null) D.lerpColor(nBot, ts.bot, mix) else nBot
        val starsA = (if (ts != null) D.lerp(1f, ts.stars, mix) else 1f) * (1f - warmth * 0.85f)
        val daylight = 1f - starsA.coerceIn(0f, 1f)

        val key = "$top,$mid,$bot,$w,$h"
        if (key != shaderKey) {
            bg.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(top, mid, bot), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            glow.shader = RadialGradient(w * 0.85f, h * 0.08f, w * 0.9f,
                intArrayOf(D.withAlpha(D.lerpColor(D.LAVENDER_DEEP, D.GOLD, warmth), 0.22f * (1f - daylight)), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP)
            // Лёгкое затемнение снизу, чтобы белый текст читался и на светлом небе
            vignette.shader = LinearGradient(0f, h * 0.45f, 0f, h,
                Color.TRANSPARENT, D.withAlpha(Color.BLACK, 0.28f * daylight), Shader.TileMode.CLAMP)
            shaderKey = key
        }
        cv.drawRect(0f, 0f, w, h, bg)
        cv.drawRect(0f, 0f, w, h, glow)

        val t = SystemClock.uptimeMillis() / 1000f

        // Солнце — только мягкое свечение у верхнего края, чтобы не мешать интерфейсу
        if (ts != null && mix > 0f && ts.sunY < 1.3f) {
            val dayFrac = ((ts.min - 390) / 780f).coerceIn(0f, 1f)          // 6:30 → 19:30
            val sxp = w * (0.1f + 0.8f * dayFrac)
            val vis = (1.25f - ts.sunY).coerceIn(0f, 1f)
            val sunCol = D.lerpColor(Color.parseColor("#FFE9B0"), Color.parseColor("#FF9A55"), ts.warm)
            val gr = w * (0.75f + 0.04f * sin(t * 0.8f))
            sunGlow.shader = RadialGradient(sxp, -w * 0.08f, gr,
                intArrayOf(D.withAlpha(sunCol, 0.30f * mix * vis), D.withAlpha(sunCol, 0.08f * mix * vis), Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            cv.drawRect(0f, 0f, w, gr, sunGlow)
        }

        // Облака — медленно плывут
        if (ts != null && mix > 0f && ts.clouds > 0.01f) {
            for (i in cloudX.indices) {
                val x = ((cloudX[i] + t * cloudV[i] * 0.1f) % 1.3f - 0.15f) * w
                val y = cloudY[i] * h
                val s = cloudS[i] * 38f * density
                cloud.alpha = (ts.clouds * mix * 0.07f * 255).toInt()
                cv.drawOval(x - s * 1.6f, y - s * 0.45f, x + s * 1.6f, y + s * 0.45f, cloud)
                cv.drawCircle(x - s * 0.5f, y - s * 0.25f, s * 0.55f, cloud)
                cv.drawCircle(x + s * 0.35f, y - s * 0.35f, s * 0.7f, cloud)
            }
        }

        // Звёзды
        val sa = starsA * (1f - dim * 0.5f)
        if (sa > 0.02f) {
            for (i in 0 until n) {
                val a = 0.25f + 0.75f * (0.5f + 0.5f * sin(t * ss[i] + sp[i]))
                star.alpha = (a * sa * 255).toInt()
                cv.drawCircle(sx[i] * w, sy[i] * h * 0.8f, sr[i] * density * 0.9f, star)
            }
        }

        // Луна на главном экране ночью
        if (ts != null && mix > 0f && ts.stars > 0.5f) {
            val mx = w * 0.82f; val my = h * 0.1f; val mr = 15f * density
            val ma = ((ts.stars - 0.5f) * 2f).coerceIn(0f, 1f) * mix
            moon.shader = RadialGradient(mx, my, mr * 4f, intArrayOf(D.withAlpha(D.MOON, 0.22f * ma), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            cv.drawCircle(mx, my, mr * 4f, moon)
            moon.shader = null
            moon.color = D.withAlpha(D.MOON, ma)
            val p = android.graphics.Path().apply { addCircle(mx, my, mr, android.graphics.Path.Direction.CW) }
            val cut = android.graphics.Path().apply { addCircle(mx + mr * 0.55f, my - mr * 0.35f, mr * 0.88f, android.graphics.Path.Direction.CW) }
            p.op(cut, android.graphics.Path.Op.DIFFERENCE)
            cv.drawPath(p, moon)
        }

        // Падающая звезда раз в 10–20 секунд, только в темноте
        val now = SystemClock.uptimeMillis()
        if (now > nextShootAt && shootStart == 0L && sa > 0.6f) {
            shootStart = now
            shootX = w * (0.3f + rnd.nextFloat() * 0.6f)
            shootY = h * (0.05f + rnd.nextFloat() * 0.25f)
        }
        if (shootStart > 0L) {
            val p = (now - shootStart) / 900f
            if (p >= 1f) {
                shootStart = 0L
                nextShootAt = now + 10_000L + rnd.nextLong(10_000L)
            } else {
                val len = 120f * density
                val hx = shootX - p * 260f * density
                val hy = shootY + p * 130f * density
                streak.strokeWidth = 2f * density
                streak.shader = LinearGradient(hx, hy, hx + len, hy - len * 0.5f,
                    D.withAlpha(Color.WHITE, (1f - p) * 0.9f * sa), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                cv.drawLine(hx, hy, hx + len, hy - len * 0.5f, streak)
            }
        }
        if (daylight > 0.05f) cv.drawRect(0f, 0f, w, h, vignette)
        if (dim > 0f) cv.drawColor(D.withAlpha(Color.BLACK, dim * 0.55f))
        postInvalidateDelayed(33L)
    }
}

// ======================================================================
// Циферблат 24 ч: дуга сна, отметки циклов, ручка подъёма
// ======================================================================
class WakeDialView(ctx: Context) : View(ctx) {
    var onWakeChange: ((Int) -> Unit)? = null
    var draggable = true

    private var bed = 0f
    private var wake = 0f
    private var fall = 15f
    private var cycles = 5
    private var reveal = 0f
    private var topLabel = ""
    private var bigLabel = ""
    private var smallLabel = ""
    private var anim: ValueAnimator? = null
    private var lastSnap = -1
    private var dragging = false

    private val d = ctx.resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = D.withAlpha(Color.WHITE, 0.07f) }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val arcGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fallP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        color = D.withAlpha(D.LAVENDER, 0.55f)
    }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = D.font(ctx, 600) }
    private val notch = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.withAlpha(D.INK, 0.75f) }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val center = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val oval = RectF()
    private val shaderMatrix = Matrix()

    init {
        // Плавное появление дуги
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1100; startDelay = 150; interpolator = D.EASE_OUT
            addUpdateListener { reveal = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    fun setCenter(top: String, big: String, small: String) {
        topLabel = top; bigLabel = big; smallLabel = small; invalidate()
    }

    fun setValues(bedMin: Int, wakeMin: Int, fallMin: Int, cyc: Int, animate: Boolean) {
        fall = fallMin.toFloat(); cycles = cyc
        anim?.cancel()
        if (!animate || (bed == 0f && wake == 0f)) {
            bed = bedMin.toFloat(); wake = wakeMin.toFloat(); invalidate(); return
        }
        val b0 = bed; val w0 = wake
        val db = shortest(b0, bedMin.toFloat()); val dw = shortest(w0, wakeMin.toFloat())
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520; interpolator = D.EASE_OUT
            addUpdateListener {
                val t = it.animatedValue as Float
                bed = norm(b0 + db * t); wake = norm(w0 + dw * t); invalidate()
            }
            start()
        }
    }

    private fun norm(m: Float) = ((m % 1440f) + 1440f) % 1440f
    private fun shortest(from: Float, to: Float): Float {
        var dd = (to - from) % 1440f
        if (dd > 720f) dd -= 1440f
        if (dd < -720f) dd += 1440f
        return dd
    }

    private fun angleOf(min: Float) = min / 1440f * 360f - 90f

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        if (MeasureSpec.getMode(hSpec) == MeasureSpec.EXACTLY) setMeasuredDimension(w, MeasureSpec.getSize(hSpec))
        else setMeasuredDimension(w, w)
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val ringW = 30f * d
        val r = min(cx, cy) - ringW / 2f - 10f * d
        oval.set(cx - r, cy - r, cx + r, cy + r)

        track.strokeWidth = ringW
        c.drawCircle(cx, cy, r, track)

        // Часовые деления и подписи
        val tickR = r - ringW / 2f - 9f * d
        for (h in 0 until 24) {
            val a = Math.toRadians((h * 15 - 90).toDouble())
            val major = h % 6 == 0
            val len = if (major) 7f * d else 3.5f * d
            tick.strokeWidth = if (major) 2f * d else 1.4f * d
            tick.color = D.withAlpha(Color.WHITE, if (major) 0.55f else 0.22f)
            c.drawLine(
                cx + (tickR * cos(a)).toFloat(), cy + (tickR * sin(a)).toFloat(),
                cx + ((tickR - len) * cos(a)).toFloat(), cy + ((tickR - len) * sin(a)).toFloat(), tick
            )
        }
        label.textSize = 12f * d
        label.color = D.TEXT3
        val lr = tickR - 22f * d
        for ((h, s) in listOf(0 to "00", 6 to "06", 12 to "12", 18 to "18")) {
            val a = Math.toRadians((h * 15 - 90).toDouble())
            val lfm = label.fontMetrics
            c.drawText(s, cx + (lr * cos(a)).toFloat(), cy + (lr * sin(a)).toFloat() - (lfm.ascent + lfm.descent) / 2f, label)
        }

        // Дуга сна
        val total = ((wake - bed) % 1440f + 1440f) % 1440f
        val sleepStart = norm(bed + fall)
        val sleepSweep = max(0f, total - fall) / 1440f * 360f * reveal
        val fallSweep = min(fall, total) / 1440f * 360f * reveal
        if (fallSweep > 0f) {
            fallP.strokeWidth = 4f * d
            fallP.pathEffect = DashPathEffect(floatArrayOf(2f * d, 6f * d), 0f)
            c.drawArc(oval, angleOf(bed), fallSweep, false, fallP)
        }
        if (sleepSweep > 0f) {
            val frac = (sleepSweep / 360f).coerceIn(0.001f, 0.999f)
            val shader = SweepGradient(cx, cy, intArrayOf(D.LAVENDER_DEEP, D.GOLD, D.GOLD), floatArrayOf(0f, frac, 1f))
            shaderMatrix.setRotate(angleOf(sleepStart), cx, cy)
            shader.setLocalMatrix(shaderMatrix)
            arcGlow.shader = shader
            arcGlow.strokeWidth = ringW + 14f * d
            arcGlow.alpha = 28
            c.drawArc(oval, angleOf(sleepStart), sleepSweep, false, arcGlow)
            arcGlow.strokeWidth = ringW + 4f * d
            arcGlow.alpha = 50
            c.drawArc(oval, angleOf(sleepStart), sleepSweep, false, arcGlow)
            arc.shader = shader
            arc.strokeWidth = ringW - 8f * d
            c.drawArc(oval, angleOf(sleepStart), sleepSweep, false, arc)

            // Границы циклов — «насечки»
            for (k in 1 until cycles) {
                val m = sleepStart + k * 90f
                if ((k * 90f) / 1440f * 360f > sleepSweep) break
                val a = Math.toRadians(angleOf(m).toDouble())
                c.drawCircle(cx + (r * cos(a)).toFloat(), cy + (r * sin(a)).toFloat(), 3f * d, notch)
            }
        }

        // Ручка «лёг» (луна) и «подъём» (солнце)
        if (reveal > 0.3f) {
            val ha = ((reveal - 0.3f) / 0.7f).coerceIn(0f, 1f)
            drawHandle(c, cx, cy, r, bed, false, ringW, ha)
            drawHandle(c, cx, cy, r, norm(bed + total * reveal), true, ringW, ha)
        }

        // Центр: большая надпись ровно по горизонтальной оси круга
        center.typeface = D.font(context, 300)
        center.textSize = 46f * d
        // Не заходим на подписи 18 и 06: ширина — внутри круга подписей с запасом
        val maxW = 2f * (lr - 22f * d)
        val tw = center.measureText(bigLabel)
        if (tw > maxW) center.textSize = center.textSize * maxW / tw
        val fm = center.fontMetrics
        val bigBase = cy - (fm.ascent + fm.descent) / 2f
        center.color = Color.WHITE
        c.drawText(bigLabel, cx, bigBase, center)
        val bigTop = bigBase + fm.ascent * 0.72f

        center.typeface = D.font(context, 700)
        center.textSize = 11f * d
        center.letterSpacing = 0.18f
        center.color = D.TEXT3
        c.drawText(topLabel, cx, bigTop - 14f * d, center)
        center.letterSpacing = 0f
        if (smallLabel.isNotEmpty()) {
            center.typeface = D.font(context, 600)
            center.textSize = 12f * d
            c.drawText(smallLabel, cx, bigBase + 28f * d, center)
        }
    }

    private fun drawHandle(c: Canvas, cx: Float, cy: Float, r: Float, min: Float, isWake: Boolean, ringW: Float, alpha: Float) {
        val a = Math.toRadians(angleOf(min).toDouble())
        val hx = cx + (r * cos(a)).toFloat(); val hy = cy + (r * sin(a)).toFloat()
        val hr = ringW / 2f + (if (isWake) 3f else 0f) * d
        handle.color = if (isWake) D.GOLD else Color.parseColor("#262D63")
        handle.alpha = (alpha * 255).toInt()
        handle.setShadowLayer(if (isWake) 16f * d else 6f * d, 0f, 2f * d, D.withAlpha(if (isWake) D.GOLD else Color.BLACK, 0.6f * alpha))
        c.drawCircle(hx, hy, hr, handle)
        handle.clearShadowLayer()
        icon.alpha = (alpha * 255).toInt()
        if (isWake) {
            icon.color = D.INK; icon.alpha = (alpha * 255).toInt()
            icon.style = Paint.Style.FILL
            c.drawCircle(hx, hy, 4.5f * d, icon)
            icon.style = Paint.Style.STROKE; icon.strokeWidth = 1.8f * d
            for (k in 0 until 8) {
                val ra = k * PI / 4
                c.drawLine(hx + (7.5f * d * cos(ra)).toFloat(), hy + (7.5f * d * sin(ra)).toFloat(),
                    hx + (10.5f * d * cos(ra)).toFloat(), hy + (10.5f * d * sin(ra)).toFloat(), icon)
            }
        } else {
            icon.style = Paint.Style.FILL
            icon.color = D.LAVENDER; icon.alpha = (alpha * 255).toInt()
            val p = Path().apply { addCircle(hx, hy, 8f * d, Path.Direction.CW) }
            val cut = Path().apply { addCircle(hx + 4.5f * d, hy - 3f * d, 7f * d, Path.Direction.CW) }
            p.op(cut, Path.Op.DIFFERENCE)
            c.drawPath(p, icon)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!draggable) return false
        val cx = width / 2f; val cy = height / 2f
        val dx = e.x - cx; val dy = e.y - cy
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val dist = hypot(dx, dy)
                val ringW = 30f * d
                val r = min(cx, cy) - ringW / 2f - 10f * d
                if (dist < r - ringW * 1.6f || dist > r + ringW * 1.4f) return false
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                update(dx, dy)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (dragging) { update(dx, dy); return true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return false
    }

    private fun update(dx: Float, dy: Float) {
        var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat() + 90f
        if (deg < 0) deg += 360f
        val min = ((deg / 360f * 1440f) / 5f).roundToInt() * 5 % 1440
        if (min != lastSnap) {
            lastSnap = min
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onWakeChange?.invoke(min)
        }
    }
}

// ======================================================================
// Волна сна: стилизованная гипнограмма по циклам
// ======================================================================
class CycleWaveView(ctx: Context) : View(ctx) {
    private var cycles = 5
    private var fall = 15
    private var bedText = ""
    private var wakeText = ""
    private var progress = 0f
    private val d = ctx.resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = D.font(ctx, 600) }
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.withAlpha(Color.WHITE, 0.08f); strokeWidth = 1f * d }
    private var anim: ValueAnimator? = null

    fun set(cyc: Int, fallMin: Int, bed: String, wake: String) {
        val changed = cyc != cycles || fallMin != fall
        cycles = cyc; fall = fallMin; bedText = bed; wakeText = wake
        if (changed || progress == 0f) {
            anim?.cancel()
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 900; interpolator = D.EASE_OUT
                addUpdateListener { progress = it.animatedValue as Float; invalidate() }
                start()
            }
        } else invalidate()
    }

    override fun onDraw(c: Canvas) {
        val left = 6f * d; val right = width - 6f * d
        val top = 12f * d; val bottom = height - 26f * d
        val yLight = top + 6f * d; val yDeep = bottom
        val total = fall + cycles * 90f
        fun x(m: Float) = left + (right - left) * m / total

        val path = Path()
        path.moveTo(left, top)
        path.lineTo(x(fall.toFloat()), yLight)
        for (k in 0 until cycles) {
            val depth = if (k == 0) 1f else max(0.32f, 1f - k * 0.2f)
            val steps = 40
            for (s in 1..steps) {
                val t = s / steps.toFloat()
                val lvl = depth * sin(PI * t).toFloat().pow(1.3f)
                path.lineTo(x(fall + (k + t) * 90f), yLight + lvl * (yDeep - yLight))
            }
        }
        val area = Path(path).apply { lineTo(right, yLight); lineTo(left, yLight); close() }

        c.drawLine(left, yLight, right, yLight, base)
        c.save()
        c.clipRect(0f, 0f, left + (right - left) * progress + 2f * d, height.toFloat())
        fill.shader = LinearGradient(0f, yLight, 0f, yDeep,
            D.withAlpha(D.LAVENDER, 0.04f), D.withAlpha(D.LAVENDER_DEEP, 0.32f), Shader.TileMode.CLAMP)
        c.drawPath(area, fill)
        line.shader = LinearGradient(left, 0f, right, 0f, D.LAVENDER, D.GOLD, Shader.TileMode.CLAMP)
        c.drawPath(path, line)
        c.restore()

        // Концы циклов
        for (k in 1..cycles) {
            val px = x(fall + k * 90f)
            if (px > left + (right - left) * progress + 1f) break
            val last = k == cycles
            if (last) {
                dot.color = D.GOLD
                dot.setShadowLayer(10f * d, 0f, 0f, D.GOLD)
                c.drawCircle(px, yLight, 6f * d, dot)
                dot.clearShadowLayer()
            } else {
                dot.color = D.withAlpha(Color.WHITE, 0.55f)
                c.drawCircle(px, yLight, 3f * d, dot)
            }
        }
        txt.textSize = 12f * d
        txt.textAlign = Paint.Align.LEFT
        txt.color = D.TEXT2
        c.drawText(bedText, left, height - 6f * d, txt)
        txt.textAlign = Paint.Align.RIGHT
        txt.color = D.GOLD
        c.drawText(wakeText, right, height - 6f * d, txt)
        txt.textAlign = Paint.Align.CENTER
        txt.color = D.TEXT3
        txt.textSize = 11f * d
        c.drawText("глубокий сон ↓ · лёгкий ↑", (left + right) / 2f, height - 6f * d, txt)
    }
}

// ======================================================================
// Сегментированный переключатель с плавающей подложкой
// ======================================================================
class SegmentedView(ctx: Context, private val labels: List<String>, private val onSelect: (Int) -> Unit) : FrameLayout(ctx) {
    private val indicator = View(ctx)
    private val row = LinearLayout(ctx)
    private val items = ArrayList<TextView>()
    var selected = 0
        private set

    init {
        background = D.glass(ctx, 26f, 0.06f, 0.10f)
        val pad = D.dpi(ctx, 4)
        setPadding(pad, pad, pad, pad)
        indicator.background = D.solid(ctx, D.withAlpha(Color.WHITE, 0.92f), 22f)
        addView(indicator, LayoutParams(0, LayoutParams.MATCH_PARENT))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        labels.forEachIndexed { i, s ->
            val tv = D.text(ctx, s, 15f, 700, D.TEXT2).apply {
                gravity = android.view.Gravity.CENTER
                setOnClickListener {
                    if (selected != i) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        select(i, true); onSelect(i)
                    }
                }
            }
            items.add(tv)
            row.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val w = (width - paddingLeft - paddingRight) / labels.size
            if (indicator.layoutParams.width != w) {
                indicator.layoutParams = LayoutParams(w, LayoutParams.MATCH_PARENT)
                indicator.translationX = (selected * w).toFloat()
            }
        }
    }

    fun select(i: Int, animate: Boolean) {
        selected = i
        val w = (width - paddingLeft - paddingRight) / labels.size
        if (animate) indicator.animate().translationX((i * w).toFloat()).setDuration(380)
            .setInterpolator(OvershootInterpolator(1.1f)).start()
        else indicator.translationX = (i * w).toFloat()
        items.forEachIndexed { k, tv -> tv.setTextColor(if (k == i) D.INK else D.TEXT2) }
    }
}

// ======================================================================
// Дышащая луна
// ======================================================================
class MoonView(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val moon = Paint(Paint.ANTI_ALIAS_FLAG)
    private val crater = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.withAlpha(Color.parseColor("#C9B98F"), 0.35f) }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = min(cx, cy) * 0.42f
        val t = SystemClock.uptimeMillis() / 1000f
        val breath = 0.5f + 0.5f * sin(t * 2f * PI.toFloat() / 5f)   // вдох-выдох 5 секунд
        val gr = r * (1.9f + 0.35f * breath)
        glow.shader = RadialGradient(cx, cy, gr,
            intArrayOf(D.withAlpha(D.MOON, 0.30f + 0.12f * breath), D.withAlpha(D.LAVENDER, 0.08f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, gr, glow)
        moon.shader = RadialGradient(cx - r * 0.3f, cy - r * 0.3f, r * 1.4f,
            Color.parseColor("#FFF6DD"), Color.parseColor("#E9D7A6"), Shader.TileMode.CLAMP)
        val p = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
        val cut = Path().apply { addCircle(cx + r * 0.55f, cy - r * 0.35f, r * 0.88f, Path.Direction.CW) }
        p.op(cut, Path.Op.DIFFERENCE)
        c.drawPath(p, moon)
        c.save(); c.clipPath(p)
        c.drawCircle(cx - r * 0.45f, cy + r * 0.25f, r * 0.13f, crater)
        c.drawCircle(cx - r * 0.2f, cy + r * 0.62f, r * 0.08f, crater)
        c.drawCircle(cx - r * 0.72f, cy - r * 0.15f, r * 0.07f, crater)
        c.restore()
        postInvalidateDelayed(40L)
    }
}

// ======================================================================
// Рассвет для экрана звонка
// ======================================================================
class SunriseView(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val start = SystemClock.uptimeMillis()
    private val bg = Paint()
    private val sun = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ray = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val palettes = arrayOf(
        intArrayOf(0xFF070A22.toInt(), 0xFF181D4D.toInt(), 0xFF35225A.toInt()),
        intArrayOf(0xFF151A4A.toInt(), 0xFF6A2C5E.toInt(), 0xFFD9604A.toInt()),
        intArrayOf(0xFF2B3A8C.toInt(), 0xFFD9735A.toInt(), 0xFFFFB86B.toInt()),
        intArrayOf(0xFF3D5BC4.toInt(), 0xFFF0925E.toInt(), 0xFFFFD58A.toInt())
    )
    /** Сколько секунд длится рассвет (совпадает с нарастанием громкости). */
    var durationSec = 60f

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val p = ((SystemClock.uptimeMillis() - start) / 1000f / durationSec).coerceIn(0f, 1f)
        val e = D.EASE_IN_OUT.getInterpolation(p)
        val seg = e * (palettes.size - 1)
        val i = min(seg.toInt(), palettes.size - 2)
        val t = seg - i
        val cols = IntArray(3) { D.lerpColor(palettes[i][it], palettes[i + 1][it], t) }
        bg.shader = LinearGradient(0f, 0f, 0f, h, cols, floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, bg)

        val now = SystemClock.uptimeMillis() / 1000f
        val sunY = h * (1.08f - 0.36f * e)
        val sr = 74f * d
        val pulse = 0.5f + 0.5f * sin(now * 1.6f)
        val gr = sr * (3.4f + 0.4f * pulse)
        glow.shader = RadialGradient(w / 2f, sunY, gr,
            intArrayOf(D.withAlpha(D.GOLD, 0.55f), D.withAlpha(Color.parseColor("#FF8A5B"), 0.18f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(w / 2f, sunY, gr, glow)

        // Медленно вращающиеся лучи
        ray.strokeWidth = 3f * d
        for (k in 0 until 14) {
            val a = k * (2 * PI / 14) + now * 0.08
            val r1 = sr * 1.35f; val r2 = sr * (1.9f + 0.25f * sin(now * 1.3f + k).toFloat())
            ray.color = D.withAlpha(Color.parseColor("#FFE2A6"), 0.22f * e)
            c.drawLine(w / 2f + (r1 * cos(a)).toFloat(), sunY + (r1 * sin(a)).toFloat(),
                w / 2f + (r2 * cos(a)).toFloat(), sunY + (r2 * sin(a)).toFloat(), ray)
        }
        sun.shader = RadialGradient(w / 2f - sr * 0.25f, sunY - sr * 0.3f, sr * 1.3f,
            Color.parseColor("#FFF4D2"), Color.parseColor("#FFB45E"), Shader.TileMode.CLAMP)
        c.drawCircle(w / 2f, sunY, sr, sun)
        postInvalidateDelayed(33L)
    }
}

// ======================================================================
// «Проведи, чтобы выключить»
// ======================================================================
class SlideToConfirmView(ctx: Context, private val label: String, private val bright: Boolean = false, private val onConfirm: () -> Unit) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val trackP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d; color = D.withAlpha(Color.WHITE, 0.3f) }
    private val knobP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = D.font(ctx, 700) }
    private val chev = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.6f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = D.INK }
    private var knobX = 0f
    private var dragging = false
    private var done = false
    private var downOffset = 0f
    private val rect = RectF()

    private fun pad() = 6f * d
    private fun knobR() = height / 2f - pad()
    private fun maxX() = width - 2 * pad() - 2 * knobR()

    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val w = width.toFloat()
        rect.set(0f, 0f, w, h)
        if (bright) {
            trackP.shader = LinearGradient(0f, 0f, w, 0f, D.LAVENDER, D.GOLD, Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, h / 2f, h / 2f, trackP)
        } else {
            trackP.color = D.withAlpha(Color.WHITE, 0.16f)
            c.drawRoundRect(rect, h / 2f, h / 2f, trackP)
            c.drawRoundRect(rect, h / 2f, h / 2f, strokeP)
        }

        // Текст с бегущим бликом
        val progress = if (maxX() > 0) knobX / maxX() else 0f
        txt.textSize = 16f * d
        val t = (SystemClock.uptimeMillis() % 2200L) / 2200f
        val sx = -w * 0.3f + t * w * 1.6f
        val tc = if (bright) D.INK else Color.WHITE
        txt.shader = LinearGradient(sx - 90f * d, 0f, sx + 90f * d, 0f,
            intArrayOf(D.withAlpha(tc, 0.6f), tc, D.withAlpha(tc, 0.6f)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        txt.alpha = ((1f - progress * 1.6f).coerceIn(0f, 1f) * 255).toInt()
        c.drawText(label, w / 2f + knobR(), h / 2f + 6f * d, txt)

        val kx = pad() + knobR() + knobX
        knobP.setShadowLayer(12f * d, 0f, 3f * d, D.withAlpha(Color.BLACK, 0.3f))
        c.drawCircle(kx, h / 2f, knobR(), knobP)
        knobP.clearShadowLayer()
        val s = 6f * d
        c.drawLine(kx - s * 0.6f, h / 2f - s, kx + s * 0.4f, h / 2f, chev)
        c.drawLine(kx + s * 0.4f, h / 2f, kx - s * 0.6f, h / 2f + s, chev)
        if (!dragging && !done) postInvalidateDelayed(33L)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (done) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val kx = pad() + knobR() + knobX
                if (abs(e.x - kx) > knobR() * 1.5f) return false
                dragging = true; downOffset = e.x - knobX
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                knobX = (e.x - downOffset).coerceIn(0f, maxX()); invalidate(); return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                if (knobX > maxX() * 0.82f) {
                    done = true
                    animateKnob(maxX()) { onConfirm() }
                    performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                } else animateKnob(0f, null)
                return true
            }
        }
        return false
    }

    private fun animateKnob(to: Float, end: (() -> Unit)?) {
        ValueAnimator.ofFloat(knobX, to).apply {
            duration = if (to == 0f) 420 else 180
            interpolator = if (to == 0f) OvershootInterpolator(1.4f) else DecelerateInterpolator()
            addUpdateListener { knobX = it.animatedValue as Float; invalidate() }
            if (end != null) addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { end() }
            })
            start()
        }
    }
}

// ======================================================================
// График движений за ночь
// ======================================================================
class NightChartView(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private var data = IntArray(0)
    private var startAt = 0L
    private var windowStart = 0L
    private var wakeAt = 0L
    private var progress = 0f
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * d; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val win = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.withAlpha(D.GOLD, 0.12f) }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.GOLD; strokeWidth = 1.5f * d; pathEffect = DashPathEffect(floatArrayOf(4f * d, 4f * d), 0f) }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.GOLD }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = D.font(ctx, 600); color = D.TEXT2 }

    fun set(minutes: IntArray, start: Long, winStart: Long, wake: Long) {
        data = minutes; startAt = start; windowStart = winStart; wakeAt = wake
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1400; startDelay = 300; interpolator = D.EASE_OUT
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val left = 4f * d; val right = width - 4f * d
        val top = 8f * d; val bottom = height - 24f * d
        txt.textSize = 12f * d
        if (data.size < 10 || startAt <= 0) {
            txt.textAlign = Paint.Align.CENTER
            c.drawText("График появится, если включить умное окно", width / 2f, height / 2f, txt)
            return
        }
        // Корзины по 5 минут, сглаживание
        val bucket = 5
        val nb = (data.size + bucket - 1) / bucket
        val vals = FloatArray(nb) { b -> (b * bucket until min(data.size, (b + 1) * bucket)).sumOf { data[it] }.toFloat() }
        val sm = FloatArray(nb) { i -> ((if (i > 0) vals[i - 1] else vals[i]) + vals[i] * 2 + (if (i < nb - 1) vals[i + 1] else vals[i])) / 4f }
        val sorted = sm.sorted()
        val peak = max(1f, sorted[(sorted.size * 0.95f).toInt().coerceAtMost(sorted.size - 1)])
        val endAt = startAt + data.size * 60_000L
        val span = max(1L, endAt - startAt).toFloat()
        fun xAt(ms: Long) = left + (right - left) * ((ms - startAt) / span).coerceIn(0f, 1f)

        if (windowStart in startAt..endAt) c.drawRect(xAt(windowStart), top, right, bottom, win)

        val path = Path()
        for (i in 0 until nb) {
            val x = left + (right - left) * i / max(1, nb - 1).toFloat()
            val y = bottom - (bottom - top) * (sm[i] / peak).coerceIn(0f, 1f) * 0.92f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val area = Path(path).apply { lineTo(right, bottom); lineTo(left, bottom); close() }
        c.save()
        c.clipRect(0f, 0f, left + (right - left) * progress, height.toFloat())
        fill.shader = LinearGradient(0f, top, 0f, bottom, D.withAlpha(D.LAVENDER, 0.45f), D.withAlpha(D.LAVENDER, 0.02f), Shader.TileMode.CLAMP)
        c.drawPath(area, fill)
        line.shader = LinearGradient(left, 0f, right, 0f, D.LAVENDER, D.GOLD, Shader.TileMode.CLAMP)
        c.drawPath(path, line)
        c.restore()

        if (wakeAt > 0 && progress > 0.95f) {
            val wx = xAt(wakeAt)
            c.drawLine(wx, top, wx, bottom, mark)
            c.drawCircle(wx, top, 4f * d, dot)
        }
        txt.textAlign = Paint.Align.LEFT
        c.drawText(Fmt.hm(startAt), left, height - 4f * d, txt)
        txt.textAlign = Paint.Align.RIGHT
        c.drawText(Fmt.hm(endAt), right, height - 4f * d, txt)
    }
}

// ======================================================================
// Иконки, нарисованные кодом
// ======================================================================
class IconView(ctx: Context, private val kind: Kind, private val color: Int = Color.WHITE) : View(ctx) {
    enum class Kind { GEAR, CLOSE, CHEVRON, CHECK, BACK, MOON_SMALL, PLAY, PAUSE, SUN, BELL, MIC, WATCH }
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

    override fun onDraw(c: Canvas) {
        p.color = color
        val cx = width / 2f; val cy = height / 2f; val s = min(cx, cy) * 0.55f
        when (kind) {
            Kind.GEAR -> {
                c.drawCircle(cx, cy, s * 0.38f, p)
                val outer = Path()
                val teeth = 8
                for (i in 0 until teeth * 2) {
                    val a = i * PI / teeth
                    val rr = if (i % 2 == 0) s else s * 0.74f
                    val a1 = a - PI / teeth / 2; val a2 = a + PI / teeth / 2
                    val x1 = cx + (rr * cos(a1)).toFloat(); val y1 = cy + (rr * sin(a1)).toFloat()
                    val x2 = cx + (rr * cos(a2)).toFloat(); val y2 = cy + (rr * sin(a2)).toFloat()
                    if (i == 0) outer.moveTo(x1, y1) else outer.lineTo(x1, y1)
                    outer.lineTo(x2, y2)
                }
                outer.close()
                c.drawPath(outer, p)
            }
            Kind.CLOSE -> {
                c.drawLine(cx - s * 0.6f, cy - s * 0.6f, cx + s * 0.6f, cy + s * 0.6f, p)
                c.drawLine(cx + s * 0.6f, cy - s * 0.6f, cx - s * 0.6f, cy + s * 0.6f, p)
            }
            Kind.CHEVRON -> {
                c.drawLine(cx - s * 0.25f, cy - s * 0.55f, cx + s * 0.3f, cy, p)
                c.drawLine(cx + s * 0.3f, cy, cx - s * 0.25f, cy + s * 0.55f, p)
            }
            Kind.BACK -> {
                c.drawLine(cx + s * 0.25f, cy - s * 0.55f, cx - s * 0.3f, cy, p)
                c.drawLine(cx - s * 0.3f, cy, cx + s * 0.25f, cy + s * 0.55f, p)
            }
            Kind.CHECK -> {
                p.strokeWidth = 2.6f * d
                c.drawLine(cx - s * 0.55f, cy, cx - s * 0.12f, cy + s * 0.45f, p)
                c.drawLine(cx - s * 0.12f, cy + s * 0.45f, cx + s * 0.6f, cy - s * 0.4f, p)
            }
            Kind.PLAY -> {
                p.style = Paint.Style.FILL
                val t = Path().apply {
                    moveTo(cx - s * 0.35f, cy - s * 0.55f); lineTo(cx + s * 0.6f, cy); lineTo(cx - s * 0.35f, cy + s * 0.55f); close()
                }
                c.drawPath(t, p)
                p.style = Paint.Style.STROKE
            }
            Kind.PAUSE -> {
                p.style = Paint.Style.FILL
                c.drawRoundRect(RectF(cx - s * 0.5f, cy - s * 0.55f, cx - s * 0.15f, cy + s * 0.55f), 2f * d, 2f * d, p)
                c.drawRoundRect(RectF(cx + s * 0.15f, cy - s * 0.55f, cx + s * 0.5f, cy + s * 0.55f), 2f * d, 2f * d, p)
                p.style = Paint.Style.STROKE
            }
            Kind.BELL -> {
                val b = Path().apply {
                    moveTo(cx - s * 0.6f, cy + s * 0.4f)
                    lineTo(cx + s * 0.6f, cy + s * 0.4f)
                    quadTo(cx + s * 0.42f, cy + s * 0.15f, cx + s * 0.45f, cy - s * 0.1f)
                    quadTo(cx + s * 0.42f, cy - s * 0.7f, cx, cy - s * 0.72f)
                    quadTo(cx - s * 0.42f, cy - s * 0.7f, cx - s * 0.45f, cy - s * 0.1f)
                    quadTo(cx - s * 0.42f, cy + s * 0.15f, cx - s * 0.6f, cy + s * 0.4f)
                    close()
                }
                c.drawPath(b, p)
                c.drawLine(cx - s * 0.15f, cy + s * 0.65f, cx + s * 0.15f, cy + s * 0.65f, p)
            }
            Kind.MIC -> {
                c.drawRoundRect(RectF(cx - s * 0.25f, cy - s * 0.75f, cx + s * 0.25f, cy + s * 0.15f), s * 0.25f, s * 0.25f, p)
                c.drawArc(RectF(cx - s * 0.5f, cy - s * 0.4f, cx + s * 0.5f, cy + s * 0.45f), 0f, 180f, false, p)
                c.drawLine(cx, cy + s * 0.45f, cx, cy + s * 0.75f, p)
            }
            Kind.WATCH -> {
                c.drawRoundRect(RectF(cx - s * 0.42f, cy - s * 0.42f, cx + s * 0.42f, cy + s * 0.42f), s * 0.16f, s * 0.16f, p)
                c.drawLine(cx - s * 0.22f, cy - s * 0.42f, cx - s * 0.22f, cy - s * 0.8f, p)
                c.drawLine(cx + s * 0.22f, cy - s * 0.42f, cx + s * 0.22f, cy - s * 0.8f, p)
                c.drawLine(cx - s * 0.22f, cy + s * 0.42f, cx - s * 0.22f, cy + s * 0.8f, p)
                c.drawLine(cx + s * 0.22f, cy + s * 0.42f, cx + s * 0.22f, cy + s * 0.8f, p)
                c.drawLine(cx, cy, cx, cy - s * 0.2f, p)
                c.drawLine(cx, cy, cx + s * 0.15f, cy + s * 0.1f, p)
            }
            Kind.SUN -> {
                p.style = Paint.Style.FILL
                c.drawCircle(cx, cy, s * 0.36f, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.8f * d
                for (k in 0 until 8) {
                    val a = k * PI / 4
                    c.drawLine(cx + (s * 0.58f * cos(a)).toFloat(), cy + (s * 0.58f * sin(a)).toFloat(),
                        cx + (s * 0.85f * cos(a)).toFloat(), cy + (s * 0.85f * sin(a)).toFloat(), p)
                }
                p.strokeWidth = 2f * d
            }
            Kind.MOON_SMALL -> {
                p.style = Paint.Style.FILL
                val m = Path().apply { addCircle(cx, cy, s * 0.8f, Path.Direction.CW) }
                val cut = Path().apply { addCircle(cx + s * 0.45f, cy - s * 0.3f, s * 0.7f, Path.Direction.CW) }
                m.op(cut, Path.Op.DIFFERENCE)
                c.drawPath(m, p)
                p.style = Paint.Style.STROKE
            }
        }
    }
}

// ======================================================================
// Смайлик для оценки утра: mood -1, 0, 1
// ======================================================================
class FaceView(ctx: Context, private val mood: Int) : View(ctx) {
    var chosen = false
        set(v) { field = v; invalidate() }
    private val d = ctx.resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.4f * d; strokeCap = Paint.Cap.ROUND }
    private val eye = Paint(Paint.ANTI_ALIAS_FLAG)
    private val oval = RectF()

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = min(cx, cy) - 3f * d
        bg.color = if (chosen) D.GOLD else D.withAlpha(Color.WHITE, 0.09f)
        c.drawCircle(cx, cy, r, bg)
        if (!chosen) {
            stroke.color = D.withAlpha(Color.WHITE, 0.18f); stroke.strokeWidth = 1f * d
            c.drawCircle(cx, cy, r, stroke)
        }
        val ink = if (chosen) D.INK else Color.WHITE
        eye.color = ink
        c.drawCircle(cx - r * 0.3f, cy - r * 0.18f, r * 0.08f, eye)
        c.drawCircle(cx + r * 0.3f, cy - r * 0.18f, r * 0.08f, eye)
        stroke.color = ink; stroke.strokeWidth = 2.4f * d
        when (mood) {
            1 -> { oval.set(cx - r * 0.38f, cy - r * 0.15f, cx + r * 0.38f, cy + r * 0.45f); c.drawArc(oval, 20f, 140f, false, stroke) }
            0 -> c.drawLine(cx - r * 0.3f, cy + r * 0.3f, cx + r * 0.3f, cy + r * 0.3f, stroke)
            else -> { oval.set(cx - r * 0.34f, cy + r * 0.22f, cx + r * 0.34f, cy + r * 0.72f); c.drawArc(oval, 200f, 140f, false, stroke) }
        }
    }
}


// ======================================================================
// Храп по времени: столбики по 5 минут
// ======================================================================
class SnoreTimelineView(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private var data = IntArray(0)
    private var startAt = 0L
    private var progress = 0f
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.CORAL }
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.withAlpha(Color.WHITE, 0.08f) }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = D.font(ctx, 600); color = D.TEXT3 }
    private val r = RectF()

    fun set(snore: IntArray, start: Long, totalMinutes: Int) {
        data = if (snore.size >= totalMinutes) snore else snore.copyOf(maxOf(totalMinutes, snore.size))
        startAt = start
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000; startDelay = 200; interpolator = D.EASE_OUT
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val left = 2f * d; val right = width - 2f * d
        val top = 4f * d; val bottom = height - 20f * d
        c.drawRect(left, bottom - 1f * d, right, bottom, base)
        if (data.isEmpty()) return
        val nb = (data.size + 4) / 5
        val vals = IntArray(nb) { b -> (b * 5 until minOf(data.size, b * 5 + 5)).sumOf { data[it] } }
        val mx = maxOf(4, vals.maxOrNull() ?: 0).toFloat()
        val slot = (right - left) / nb
        val bw = maxOf(1.5f * d, slot * 0.7f)
        for (i in 0 until nb) {
            if (vals[i] == 0) continue
            val cx = left + slot * (i + 0.5f)
            val h = (bottom - top) * (vals[i] / mx).coerceIn(0.08f, 1f) * progress
            r.set(cx - bw / 2, bottom - h, cx + bw / 2, bottom)
            c.drawRoundRect(r, bw / 2, bw / 2, bar)
        }
        txt.textSize = 11f * d
        txt.textAlign = Paint.Align.LEFT
        c.drawText(Fmt.hm(startAt), left, height - 4f * d, txt)
        txt.textAlign = Paint.Align.RIGHT
        c.drawText(Fmt.hm(startAt + data.size * 60_000L), right, height - 4f * d, txt)
    }
}

// ======================================================================
// Мини-волна аудиоклипа с прогрессом воспроизведения
// ======================================================================
class WaveformView(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private var env = FloatArray(0)
    var progress = 0f
        set(v) { field = v; invalidate() }
    private val on = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.CORAL; strokeCap = Paint.Cap.ROUND }
    private val off = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = D.withAlpha(Color.WHITE, 0.25f); strokeCap = Paint.Cap.ROUND }

    fun set(e: FloatArray) { env = e; invalidate() }

    override fun onDraw(c: Canvas) {
        if (env.isEmpty()) return
        val step = width.toFloat() / env.size
        val sw = maxOf(1.5f * d, step * 0.55f)
        on.strokeWidth = sw; off.strokeWidth = sw
        val cy = height / 2f
        for (i in env.indices) {
            val x = step * (i + 0.5f)
            val h = maxOf(1.5f * d, env[i] * (height / 2f - 2f * d))
            c.drawLine(x, cy - h, x, cy + h, if (i / env.size.toFloat() <= progress) on else off)
        }
    }
}

// ======================================================================
// Шторка, которую можно смахнуть вниз
// ======================================================================
class SheetPanel(
    ctx: Context,
    private val onDrag: (Float) -> Unit,
    private val onDismiss: () -> Unit,
    private val onSettle: () -> Unit
) : LinearLayout(ctx) {
    var scroll: android.widget.ScrollView? = null
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
    private val density = ctx.resources.displayMetrics.density
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var tracker: android.view.VelocityTracker? = null

    init { orientation = VERTICAL }

    private fun canStartDrag(dx: Float, dy: Float) =
        dy > slop && dy > abs(dx) * 1.2f && scroll?.canScrollVertically(-1) != true

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; dragging = false
                tracker?.recycle()
                tracker = android.view.VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(e)
                if (canStartDrag(e.rawX - downX, e.rawY - downY)) {
                    dragging = true
                    downY = e.rawY
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        tracker?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) {
                    if (canStartDrag(e.rawX - downX, e.rawY - downY)) { dragging = true; downY = e.rawY } else return true
                }
                val ty = max(0f, e.rawY - downY)
                translationY = ty
                onDrag(if (height > 0) ty / height else 0f)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val vt = tracker
                vt?.computeCurrentVelocity(1000)
                val v = vt?.yVelocity ?: 0f
                vt?.recycle(); tracker = null
                if (dragging && (translationY > height * 0.25f || v > 1100f * density)) {
                    onDismiss()
                } else {
                    animate().translationY(0f).setDuration(260).setInterpolator(OvershootInterpolator(0.8f)).start()
                    onSettle()
                }
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(e)
    }
}


// ======================================================================
// Тёмный экран звонка: почти чёрный, с едва заметным тёплым свечением снизу
// ======================================================================
class DarkDawnView(ctx: Context) : View(ctx) {
    private val start = SystemClock.uptimeMillis()
    var durationSec = 60f
    private val bg = Paint()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val p = ((SystemClock.uptimeMillis() - start) / 1000f / durationSec).coerceIn(0f, 1f)
        bg.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(Color.BLACK, Color.parseColor("#05060F"), Color.parseColor("#0C0A1A")),
            floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, bg)
        val t = SystemClock.uptimeMillis() / 1000f
        val breath = 0.5f + 0.5f * sin(t * 1.2f)
        val a = 0.06f + 0.14f * D.EASE_IN_OUT.getInterpolation(p) + 0.03f * breath
        glow.shader = RadialGradient(w / 2f, h * 1.05f, w * 0.95f,
            intArrayOf(D.withAlpha(Color.parseColor("#FF9A55"), a), D.withAlpha(Color.parseColor("#7A3E6B"), a * 0.4f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, h * 0.3f, w, h, glow)
        postInvalidateDelayed(50L)
    }
}
