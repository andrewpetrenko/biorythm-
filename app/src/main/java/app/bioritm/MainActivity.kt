package app.bioritm

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    companion object {
        const val FALL_ASLEEP_MIN = 15
        const val CYCLE_MIN = 90
        private val WINDOWS = intArrayOf(0, 15, 20, 30)
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private lateinit var prefs: Prefs
    private val refresh = object : Runnable {
        override fun run() { render(); handler.postDelayed(this, 30_000L) }
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Notifs.ensureChannels(this)

        window.decorView.setBackgroundColor(Ui.BG)
        if (Build.VERSION.SDK_INT < 35) {
            @Suppress("DEPRECATION")
            window.statusBarColor = Ui.BG
            @Suppress("DEPRECATION")
            window.navigationBarColor = Ui.BG
        }

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Ui.BG)
            addView(content)
        }
        scroll.setOnApplyWindowInsetsListener { _, insets ->
            val top: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars())
                top = i.top; bottom = i.bottom
            } else {
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
            }
            content.setPadding(dp(18), top + dp(12), dp(18), bottom + dp(24))
            insets
        }
        setContentView(scroll)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    // ---------- форматирование ----------

    private fun hm(ms: Long) = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    private fun plural(n: Int, one: String, few: String, many: String): String {
        val m10 = n % 10; val m100 = n % 100
        return when {
            m10 == 1 && m100 != 11 -> one
            m10 in 2..4 && m100 !in 12..14 -> few
            else -> many
        }
    }

    private fun cycles(n: Int) = "$n ${plural(n, "цикл", "цикла", "циклов")}"

    private fun duration(min: Int): String {
        val h = min / 60; val m = min % 60
        return when {
            h == 0 -> "$m мин"
            m == 0 -> "$h ч"
            else -> "$h ч $m мин"
        }
    }

    private fun dayLabel(ms: Long): String {
        val a = Calendar.getInstance()
        val b = Calendar.getInstance().apply { timeInMillis = ms }
        return if (a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR) && a.get(Calendar.YEAR) == b.get(Calendar.YEAR))
            "сегодня" else "завтра"
    }

    private fun floorToMinute(ms: Long) = ms - ms % 60_000L

    /** Ближайшее наступление времени (минуты от полуночи). */
    private fun nextOccurrence(minutesOfDay: Int): Long {
        val c = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, minutesOfDay / 60)
            set(Calendar.MINUTE, minutesOfDay % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= System.currentTimeMillis() + 60_000L) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    // ---------- интерфейс ----------

    private fun render() {
        content.removeAllViews()

        content.addView(TextView(this).apply {
            text = "Биоритм"
            setTextColor(Color.WHITE)
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
        })
        content.addView(Ui.text(this, "Будильник по циклам сна", Ui.TEXT2, 15f))

        addStatusCard()
        addPermissionsCard()
        addWindowCard()
        addNowCard()
        addTargetCard()
        addTestCard()
    }

    private fun addStatusCard() {
        val card = Ui.card(this)
        val next = prefs.nextFireAt
        if (next > System.currentTimeMillis() - 60_000L && next > 0) {
            card.addView(Ui.text(this, "Будильник ${dayLabel(next)}", Ui.TEXT2, 14f))
            card.addView(TextView(this).apply {
                text = hm(next)
                setTextColor(Color.WHITE)
                textSize = 44f
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            })
            val sub = when {
                prefs.snoozed -> "Отложен на ${AlarmScheduler.SNOOZE_MIN} мин"
                prefs.activeWindowMin > 0 -> {
                    val start = prefs.wakeAt - prefs.activeWindowMin * 60_000L
                    val tracking = if (SleepTrackService.running) "слежу за сном" else "слежение не идёт — зазвонит в ${hm(prefs.wakeAt)}"
                    "Умное окно ${hm(start)}–${hm(prefs.wakeAt)} · $tracking"
                }
                else -> "Обычный будильник"
            }
            card.addView(Ui.text(this, sub, Ui.ACCENT, 14f))
            card.addView(Ui.spacer(this, 12))
            card.addView(Ui.button(this, "Отменить будильник", fg = Ui.DANGER) {
                AlarmScheduler.cancel(this)
                toast("Будильник отменён")
                render()
            }, LinearLayout.LayoutParams(-2, -2))
        } else {
            card.addView(Ui.title(this, "Будильник не поставлен"))
            card.addView(Ui.text(this, "Выбери время ниже — по циклам или к нужному часу."))
        }
        content.addView(card, Ui.cardParams(this))
    }

    private fun addPermissionsCard() {
        data class Item(val label: String, val required: Boolean, val action: () -> Unit)
        val items = ArrayList<Item>()
        val pkg = Uri.parse("package:$packageName")

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            items.add(Item("Разрешить уведомления", true) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            })
        }
        if (Build.VERSION.SDK_INT >= 34 && !getSystemService(NotificationManager::class.java).canUseFullScreenIntent()) {
            items.add(Item("Разрешить показ поверх блокировки", true) {
                openSettings(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg))
            })
        }
        if (!AlarmScheduler.canSchedule(this)) {
            items.add(Item("Разрешить точные будильники", true) {
                if (Build.VERSION.SDK_INT >= 31) openSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg))
            })
        }
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            items.add(Item("Батарея: без ограничений (для умного окна)", false) {
                @Suppress("BatteryLife")
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)
                if (!openSettings(i)) openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            })
        }
        if (items.isEmpty()) return

        val card = Ui.card(this)
        val needRequired = items.any { it.required }
        card.addView(Ui.title(this, if (needRequired) "Нужны разрешения" else "Рекомендуется"))
        card.addView(Ui.text(this,
            if (needRequired) "Без них будильник может не показаться поверх экрана блокировки."
            else "Чтобы система точно не мешала слежению за сном ночью."))
        for (it in items) {
            card.addView(Ui.spacer(this, 10))
            card.addView(
                Ui.button(this, it.label, if (it.required) Ui.ACCENT else Ui.CARD2,
                    if (it.required) Ui.BG else Color.WHITE, it.action),
                LinearLayout.LayoutParams(-1, -2)
            )
        }
        content.addView(card, Ui.cardParams(this))
    }

    private fun openSettings(i: Intent): Boolean = try {
        startActivity(i); true
    } catch (e: Exception) {
        false
    }

    private fun addWindowCard() {
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Умное окно"))
        card.addView(Ui.text(this,
            "Положи телефон на кровать. За N минут до времени подъёма приложение ловит лёгкий сон по движениям и будит в этот момент. Не поймало — разбудит ровно в срок."))
        card.addView(Ui.spacer(this, 12))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((idx, w) in WINDOWS.withIndex()) {
            val selected = prefs.windowSetting == w
            val b = Ui.button(this, if (w == 0) "Выкл" else "$w мин",
                if (selected) Ui.ACCENT else Ui.CARD2,
                if (selected) Ui.BG else Color.WHITE) {
                prefs.windowSetting = w
                render()
            }
            row.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { if (idx > 0) leftMargin = dp(8) })
        }
        card.addView(row)
        content.addView(card, Ui.cardParams(this))
    }

    private fun addNowCard() {
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Ложусь сейчас"))
        card.addView(Ui.text(this, "Засыпание ≈ $FALL_ASLEEP_MIN мин, цикл ≈ $CYCLE_MIN мин. Проснуться в конце цикла:"))
        val base = System.currentTimeMillis() + FALL_ASLEEP_MIN * 60_000L
        for (n in intArrayOf(6, 5, 4, 3)) {
            val wake = floorToMinute(base + n * CYCLE_MIN * 60_000L)
            card.addView(Ui.spacer(this, 10))
            card.addView(optionRow(hm(wake), "${cycles(n)} · ${duration(n * CYCLE_MIN)} сна", n >= 5) {
                setAlarm(wake)
            })
        }
        content.addView(card, Ui.cardParams(this))
    }

    private fun optionRow(time: String, caption: String, recommended: Boolean, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.pressable(this@MainActivity, Ui.CARD2, 14)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            setOnClickListener { onClick() }
            addView(TextView(this@MainActivity).apply {
                text = time
                setTextColor(Color.WHITE)
                textSize = 24f
                typeface = Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(dp(92), -2))
            addView(Ui.text(this@MainActivity, caption, Ui.TEXT2, 14f), LinearLayout.LayoutParams(0, -2, 1f))
            if (recommended) addView(Ui.text(this@MainActivity, "★", Ui.WARM, 18f))
        }
    }

    private fun addTargetCard() {
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Нужно встать к"))
        val target = prefs.targetMinutes
        val wake = nextOccurrence(target)
        card.addView(Ui.spacer(this, 8))
        card.addView(TextView(this).apply {
            text = hm(wake)
            setTextColor(Ui.ACCENT)
            textSize = 44f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            isClickable = true
            setOnClickListener {
                TimePickerDialog(this@MainActivity, { _, h, m ->
                    prefs.targetMinutes = h * 60 + m
                    render()
                }, target / 60, target % 60, true).show()
            }
        })
        card.addView(Ui.text(this, "Нажми на время, чтобы изменить. Лечь лучше в:"))
        val now = System.currentTimeMillis()
        val lines = StringBuilder()
        for (n in intArrayOf(6, 5, 4)) {
            val bed = wake - (n * CYCLE_MIN + FALL_ASLEEP_MIN) * 60_000L
            if (bed > now - 5 * 60_000L) lines.append("${hm(bed)} — ${cycles(n)}, ${duration(n * CYCLE_MIN)}\n")
        }
        if (lines.isEmpty()) lines.append("Уже поздно для полных 4 циклов — ложись как можно скорее.\n")
        card.addView(Ui.text(this, lines.toString().trimEnd(), Color.WHITE, 16f).apply { setPadding(0, dp(6), 0, dp(12)) })
        val w = prefs.windowSetting
        val label = if (w > 0) "Поставить (окно ${hm(wake - w * 60_000L)}–${hm(wake)})" else "Поставить на ${hm(wake)}"
        card.addView(Ui.bigButton(this, label, Ui.ACCENT, Ui.BG) { setAlarm(wake) }, LinearLayout.LayoutParams(-1, dp(56)))
        content.addView(card, Ui.cardParams(this))
    }

    private fun addTestCard() {
        val card = Ui.card(this)
        card.addView(Ui.title(this, "Проверка"))
        card.addView(Ui.text(this, "Поставь тест, заблокируй экран и подожди — так убедишься, что звонок появляется поверх блокировки."))
        card.addView(Ui.spacer(this, 10))
        card.addView(Ui.button(this, "Тестовый звонок через 15 секунд") {
            val run = {
                if (AlarmScheduler.setAlarm(this, System.currentTimeMillis() + 15_000L, 0)) {
                    toast("Зазвонит через 15 секунд — блокируй экран")
                } else needExactPermission()
                render()
            }
            if (prefs.nextFireAt > System.currentTimeMillis()) {
                AlertDialog.Builder(this)
                    .setMessage("Тест заменит текущий будильник на ${hm(prefs.nextFireAt)}. Продолжить?")
                    .setPositiveButton("Да") { _, _ -> run() }
                    .setNegativeButton("Нет", null)
                    .show()
            } else run()
        }, LinearLayout.LayoutParams(-1, -2))
        content.addView(card, Ui.cardParams(this))
    }

    // ---------- действия ----------

    private fun setAlarm(wakeAt: Long) {
        val w = prefs.windowSetting
        if (!AlarmScheduler.setAlarm(this, wakeAt, w)) { needExactPermission(); return }
        val inMin = ((wakeAt - System.currentTimeMillis()) / 60_000L).toInt()
        val windowNote = if (w > 0) ", умное окно $w мин" else ""
        toast("Будильник на ${hm(wakeAt)} — через ${duration(inMin)}$windowNote")
        render()
    }

    private fun needExactPermission() {
        toast("Нужно разрешение на точные будильники")
        if (Build.VERSION.SDK_INT >= 31) {
            openSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
