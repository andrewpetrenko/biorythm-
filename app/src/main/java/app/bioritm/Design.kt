package app.bioritm

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import android.widget.TextView

/** Дизайн-система: цвета, шрифт Manrope, стекло, анимации. */
object D {
    // Палитра «ночь»
    val NIGHT_TOP = Color.parseColor("#060818")
    val NIGHT_MID = Color.parseColor("#0E1433")
    val NIGHT_BOT = Color.parseColor("#231A47")
    // Палитра «рассвет» (для утреннего экрана)
    val DAWN_TOP = Color.parseColor("#1B1F4D")
    val DAWN_MID = Color.parseColor("#6B3A6E")
    val DAWN_BOT = Color.parseColor("#E58A5C")

    val LAVENDER = Color.parseColor("#A7B4FF")
    val LAVENDER_DEEP = Color.parseColor("#7F8CFF")
    val GOLD = Color.parseColor("#FFC86E")
    val MOON = Color.parseColor("#F5E9C8")
    val TEXT = Color.WHITE
    val TEXT2 = Color.parseColor("#C9CFE4")
    val TEXT3 = Color.parseColor("#99A1C2")
    val DANGER = Color.parseColor("#FF8F8F")
    val SUCCESS = Color.parseColor("#8FE3B5")
    val CORAL = Color.parseColor("#FF9F7A")
    val INK = Color.parseColor("#0B0F26")

    /** Плавное «выразительное» замедление, как в Material 3. */
    val EASE_OUT = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
    val EASE_IN_OUT = PathInterpolator(0.4f, 0f, 0.2f, 1f)

    private val fonts = HashMap<Int, Typeface>()

    fun font(ctx: Context, weight: Int): Typeface = fonts.getOrPut(weight) {
        try {
            Typeface.Builder(ctx.assets, "fonts/Manrope.ttf")
                .setFontVariationSettings("'wght' $weight")
                .build() ?: Typeface.DEFAULT
        } catch (e: Exception) {
            Typeface.DEFAULT
        }
    }

    fun dp(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.density
    fun dpi(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    fun lerpColor(a: Int, b: Int, t: Float): Int {
        val tt = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * tt).toInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * tt).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * tt).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * tt).toInt()
        )
    }

    fun withAlpha(c: Int, a: Float) = Color.argb((a * 255).toInt().coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))

    /** Стеклянная поверхность: полупрозрачная заливка и тонкая светлая обводка. */
    fun glass(ctx: Context, radiusDp: Float = 24f, fill: Float = 0.07f, stroke: Float = 0.12f): GradientDrawable =
        GradientDrawable().apply {
            setColor(withAlpha(Color.WHITE, fill))
            cornerRadius = dp(ctx, radiusDp)
            setStroke(dpi(ctx, 1).coerceAtLeast(1), withAlpha(Color.WHITE, stroke))
        }

    fun solid(ctx: Context, color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = dp(ctx, radiusDp) }

    fun gradientPill(ctx: Context, c1: Int, c2: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(c1, c2)).apply {
            cornerRadius = dp(ctx, radiusDp)
        }

    fun text(ctx: Context, s: CharSequence, sizeSp: Float, weight: Int = 500, color: Int = TEXT): TextView =
        TextView(ctx).apply {
            text = s
            textSize = sizeSp
            typeface = font(ctx, weight)
            setTextColor(color)
            includeFontPadding = false
            setLineSpacing(0f, 1.18f)
        }

    /** Пружинящее нажатие для любых кнопок. */
    @SuppressLint("ClickableViewAccessibility")
    fun pressable(v: View, scale: Float = 0.96f) {
        v.isClickable = true
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(scale).scaleY(scale).setDuration(120).setInterpolator(EASE_OUT).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).start()
            }
            false
        }
    }

    fun primaryButton(ctx: Context, label: String, onClick: () -> Unit): TextView = TextView(ctx).apply {
        text = label
        textSize = 17f
        typeface = font(ctx, 700)
        setTextColor(INK)
        gravity = Gravity.CENTER
        background = gradientPill(ctx, LAVENDER, GOLD, 30f)
        elevation = dp(ctx, 8f)
        pressable(this)
        setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK); onClick() }
    }

    fun ghostButton(ctx: Context, label: String, color: Int = TEXT, onClick: () -> Unit): TextView = TextView(ctx).apply {
        text = label
        textSize = 15f
        typeface = font(ctx, 600)
        setTextColor(color)
        gravity = Gravity.CENTER
        val ph = dpi(ctx, 20); val pv = dpi(ctx, 14)
        setPadding(ph, pv, ph, pv)
        background = glass(ctx, 26f, 0.08f, 0.14f)
        pressable(this)
        setOnClickListener { onClick() }
    }

    fun chip(ctx: Context, label: CharSequence, selected: Boolean, onClick: () -> Unit): TextView = TextView(ctx).apply {
        text = label
        textSize = 14f
        typeface = font(ctx, if (selected) 700 else 600)
        setTextColor(if (selected) INK else TEXT)
        gravity = Gravity.CENTER
        val ph = dpi(ctx, 14); val pv = dpi(ctx, 11)
        setPadding(ph, pv, ph, pv)
        background = if (selected) solid(ctx, LAVENDER, 18f) else glass(ctx, 18f, 0.06f, 0.12f)
        pressable(this)
        setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); onClick() }
    }

    fun vertical(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    fun horizontal(ctx: Context) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun lp(w: Int, h: Int, top: Int = 0) = LinearLayout.LayoutParams(w, h).apply { topMargin = top }

    /** Элементы экрана появляются по очереди, поднимаясь снизу. */
    fun staggerIn(ctx: Context, views: List<View>, startDelay: Long = 60L, step: Long = 55L) {
        val dy = dp(ctx, 22f)
        views.forEachIndexed { i, v ->
            v.alpha = 0f
            v.translationY = dy
            v.animate().alpha(1f).translationY(0f)
                .setStartDelay(startDelay + i * step)
                .setDuration(620)
                .setInterpolator(EASE_OUT)
                .start()
        }
    }

    fun loop(durationMs: Long, update: (Float) -> Unit): ValueAnimator =
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { update(it.animatedValue as Float) }
            start()
        }
}

/** Русские склонения и форматирование времени. */
object Fmt {
    fun plural(n: Int, one: String, few: String, many: String): String {
        val m10 = n % 10; val m100 = n % 100
        return when {
            m10 == 1 && m100 != 11 -> one
            m10 in 2..4 && m100 !in 12..14 -> few
            else -> many
        }
    }

    fun cycles(n: Int) = "$n ${plural(n, "цикл", "цикла", "циклов")}"

    fun duration(min: Int): String {
        val h = min / 60; val m = min % 60
        return when {
            h == 0 -> "$m мин"
            m == 0 -> "$h ч"
            else -> "$h ч $m мин"
        }
    }

    fun hm(ms: Long): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ms))

    fun hmMin(minOfDay: Int): String {
        val m = ((minOfDay % 1440) + 1440) % 1440
        return String.format(java.util.Locale.US, "%02d:%02d", m / 60, m % 60)
    }

    fun minOfDay(ms: Long): Int {
        val c = java.util.Calendar.getInstance().apply { timeInMillis = ms }
        return c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
    }
}
