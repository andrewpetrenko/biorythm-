package app.bioritm

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Экран звонка: показывается поверх экрана блокировки и включает экран. */
class AlarmActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var clock: TextView
    private val tick = object : Runnable {
        override fun run() {
            clock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            handler.postDelayed(this, 5_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (!RingService.isRinging) { finish(); return }
        RingService.onStopped = { runOnUiThread { finish() } }

        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.BG)
            setPadding(dp(32), dp(48), dp(32), dp(48))
        }

        val hello = TextView(this).apply {
            text = if (Prefs(this@AlarmActivity).smartTriggered) "Лёгкий сон — лучший момент" else "Доброе утро"
            setTextColor(Ui.TEXT2)
            textSize = 20f
            gravity = Gravity.CENTER
        }
        clock = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 84f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }
        root.addView(hello)
        root.addView(clock)

        val dismiss = Ui.bigButton(this, "Выключить", Ui.ACCENT, Color.parseColor("#0F1220")) {
            RingService.send(this, RingService.ACTION_DISMISS)
            finish()
        }
        val snooze = Ui.bigButton(this, "Отложить на ${AlarmScheduler.SNOOZE_MIN} мин", Ui.CARD, Color.WHITE) {
            RingService.send(this, RingService.ACTION_SNOOZE)
            finish()
        }
        root.addView(dismiss, LinearLayout.LayoutParams(-1, dp(72)).apply { topMargin = dp(64) })
        root.addView(snooze, LinearLayout.LayoutParams(-1, dp(64)).apply { topMargin = dp(16) })

        setContentView(root)
        handler.post(tick)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        RingService.onStopped = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // Назад не выключает будильник — только кнопки
    }
}
