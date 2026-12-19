package app.bioritm

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Небольшой набор элементов интерфейса без лишних библиотек. */
object Ui {
    val BG = Color.parseColor("#0F1220")
    val CARD = Color.parseColor("#1A1F33")
    val CARD2 = Color.parseColor("#252B45")
    val ACCENT = Color.parseColor("#9DB2FF")
    val WARM = Color.parseColor("#FFD27A")
    val TEXT2 = Color.parseColor("#A0A8C0")
    val DANGER = Color.parseColor("#FF8A8A")

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun rounded(color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = radius }

    fun pressable(ctx: Context, color: Int, radiusDp: Int): RippleDrawable {
        val r = dp(ctx, radiusDp).toFloat()
        return RippleDrawable(
            ColorStateList.valueOf(Color.argb(60, 255, 255, 255)),
            rounded(color, r), rounded(Color.WHITE, r)
        )
    }

    fun card(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD, dp(ctx, 20).toFloat())
        val p = dp(ctx, 18)
        setPadding(p, p, p, p)
    }

    fun cardParams(ctx: Context) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(ctx, 14) }

    fun title(ctx: Context, s: String) = TextView(ctx).apply {
        text = s
        setTextColor(Color.WHITE)
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
    }

    fun text(ctx: Context, s: String, color: Int = TEXT2, size: Float = 14f) = TextView(ctx).apply {
        text = s
        setTextColor(color)
        textSize = size
        setLineSpacing(0f, 1.15f)
    }

    fun bigButton(ctx: Context, label: String, bg: Int, fg: Int, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        setTextColor(fg)
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = pressable(ctx, bg, 20)
        isClickable = true
        setOnClickListener { onClick() }
    }

    fun button(ctx: Context, label: String, bg: Int = CARD2, fg: Int = Color.WHITE, onClick: () -> Unit) =
        TextView(ctx).apply {
            text = label
            setTextColor(fg)
            textSize = 15f
            gravity = Gravity.CENTER
            val ph = dp(ctx, 16); val pv = dp(ctx, 12)
            setPadding(ph, pv, ph, pv)
            background = pressable(ctx, bg, 14)
            isClickable = true
            setOnClickListener { onClick() }
        }

    fun spacer(ctx: Context, h: Int) = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(-1, dp(ctx, h))
    }
}
