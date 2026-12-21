package app.bioritm

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Экран звонка: «рассвет» поверх экрана блокировки, выключение свайпом. */
class AlarmActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private val tick = object : Runnable {
        override fun run() {
            clock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            date.text = SimpleDateFormat("EEEE, d MMMM", Locale("ru")).format(Date()).replaceFirstChar { it.uppercase() }
            handler.postDelayed(this, 5_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT < 35) {
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.TRANSPARENT
        }

        if (!RingService.isRinging) { finish(); return }
        RingService.onStopped = { runOnUiThread { finishWithFade() } }

        val prefs = Prefs(this)
        val root = FrameLayout(this)
        val dawn = DarkDawnView(this).apply { durationSec = prefs.rampSec.coerceAtLeast(20).toFloat() }
        root.addView(dawn, FrameLayout.LayoutParams(-1, -1))
        // Не слепим: экран включается приглушённым и чуть светлеет вместе с нарастанием
        setBrightness(0.06f)
        val rampMs = prefs.rampSec.coerceAtLeast(20) * 1000L
        val t0 = System.currentTimeMillis()
        handler.post(object : Runnable {
            override fun run() {
                val f = ((System.currentTimeMillis() - t0).toFloat() / rampMs).coerceIn(0f, 1f)
                setBrightness(0.06f + 0.22f * f)
                if (f < 1f) handler.postDelayed(this, 2_000L)
            }
        })

        val col = D.vertical(this).apply { gravity = Gravity.CENTER_HORIZONTAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        val greeting = D.text(this,
            if (prefs.smartTriggered) "Лёгкий сон — лучший момент проснуться" else "Доброе утро",
            17f, 600, D.withAlpha(Color.WHITE, 0.5f)).apply { gravity = Gravity.CENTER }
        clock = D.text(this, "", 96f, 200, D.withAlpha(Color.WHITE, 0.72f)).apply { gravity = Gravity.CENTER }
        date = D.text(this, "", 16f, 500, D.withAlpha(Color.WHITE, 0.42f)).apply { gravity = Gravity.CENTER }

        val spacer = View(this)
        val snooze = D.ghostButton(this, "Отложить · ${prefs.snoozeMin} мин") {
            RingService.send(this, RingService.ACTION_SNOOZE)
            finishWithFade()
        }.apply {
            background = D.glass(this@AlarmActivity, 28f, 0.06f, 0.14f)
            setTextColor(D.withAlpha(Color.WHITE, 0.7f))
            textSize = 16f
        }
        val slider = SlideToConfirmView(this, "Проведи, чтобы выключить", bright = true) {
            RingService.send(this, RingService.ACTION_DISMISS)
            finishWithFade()
        }

        col.addView(View(this), LinearLayout.LayoutParams(1, D.dpi(this, 96)))
        col.addView(greeting, D.lp(-1, -2))
        col.addView(clock, D.lp(-1, -2, D.dpi(this, 10)))
        col.addView(date, D.lp(-1, -2, D.dpi(this, 6)))
        col.addView(spacer, LinearLayout.LayoutParams(1, 0, 1f))
        col.addView(snooze, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        col.addView(slider, LinearLayout.LayoutParams(-1, D.dpi(this, 72)).apply {
            topMargin = D.dpi(this@AlarmActivity, 18)
            leftMargin = D.dpi(this@AlarmActivity, 24); rightMargin = D.dpi(this@AlarmActivity, 24)
        })

        root.setOnApplyWindowInsetsListener { _, insets ->
            val bottom = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.systemBars()).bottom
            else { @Suppress("DEPRECATION") insets.systemWindowInsetBottom }
            col.setPadding(0, 0, 0, bottom + D.dpi(this, 32))
            insets
        }
        setContentView(root)
        handler.post(tick)
        D.staggerIn(this, listOf(greeting, clock, date, snooze, slider), 200L, 90L)
    }

    private fun setBrightness(v: Float) {
        val lp = window.attributes
        lp.screenBrightness = v
        window.attributes = lp
    }

    private fun finishWithFade() {
        window.decorView.animate().alpha(0f).setDuration(350).withEndAction { finish() }.start()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        RingService.onStopped = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // «Назад» не выключает будильник
    }
}
