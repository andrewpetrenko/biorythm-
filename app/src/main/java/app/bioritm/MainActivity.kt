package app.bioritm

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private enum class Screen { ONBOARDING, HOME, STATS, NIGHT, ARMED, FREE, MORNING }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var root: FrameLayout
    private lateinit var sky: StarfieldView
    private lateinit var stage: FrameLayout
    private var current: Screen? = null
    private var forceOnboarding = false
    private var ticker: Runnable? = null

    // Главный экран
    private var dial: WakeDialView? = null
    private var chipsRow: LinearLayout? = null
    private var waveHint: TextView? = null
    private var bedLabel: TextView? = null
    private var bedValue: TextView? = null
    private var wakeLabel: TextView? = null
    private var wakeValue: TextView? = null
    private var cta: TextView? = null
    private var homeWakeAt = 0L

    // Статистика
    private var statsDays = 7
    private var nightId = 0L
    private var pendingArm = false
    private var pendingWake = false
    private var pendingFree = false

    // Часы через Health Connect
    private var hcAvailable = false
    private var hcConnected = false
    private var hcSyncing = false
    private var hcBgMissing = false

    // Плеер клипов храпа
    private var player: android.media.MediaPlayer? = null
    private var playerTick: Runnable? = null
    private var playerStop: (() -> Unit)? = null

    // Шторка
    private var sheet: FrameLayout? = null
    private var sheetPanel: SheetPanel? = null
    private var sheetRebuild: (() -> Unit)? = null

    private fun dp(v: Int) = D.dpi(this, v)

    // =====================================================================
    // Жизненный цикл и навигация
    // =====================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Notifs.ensureChannels(this)
        if (Build.VERSION.SDK_INT < 35) {
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }

        root = FrameLayout(this)
        sky = StarfieldView(this)
        stage = FrameLayout(this)
        root.addView(sky, FrameLayout.LayoutParams(-1, -1))
        root.addView(stage, FrameLayout.LayoutParams(-1, -1))
        root.setOnApplyWindowInsetsListener { _, insets ->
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
            stage.setPadding(0, top, 0, bottom)
            sheetPanel?.setPadding(dp(22), dp(14), dp(22), bottom + dp(22))
            insets
        }
        setContentView(root)
        if (intent?.action == Notifs.ACTION_WAKE) pendingWake = true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Notifs.ACTION_WAKE) pendingWake = true
    }

    /** Куда ведёт вкладка «Будильник»: сон без будильника, ночной экран или главная. */
    private fun mainScreen(): Screen = when {
        prefs.freeSleep -> Screen.FREE
        alarmActive() -> Screen.ARMED
        else -> Screen.HOME
    }

    override fun onResume() {
        super.onResume()
        if (pendingWake) {
            pendingWake = false
            if (prefs.freeSleep) {
                AlarmScheduler.finishFree(this, true)
                show(Screen.MORNING)
                return
            }
            if (alarmActive() && !RingService.isRinging) {
                wakeEarly()
                return
            }
        }
        if (!RingService.isRinging && !SleepTrackService.running) Notifs.showStatus(this)
        route()
        checkHealth(force = watchMissingHere())
    }

    /** На утреннем экране или экране ночи ждём данные часов. */
    private fun watchMissingHere(): Boolean {
        if (!hcConnected) return false
        val id = when (current) {
            Screen.MORNING -> prefs.mDismissedAt
            Screen.NIGHT -> nightId
            else -> return false
        }
        val n = History.get(this, id) ?: return false
        return n.watch == null && System.currentTimeMillis() - n.wakeAt < 6 * 3_600_000L
    }

    private fun openMiFitness() {
        val i = listOf("com.xiaomi.wearable", "com.mi.health").firstNotNullOfOrNull { packageManager.getLaunchIntentForPackage(it) }
        if (i == null || !openSettings(i)) toast("Не нашёл Mi Fitness на телефоне")
    }

    private fun bg(work: () -> Unit, ui: () -> Unit) {
        Thread {
            try { work() } catch (_: Exception) {}
            runOnUiThread { if (!isDestroyed) ui() }
        }.start()
    }

    /** Проверить подключение часов и подтянуть свежие ночи из Health Connect. */
    private var forceRebuild = false

    private fun checkHealth(force: Boolean, rebuild: Boolean = false) {
        forceRebuild = rebuild
        if (hcSyncing) return
        hcSyncing = true
        var changed = false
        bg({
            hcAvailable = HealthLink.available(this)
            hcConnected = hcAvailable && HealthLink.connected(this)
            hcBgMissing = hcConnected && HealthLink.backgroundSupported(this) && !HealthLink.granted(this).contains(HealthLink.BG_PERM)
            if (hcConnected && (force || System.currentTimeMillis() - prefs.lastHcSync > 20 * 60_000L)) {
                changed = HealthLink.sync(this, 30)
                prefs.lastHcSync = System.currentTimeMillis()
            }
        }) {
            hcSyncing = false
            sheetRebuild?.invoke()
            if (changed || forceRebuild) when (current) {
                Screen.STATS, Screen.NIGHT, Screen.MORNING -> rebuildInPlace()
                else -> {}
            }
        }
    }

    private fun rebuildInPlace() {
        val s = current ?: return
        val v = when (s) {
            Screen.STATS -> buildStats()
            Screen.NIGHT -> buildNight()
            Screen.MORNING -> buildMorning()
            else -> return
        }
        stage.removeAllViews()
        stage.addView(v, FrameLayout.LayoutParams(-1, -1))
    }

    override fun onPause() {
        stopTicker()
        releasePlayer()
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2 && pendingArm) {
            pendingArm = false
            if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) toast("Без микрофона храп не записывается — будильник поставлен")
            armAlarm()
            return
        }
        if (requestCode == 4 && pendingFree) {
            pendingFree = false
            startFreeSleep()
            return
        }
        if (requestCode == 3) sheetRebuild?.invoke()
        route()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            sheet != null && settingsPage != null -> goSettings(null)
            sheet != null -> closeSheet()
            current == Screen.NIGHT -> show(Screen.STATS, -1)
            current == Screen.STATS -> show(mainScreen(), -1)
            current == Screen.ONBOARDING && forceOnboarding && requiredOk() -> { forceOnboarding = false; route() }
            else -> super.onBackPressed()
        }
    }

    private fun alarmActive(): Boolean =
        RingService.isRinging || prefs.nextFireAt > System.currentTimeMillis() - 2 * 60_000L

    private fun route() {
        val target = when {
            forceOnboarding || !prefs.onboardingDone || !requiredOk() -> Screen.ONBOARDING
            prefs.pendingMorning && !alarmActive() && !prefs.freeSleep -> Screen.MORNING
            RingService.isRinging -> Screen.ARMED
            current == Screen.STATS || current == Screen.NIGHT -> current!!
            prefs.freeSleep -> Screen.FREE
            alarmActive() -> Screen.ARMED
            else -> Screen.HOME
        }
        if (target != current) show(target) else refreshCurrent()
    }

    private fun show(s: Screen, dir: Int = 0) {
        stopTicker()
        releasePlayer()
        closeSheet(immediate = true)
        val first = current == null
        current = s
        val old = if (stage.childCount > 0) stage.getChildAt(stage.childCount - 1) else null
        val v = when (s) {
            Screen.ONBOARDING -> buildOnboarding()
            Screen.HOME -> buildHome()
            Screen.STATS -> buildStats()
            Screen.NIGHT -> buildNight()
            Screen.ARMED -> buildArmed()
            Screen.FREE -> buildFree()
            Screen.MORNING -> buildMorning()
        }
        stage.addView(v, FrameLayout.LayoutParams(-1, -1))
        val shift = stage.width * 0.22f
        if (old != null && dir != 0) {
            old.animate().alpha(0f).translationX(-dir * shift).setDuration(260).setInterpolator(D.EASE_IN_OUT)
                .withEndAction { stage.removeView(old) }.start()
        } else if (old != null) {
            old.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(280).setInterpolator(D.EASE_IN_OUT)
                .withEndAction { stage.removeView(old) }.start()
        }
        if (!first && dir != 0) {
            v.alpha = 0f; v.translationX = dir * shift
            v.animate().alpha(1f).translationX(0f).setStartDelay(60).setDuration(460).setInterpolator(D.EASE_OUT).start()
        } else if (!first) {
            v.alpha = 0f; v.scaleX = 1.03f; v.scaleY = 1.03f
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(140).setDuration(520).setInterpolator(D.EASE_OUT).start()
        }
        animateSky(
            warmth = if (s == Screen.MORNING) 1f else 0f,
            dim = if (s == Screen.ARMED || s == Screen.FREE) 0.7f else 0f,
            auto = if (s == Screen.HOME || s == Screen.STATS || s == Screen.NIGHT) 1f else 0f
        )
    }

    private fun refreshCurrent() {
        when (current) {
            Screen.HOME -> updateHome(false)
            Screen.ONBOARDING -> {
                stage.removeAllViews()
                stage.addView(buildOnboarding(animateIn = false), FrameLayout.LayoutParams(-1, -1))
            }
            Screen.ARMED, Screen.FREE -> ticker?.run()
            else -> {}
        }
    }

    private fun animateSky(warmth: Float, dim: Float, auto: Float) {
        val w0 = sky.warmth
        val d0 = sky.dim
        val a0 = sky.auto
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200; interpolator = D.EASE_IN_OUT
            addUpdateListener {
                val t = it.animatedValue as Float
                sky.warmth = D.lerp(w0, warmth, t)
                sky.dim = D.lerp(d0, dim, t)
                sky.auto = D.lerp(a0, auto, t)
            }
            start()
        }
    }

    private fun startTicker(periodMs: Long, fn: () -> Unit) {
        stopTicker()
        val r = object : Runnable {
            override fun run() {
                if (ticker !== this) return
                fn()
                if (ticker === this) handler.postDelayed(this, periodMs)
            }
        }
        ticker = r
        handler.post(r)
    }

    private fun stopTicker() {
        ticker?.let { handler.removeCallbacks(it) }
        ticker = null
    }

    // =====================================================================
    // Онбординг с разрешениями
    // =====================================================================

    private fun notifOk() = Build.VERSION.SDK_INT < 33 ||
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun fullScreenOk() = Build.VERSION.SDK_INT < 34 ||
        getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    private fun batteryOk() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun requiredOk() = notifOk() && fullScreenOk() && AlarmScheduler.canSchedule(this)

    private fun buildOnboarding(animateIn: Boolean = true): View {
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val col = D.vertical(this).apply { setPadding(dp(24), dp(12), dp(24), dp(24)) }
        scroll.addView(col)
        val pkg = Uri.parse("package:$packageName")

        val moon = MoonView(this)
        val title = D.text(this, "Пара разрешений —\nи будильник не подведёт", 27f, 750)
        val sub = D.text(this, "Android по умолчанию не даёт приложениям показываться поверх экрана блокировки. Это займёт полминуты.", 15f, 500, D.TEXT2)
        col.addView(moon, LinearLayout.LayoutParams(dp(150), dp(150)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        col.addView(title, D.lp(-1, -2, dp(8)))
        col.addView(sub, D.lp(-1, -2, dp(12)))

        val rows = ArrayList<View>()
        var n = 1
        if (Build.VERSION.SDK_INT >= 33) {
            rows.add(stepRow(n++, "Уведомления", "Через них будильник звонит и показывает кнопки", notifOk(), false) {
                if (!prefs.askedNotif) {
                    prefs.askedNotif = true
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                } else {
                    openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                }
            })
        }
        if (Build.VERSION.SDK_INT >= 34) {
            rows.add(stepRow(n++, "Поверх блокировки", "Экран будильника включится сам, даже если телефон заблокирован", fullScreenOk(), false) {
                openSettings(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg))
            })
        }
        if (!AlarmScheduler.canSchedule(this)) {
            rows.add(stepRow(n++, "Точные будильники", "Чтобы звонок был минута в минуту", false, false) {
                if (Build.VERSION.SDK_INT >= 31) openSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg))
            })
        }
        rows.add(stepRow(n, "Батарея без ограничений", "Система не помешает слежению за сном ночью", batteryOk(), true) {
            @Suppress("BatteryLife")
            val ok = openSettings(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg))
            if (!ok) openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        })
        rows.forEach { col.addView(it, D.lp(-1, -2, dp(12))) }

        val ready = requiredOk()
        val go = D.primaryButton(this, if (ready) "Продолжить" else "Сначала разрешения выше") {
            if (requiredOk()) {
                prefs.onboardingDone = true
                forceOnboarding = false
                route()
            } else toast("Нужно выдать разрешения выше")
        }
        go.alpha = if (ready) 1f else 0.45f
        col.addView(go, D.lp(-1, dp(60), dp(26)))
        if (animateIn) D.staggerIn(this, listOf<View>(moon, title, sub) + rows + listOf<View>(go))
        return scroll
    }

    private fun stepRow(n: Int, title: String, desc: String, done: Boolean, optional: Boolean, action: () -> Unit): View {
        val row = D.horizontal(this).apply {
            background = D.glass(this@MainActivity, 22f)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val badge = FrameLayout(this).apply {
            background = if (done) D.solid(this@MainActivity, D.SUCCESS, 18f) else D.glass(this@MainActivity, 18f, 0.08f, 0.2f)
        }
        if (done) badge.addView(IconView(this, IconView.Kind.CHECK, D.INK), FrameLayout.LayoutParams(-1, -1))
        else badge.addView(D.text(this, "$n", 15f, 700).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
        row.addView(badge, LinearLayout.LayoutParams(dp(36), dp(36)))

        val texts = D.vertical(this).apply { setPadding(dp(14), 0, dp(10), 0) }
        texts.addView(D.text(this, if (optional) "$title · по желанию" else title, 16f, 700))
        texts.addView(D.text(this, desc, 13f, 500, D.TEXT2), D.lp(-1, -2, dp(4)))
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))

        if (!done) row.addView(D.chip(this, "Разрешить", true) { action() })
        return row
    }

    private fun openSettings(i: Intent): Boolean = try {
        startActivity(i); true
    } catch (e: Exception) {
        false
    }

    // =====================================================================
    // Главный экран
    // =====================================================================

    private fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> "Доброе утро"
        in 12..17 -> "Добрый день"
        in 18..22 -> "Добрый вечер"
        else -> "Доброй ночи"
    }

    private fun buildHome(): View {
        // Всё в один экран без прокрутки: циферблат забирает оставшееся место
        val col = D.vertical(this).apply { setPadding(dp(20), dp(8), dp(20), dp(14)) }

        val header = header(Screen.HOME)
        col.addView(header)

        val seg = SegmentedView(this, listOf("Встать к", "Лечь сейчас")) { i ->
            prefs.mode = i
            updateHome(true)
        }
        col.addView(seg, D.lp(-1, dp(48), dp(14)))
        seg.post { seg.select(prefs.mode, false) }

        val dv = WakeDialView(this)
        dv.onWakeChange = { m ->
            prefs.targetMinutes = m
            if (prefs.mode != 0) {
                prefs.mode = 0
                seg.select(0, true)
            }
            updateHome(false)
        }
        dial = dv
        col.addView(dv, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(4) })

        // Отбой и подъём — крупно
        val times = D.horizontal(this)
        val bedTile = timeTile(IconView.Kind.MOON_SMALL, D.LAVENDER, "Отбой")
        val wakeTile = timeTile(IconView.Kind.SUN, D.GOLD, "Подъём")
        bedLabel = bedTile.second; bedValue = bedTile.third
        wakeLabel = wakeTile.second; wakeValue = wakeTile.third
        times.addView(bedTile.first, LinearLayout.LayoutParams(0, -1, 1f))
        times.addView(wakeTile.first, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = dp(10) })
        col.addView(times, D.lp(-1, -2, dp(6)))

        val chipsTitle = D.text(this, "ВРЕМЯ СНА", 11f, 800, D.TEXT2).apply { letterSpacing = 0.16f }
        col.addView(chipsTitle, D.lp(-1, -2, dp(16)))
        val chips = D.horizontal(this)
        chipsRow = chips
        col.addView(chips, D.lp(-1, -2, dp(8)))

        // Неделя сна: превью статистики
        val card = D.vertical(this).apply {
            background = D.glass(this@MainActivity, 22f, 0.08f, 0.12f)
            setPadding(dp(16), dp(12), dp(16), dp(8))
            D.pressable(this, 0.98f)
            setOnClickListener { show(Screen.STATS, 1) }
        }
        val cardHead = D.horizontal(this)
        cardHead.addView(D.text(this, "Сон за неделю", 14f, 700), LinearLayout.LayoutParams(0, -2, 1f))
        val week = Stats.inPeriod(History.all(this), 7)
        val avgWeek = week.map { it.sleptMin }.filter { it > 0 }.let { if (it.isEmpty()) 0 else it.average().toInt() }
        cardHead.addView(D.text(this, if (avgWeek > 0) "в среднем ${Fmt.duration(avgWeek)}" else "", 12f, 600, D.TEXT2))
        cardHead.addView(IconView(this, IconView.Kind.CHEVRON, D.TEXT3), LinearLayout.LayoutParams(dp(20), dp(20)))
        card.addView(cardHead)
        if (week.isEmpty()) {
            card.addView(D.text(this, "Здесь появятся столбики сна за неделю — после первой ночи с будильником или «Без будильника».", 12f, 500, D.TEXT3),
                D.lp(-1, dp(78), dp(6)))
        } else {
            val bv = DurationBarsView(this)
            bv.set(week, 7, prefs.cyclesSetting * 90)
            bv.onNight = { n -> openNight(n.id) }
            bv.onEmpty = { show(Screen.STATS, 1) }
            card.addView(bv, D.lp(-1, dp(84), dp(6)))
        }
        col.addView(card, D.lp(-1, -2, dp(12)))

        val buttons = D.horizontal(this)
        val free = D.ghostButton(this, "Без будильника") { startFreeSleep() }.apply {
            textSize = 15f
            setPadding(dp(10), 0, dp(10), 0)
        }
        buttons.addView(free, LinearLayout.LayoutParams(0, -1, 0.42f))
        val button = D.primaryButton(this, "") { armAlarm() }
        cta = button
        buttons.addView(button, LinearLayout.LayoutParams(0, -1, 0.58f).apply { leftMargin = dp(10) })
        col.addView(buttons, D.lp(-1, dp(58), dp(14)))

        updateHome(false)
        D.staggerIn(this, listOf<View>(header, seg, dv, times, chipsTitle, chips, card, buttons))
        startTicker(30_000L) { if (prefs.mode == 1) updateHome(false) }
        return col
    }

    /** Плитка «Отбой / Подъём»: иконка, подпись, крупное время. */
    private fun timeTile(icon: IconView.Kind, color: Int, title: String): Triple<View, TextView, TextView> {
        val tile = D.horizontal(this).apply {
            background = D.glass(this@MainActivity, 20f, 0.08f, 0.12f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val badge = FrameLayout(this).apply { background = D.solid(this@MainActivity, D.withAlpha(color, 0.16f), 16f) }
        badge.addView(IconView(this, icon, color), FrameLayout.LayoutParams(-1, -1))
        tile.addView(badge, LinearLayout.LayoutParams(dp(32), dp(32)))
        val texts = D.vertical(this).apply { setPadding(dp(12), 0, 0, 0) }
        val head = D.text(this, title, 12f, 600, D.TEXT2)
        val value = D.text(this, "", 26f, 700, color)
        val label = D.text(this, "", 12f, 600, D.TEXT3).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        texts.addView(head)
        texts.addView(value, D.lp(-2, -2, dp(2)))
        texts.addView(label, D.lp(-2, -2, dp(2)))
        tile.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        return Triple(tile, label, value)
    }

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

    private fun updateHome(animate: Boolean) {
        val dv = dial ?: return
        val fall = prefs.fallAsleepMin
        val cyc = prefs.cyclesSetting
        val mode = prefs.mode
        val now = System.currentTimeMillis()
        val nightMs = (cyc * 90L + fall) * 60_000L
        val wakeAt: Long
        val bedAt: Long
        if (mode == 0) {
            wakeAt = nextOccurrence(prefs.targetMinutes)
            bedAt = wakeAt - nightMs
        } else {
            bedAt = now - now % 60_000L
            wakeAt = bedAt + nightMs
        }
        homeWakeAt = wakeAt

        dv.setValues(Fmt.minOfDay(bedAt), Fmt.minOfDay(wakeAt), fall, cyc, animate)
        dv.setCenter("СОН", Fmt.duration(cyc * 90), "")

        chipsRow?.let { row ->
            row.removeAllViews()
            for (n in 3..6) {
                val bed = (if (mode == 0) wakeAt else now) - (n * 90L + fall) * 60_000L
                val tooLate = mode == 0 && bed < now - 5 * 60_000L
                val hours = n * 1.5
                val hoursText = if (n % 2 == 0) "${(n * 3) / 2} ч" else "${hours.toString().replace('.', ',')} ч"
                val chip = D.chip(this, hoursText, n == cyc) {
                    if (tooLate) toast("Уже не успеть $hoursText сна — выбери меньше или «Лечь сейчас»")
                    else {
                        prefs.cyclesSetting = n
                        updateHome(true)
                    }
                }
                chip.textSize = 16f
                chip.setPadding(0, dp(12), 0, dp(12))
                chip.alpha = if (tooLate) 0.35f else 1f
                row.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply { if (n > 3) leftMargin = dp(8) })
            }
        }

        val late = mode == 0 && bedAt < now - 5 * 60_000L
        val untilBed = ((bedAt - now) / 60_000L).toInt()
        bedLabel?.text = when {
            mode == 1 -> "сейчас"
            late -> "уже поздно"
            untilBed < 1 -> "сейчас"
            else -> "через ${Fmt.duration(untilBed)}"
        }
        bedValue?.text = Fmt.hm(bedAt)
        bedValue?.setTextColor(if (late) D.DANGER else D.LAVENDER)
        wakeLabel?.text = if (prefs.windowSetting > 0) "окно с ${Fmt.hm(wakeAt - prefs.windowSetting * 60_000L)}" else "точно в срок"
        wakeValue?.text = Fmt.hm(wakeAt)

        cta?.text = "Будильник ${Fmt.hm(wakeAt)}"
    }

    private fun micGranted() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun armAlarm() {
        if (prefs.snoreOn && !micGranted() && !prefs.askedMic) {
            prefs.askedMic = true
            pendingArm = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            return
        }
        if (!AlarmScheduler.setAlarm(this, homeWakeAt, prefs.windowSetting)) {
            toast("Нужно разрешение на точные будильники")
            forceOnboarding = true
            route()
            return
        }
        prefs.pendingMorning = false
        root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        show(Screen.ARMED)
    }

    // =====================================================================
    // Ночной экран
    // =====================================================================

    private fun buildArmed(): View {
        val frame = FrameLayout(this)
        val col = D.vertical(this).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(16), dp(24), dp(20))
        }
        frame.addView(col, FrameLayout.LayoutParams(-1, -1))

        val moon = MoonView(this)
        val clock = D.text(this, "", 84f, 200).apply { gravity = Gravity.CENTER }
        val alarmLine = D.text(this, "", 18f, 600, D.TEXT2).apply { gravity = Gravity.CENTER }
        val countdown = D.text(this, "", 15f, 600, D.LAVENDER).apply { gravity = Gravity.CENTER }

        val pill = D.horizontal(this).apply {
            background = D.glass(this@MainActivity, 20f, 0.07f, 0.12f)
            setPadding(dp(14), dp(10), dp(16), dp(10))
        }
        val dot = View(this).apply { background = D.solid(this@MainActivity, D.SUCCESS, 5f) }
        val pillText = D.text(this, "", 14f, 600)
        pill.addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)))
        pill.addView(pillText, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        val pulse = D.loop(1800L) { t ->
            val a = 0.35f + 0.65f * (0.5f + 0.5f * kotlin.math.cos(t * 2 * Math.PI).toFloat())
            dot.alpha = a
            dot.scaleX = 0.8f + 0.3f * a
            dot.scaleY = dot.scaleX
        }
        frame.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { pulse.cancel() }
        })

        val hint = D.text(this, "Положи телефон на кровать рядом с подушкой.\nЛучше — на зарядке.", 14f, 500, D.TEXT3).apply { gravity = Gravity.CENTER }

        val buttons = D.horizontal(this)
        val dimBtn = D.ghostButton(this, "Затемнить") { enterDim() }
        val cancelBtn = D.ghostButton(this, "Отменить", D.DANGER) {
            AlertDialog.Builder(this)
                .setTitle("Отменить будильник?")
                .setMessage("Будильник на ${Fmt.hm(prefs.nextFireAt)} будет снят, а ночь не сохранится. Если уже проснулся — нажми «Проснулся».")
                .setPositiveButton("Отменить") { _, _ ->
                    AlarmScheduler.cancel(this)
                    prefs.pendingMorning = false
                    show(Screen.HOME)
                }
                .setNegativeButton("Оставить", null)
                .show()
        }
        buttons.addView(dimBtn, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(cancelBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })

        val statsLink = D.text(this, "Статистика", 14f, 700, D.LAVENDER).apply {
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = D.glass(this@MainActivity, 18f, 0.06f, 0.10f)
            D.pressable(this)
            setOnClickListener { show(Screen.STATS, 1) }
        }
        col.addView(statsLink, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
        col.addView(View(this), LinearLayout.LayoutParams(1, 0, 0.6f))
        col.addView(moon, LinearLayout.LayoutParams(dp(210), dp(210)))
        col.addView(clock, D.lp(-1, -2, dp(4)))
        col.addView(alarmLine, D.lp(-1, -2, dp(8)))
        col.addView(countdown, D.lp(-1, -2, dp(6)))
        col.addView(pill, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(22) })
        col.addView(hint, D.lp(-1, -2, dp(18)))
        col.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        val wakeBtn = D.primaryButton(this, "Проснулся") { wakeEarly() }
        col.addView(wakeBtn, D.lp(-1, dp(60)))
        col.addView(buttons, D.lp(-1, -2, dp(12)))

        D.staggerIn(this, listOf<View>(moon, clock, alarmLine, countdown, pill, hint, wakeBtn, buttons), 120L, 80L)

        startTicker(1_000L) {
            if (!alarmActive()) {
                handler.post { route() }
            } else {
                val now = System.currentTimeMillis()
                clock.text = Fmt.hm(now)
                val next = prefs.nextFireAt
                val w = prefs.activeWindowMin
                alarmLine.text = when {
                    RingService.isRinging -> "Звонит"
                    prefs.isTest -> "Тестовый звонок в ${Fmt.hm(next)}"
                    prefs.snoozed -> "Отложен до ${Fmt.hm(next)}"
                    w > 0 -> "Подъём ${Fmt.hm(prefs.wakeAt - w * 60_000L)}–${Fmt.hm(prefs.wakeAt)}"
                    else -> "Будильник на ${Fmt.hm(next)}"
                }
                val left = ((next - now) / 1000L).coerceAtLeast(0L)
                countdown.text = if (left < 120) "через $left с" else "через ${Fmt.duration((left / 60).toInt())}"
                val tracking = SleepTrackService.running
                pillText.text = when {
                    w > 0 && tracking -> if (SleepTrackService.listening) "Слежу за сном · слушаю храп" else "Слежу за сном"
                    w > 0 -> "Слежение не идёт — зазвонит в ${Fmt.hm(prefs.wakeAt)}"
                    tracking -> if (SleepTrackService.listening) "Записываю сон и храп" else "Записываю сон"
                    else -> "Обычный будильник"
                }
                dot.background = D.solid(this, if (tracking) D.SUCCESS else D.LAVENDER, 5f)
                hint.visibility = if (tracking || w > 0) View.VISIBLE else View.INVISIBLE
            }
        }
        return frame
    }

    private fun enterDim() {
        val overlay = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
        val small = D.text(this, Fmt.hm(System.currentTimeMillis()), 40f, 200, D.withAlpha(Color.WHITE, 0.22f)).apply { gravity = Gravity.CENTER }
        overlay.addView(small, FrameLayout.LayoutParams(-1, -1))
        val tip = D.text(this, "Коснись, чтобы вернуть", 12f, 500, D.withAlpha(Color.WHITE, 0.15f)).apply { gravity = Gravity.CENTER }
        overlay.addView(tip, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(60) })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        overlay.animate().alpha(1f).setDuration(600).start()
        setBrightness(0.01f)
        val upd = object : Runnable {
            override fun run() {
                small.text = Fmt.hm(System.currentTimeMillis())
                handler.postDelayed(this, 20_000L)
            }
        }
        handler.post(upd)
        overlay.setOnClickListener {
            handler.removeCallbacks(upd)
            setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
            overlay.animate().alpha(0f).setDuration(400).withEndAction { root.removeView(overlay) }.start()
        }
    }

    private fun setBrightness(v: Float) {
        val lp = window.attributes
        lp.screenBrightness = v
        window.attributes = lp
    }

    // =====================================================================
    // Утро
    // =====================================================================

    private fun buildMorning(): View {
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val col = D.vertical(this).apply { setPadding(dp(20), dp(16), dp(20), dp(28)) }
        scroll.addView(col)

        val dismissed = prefs.mDismissedAt
        val bed = prefs.mBedAt
        val sleptMin = if (bed > 0 && dismissed > bed) ((dismissed - bed) / 60_000L).toInt() else 0

        val hello = D.text(this, "Доброе утро", 34f, 800)
        val dateText = SimpleDateFormat("EEEE, d MMMM", Locale("ru")).format(Date(dismissed)).replaceFirstChar { it.uppercase() }
        val date = D.text(this, dateText, 15f, 500, D.withAlpha(Color.WHITE, 0.75f))
        col.addView(hello)
        col.addView(date, D.lp(-1, -2, dp(4)))

        // Карточка сна
        val sleepCard = D.vertical(this).apply {
            background = D.glass(this@MainActivity, 26f, 0.10f, 0.18f)
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        sleepCard.addView(D.text(this, "ТЫ СПАЛ", 11f, 800, D.withAlpha(Color.WHITE, 0.6f)).apply { letterSpacing = 0.18f })
        val sleptView = D.text(this, if (sleptMin > 0) Fmt.duration(sleptMin) else "—", 46f, 300)
        sleepCard.addView(sleptView, D.lp(-1, -2, dp(4)))
        val stats = D.horizontal(this)
        stats.addView(stat("Уснул ≈", if (bed > 0) Fmt.hm(bed) else "—"), LinearLayout.LayoutParams(0, -2, 1f))
        stats.addView(stat("Встал", Fmt.hm(dismissed)), LinearLayout.LayoutParams(0, -2, 1f))
        stats.addView(stat("Циклов ≈", if (sleptMin > 0) "${Math.round(sleptMin / 90.0)}" else "—"), LinearLayout.LayoutParams(0, -2, 1f))
        sleepCard.addView(stats, D.lp(-1, -2, dp(14)))
        if (prefs.mPlannedWake > dismissed) {
            val early = ((prefs.mPlannedWake - dismissed) / 60_000L).toInt()
            if (early > 0) {
                val txt = if (prefs.mSmart) "Умное окно поймало лёгкий сон и разбудило на ${Fmt.duration(early)} раньше"
                else "Проснулся сам за ${Fmt.duration(early)} до будильника"
                sleepCard.addView(D.text(this, txt, 14f, 600, D.GOLD), D.lp(-1, -2, dp(14)))
            }
        }
        val snoreArr = prefs.snoreMinutesArr()
        if (snoreArr.isNotEmpty() || prefs.mTrackStart > 0 && Snore.clips(filesDir, prefs.mTrackStart).isNotEmpty()) {
            val sm = Snore.snoreMinutes(snoreArr)
            sleepCard.addView(D.text(this, if (sm > 0) "Храп ≈ ${Fmt.duration(sm)} · ${Snore.episodes(snoreArr)} ${Fmt.plural(Snore.episodes(snoreArr), "эпизод", "эпизода", "эпизодов")}" else "Храпа не услышал",
                14f, 600, if (sm > 0) D.CORAL else D.SUCCESS), D.lp(-1, -2, dp(10)))
        }
        col.addView(sleepCard, D.lp(-1, -2, dp(20)))
        History.get(this, prefs.mDismissedAt)?.watch?.let { wd ->
            col.addView(watchCard(wd), D.lp(-1, -2, dp(12)))
        } ?: run {
            if (hcConnected) {
                col.addView(D.text(this, "Жду данные с часов: они придут, когда Mi Fitness синхронизируется. Можно открыть его сейчас — вернёшься, и всё подтянется само.", 12f, 500, D.withAlpha(Color.WHITE, 0.75f)), D.lp(-1, -2, dp(10)))
                col.addView(D.ghostButton(this, "Открыть Mi Fitness") { openMiFitness() }, D.lp(-1, -2, dp(8)))
                startTicker(45_000L) { if (watchMissingHere()) checkHealth(force = true) else stopTicker() }
            }
        }

        // График
        val chartCard = D.vertical(this).apply {
            background = D.glass(this@MainActivity, 26f, 0.10f, 0.18f)
            setPadding(dp(18), dp(16), dp(18), dp(14))
        }
        chartCard.addView(D.text(this, "Движения за ночь", 15f, 700))
        chartCard.addView(D.text(this, "Пики — поверхностный сон, золотая зона — умное окно", 12f, 500, D.withAlpha(Color.WHITE, 0.6f)), D.lp(-1, -2, dp(2)))
        val chart = NightChartView(this)
        val w = prefs.mWindowMin
        chart.set(prefs.nightMinutes(), prefs.mTrackStart,
            if (w > 0 && prefs.mPlannedWake > 0) prefs.mPlannedWake - w * 60_000L else 0L, dismissed)
        chartCard.addView(chart, D.lp(-1, dp(150), dp(10)))
        col.addView(chartCard, D.lp(-1, -2, dp(12)))

        // Оценка утра
        val moodCard = D.vertical(this).apply {
            background = D.glass(this@MainActivity, 26f, 0.10f, 0.18f)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        moodCard.addView(D.text(this, "Как проснулся?", 15f, 700))
        val faces = D.horizontal(this)
        var chosen = Int.MIN_VALUE
        val faceViews = ArrayList<FaceView>()
        for ((mood, label) in listOf(-1 to "Тяжело", 0 to "Нормально", 1 to "Бодро")) {
            val cell = D.vertical(this).apply { gravity = Gravity.CENTER_HORIZONTAL }
            val face = FaceView(this, mood)
            faceViews.add(face)
            cell.addView(face, LinearLayout.LayoutParams(dp(68), dp(68)))
            cell.addView(D.text(this, label, 13f, 600, D.withAlpha(Color.WHITE, 0.8f)), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
            D.pressable(cell, 0.92f)
            cell.setOnClickListener {
                chosen = mood
                faceViews.forEach { f -> f.chosen = f === face }
                face.scaleX = 0.8f
                face.scaleY = 0.8f
                face.animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
                cell.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            }
            faces.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        moodCard.addView(faces, D.lp(-1, -2, dp(14)))
        col.addView(moodCard, D.lp(-1, -2, dp(12)))

        val done = D.primaryButton(this, "Хорошего дня") {
            if (chosen != Int.MIN_VALUE) {
                prefs.moodLog = (prefs.moodLog + ";${System.currentTimeMillis()}:$chosen").trimStart(';').takeLast(1200)
                History.setMood(this, prefs.mDismissedAt, chosen)
            }
            prefs.pendingMorning = false
            show(Screen.HOME)
        }
        col.addView(done, D.lp(-1, dp(60), dp(20)))
        val details = D.ghostButton(this, "Подробнее о ночи и храпе") {
            if (chosen != Int.MIN_VALUE) History.setMood(this, prefs.mDismissedAt, chosen)
            prefs.pendingMorning = false
            nightId = prefs.mDismissedAt
            show(Screen.NIGHT, 1)
        }
        col.addView(details, D.lp(-1, -2, dp(10)))

        D.staggerIn(this, listOf<View>(hello, date, sleepCard, chartCard, moodCard, done, details), 200L, 90L)
        if (sleptMin > 0) {
            ValueAnimator.ofInt(0, sleptMin).apply {
                duration = 1300; startDelay = 400; interpolator = D.EASE_OUT
                addUpdateListener { sleptView.text = Fmt.duration(it.animatedValue as Int) }
                start()
            }
        }
        return scroll
    }

    private fun stat(label: String, value: String): LinearLayout = D.vertical(this).apply {
        addView(D.text(this@MainActivity, label, 12f, 600, D.withAlpha(Color.WHITE, 0.6f)))
        addView(D.text(this@MainActivity, value, 17f, 700), D.lp(-2, -2, dp(2)))
    }

    // =====================================================================
    // Шторки: умное окно и настройки
    // =====================================================================

    private fun openSheet(build: (LinearLayout) -> Unit) {
        closeSheet(immediate = true)
        val layer = FrameLayout(this)
        val scrim = View(this).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            setOnClickListener { closeSheet() }
        }
        layer.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        val panel = SheetPanel(this,
            onDrag = { p -> scrim.alpha = 0.55f * (1f - p).coerceIn(0f, 1f) },
            onDismiss = { closeSheet() },
            onSettle = { scrim.animate().alpha(0.55f).setDuration(200).start() }
        ).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#151A3C"))
                val r = D.dp(this@MainActivity, 30f)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(1, D.withAlpha(Color.WHITE, 0.10f))
            }
            setPadding(dp(22), dp(14), dp(22), stage.paddingBottom + dp(22))
            isClickable = true
        }
        layer.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(layer, FrameLayout.LayoutParams(-1, -1))
        sheet = layer
        sheetPanel = panel

        panel.addView(View(this).apply { background = D.solid(this@MainActivity, D.withAlpha(Color.WHITE, 0.25f), 3f) },
            LinearLayout.LayoutParams(dp(40), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(14) })
        val sheetScroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        val inner = D.vertical(this)
        sheetScroll.addView(inner)
        panel.addView(sheetScroll, LinearLayout.LayoutParams(-1, -2))
        panel.scroll = sheetScroll
        layer.setPadding(0, stage.paddingTop + dp(48), 0, 0)
        val rebuild = {
            inner.removeAllViews()
            build(inner)
        }
        sheetRebuild = rebuild
        rebuild()
        scrim.animate().alpha(0.55f).setDuration(300).start()
        panel.translationY = dp(600).toFloat()
        panel.animate().translationY(0f).setDuration(460).setInterpolator(D.EASE_OUT).start()
    }

    private fun closeSheet(immediate: Boolean = false) {
        val layer = sheet ?: return
        val panel = sheetPanel
        sheet = null
        sheetPanel = null
        sheetRebuild = null
        if (immediate || panel == null) {
            root.removeView(layer)
            return
        }
        layer.getChildAt(0).animate().alpha(0f).setDuration(260).start()
        panel.animate().translationY(panel.height.toFloat() + dp(40)).setDuration(300).setInterpolator(D.EASE_IN_OUT)
            .withEndAction { root.removeView(layer) }.start()
    }

    private fun sheetTitle(p: LinearLayout, title: String, sub: String?) {
        p.addView(D.text(this, title, 22f, 800))
        if (sub != null) p.addView(D.text(this, sub, 14f, 500, D.TEXT2), D.lp(-1, -2, dp(8)))
    }

    private fun optionRow(p: LinearLayout, values: List<Int>, selected: Int, label: (Int) -> String, onPick: (Int) -> Unit) {
        val row = D.horizontal(this)
        values.forEachIndexed { i, v ->
            row.addView(D.chip(this, label(v), v == selected) { onPick(v) },
                LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = dp(8) })
        }
        p.addView(row, D.lp(-1, -2, dp(12)))
    }

    private fun sectionLabel(p: LinearLayout, s: String) {
        p.addView(D.text(this, s.uppercase(), 11f, 800, D.TEXT3).apply { letterSpacing = 0.16f }, D.lp(-1, -2, dp(22)))
    }

    // Разделы настроек внутри шторки
    private var settingsPage: String? = null
    private var settingsDir = 0

    private fun openSettingsSheet() {
        settingsPage = null
        settingsDir = 0
        openSheet { p -> buildSettings(p) }
    }

    private fun goSettings(page: String?) {
        settingsDir = if (page == null) -1 else 1
        settingsPage = page
        sheetRebuild?.invoke()
    }

    private fun buildSettings(p: LinearLayout) {
        when (settingsPage) {
            null -> settingsRoot(p)
            "alarm" -> settingsAlarm(p)
            "sleep" -> settingsSleep(p)
            "snore" -> settingsSnore(p)
            "watch" -> settingsWatch(p)
        }
        if (settingsDir != 0) {
            p.translationX = settingsDir * dp(48).toFloat()
            p.alpha = 0f
            p.animate().translationX(0f).alpha(1f).setDuration(320).setInterpolator(D.EASE_OUT).start()
            settingsDir = 0
        }
    }

    private fun subHeader(p: LinearLayout, title: String) {
        val row = D.horizontal(this)
        val back = FrameLayout(this).apply {
            background = D.glass(this@MainActivity, 20f, 0.08f, 0.14f)
            addView(IconView(this@MainActivity, IconView.Kind.BACK, Color.WHITE), FrameLayout.LayoutParams(-1, -1))
            D.pressable(this)
            setOnClickListener { goSettings(null) }
        }
        row.addView(back, LinearLayout.LayoutParams(dp(40), dp(40)))
        row.addView(D.text(this, title, 22f, 800).apply { setPadding(dp(14), 0, 0, 0) })
        p.addView(row)
    }

    private fun menuRow(p: LinearLayout, icon: IconView.Kind, color: Int, title: String, value: String, valueColor: Int = D.TEXT3, onClick: () -> Unit) {
        val row = D.horizontal(this).apply {
            background = D.glass(this@MainActivity, 18f, 0.06f, 0.11f)
            setPadding(dp(14), dp(14), dp(10), dp(14))
            D.pressable(this, 0.98f)
            setOnClickListener { onClick() }
        }
        val badge = FrameLayout(this).apply { background = D.solid(this@MainActivity, D.withAlpha(color, 0.16f), 14f) }
        badge.addView(IconView(this, icon, color), FrameLayout.LayoutParams(-1, -1))
        row.addView(badge, LinearLayout.LayoutParams(dp(36), dp(36)))
        val tx = D.vertical(this).apply { setPadding(dp(14), 0, dp(8), 0) }
        tx.addView(D.text(this, title, 16f, 700))
        tx.addView(D.text(this, value, 13f, 500, valueColor).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, D.lp(-2, -2, dp(2)))
        row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(IconView(this, IconView.Kind.CHEVRON, D.TEXT3), LinearLayout.LayoutParams(dp(24), dp(24)))
        p.addView(row, D.lp(-1, -2, dp(10)))
    }

    private fun modeLabel() = when (prefs.soundMode) { 0 -> "Звук + вибро"; 1 -> "Только звук"; else -> "Только вибро" }
    private fun rampLabel(v: Int) = when (v) { 0 -> "сразу"; 30 -> "30 с"; else -> "${v / 60} мин" }

    private fun settingsRoot(p: LinearLayout) {
        sheetTitle(p, "Настройки", null)
        menuRow(p, IconView.Kind.BELL, D.GOLD, "Будильник",
            "${modeLabel()} · нарастание ${rampLabel(prefs.rampSec)} · отложить ${prefs.snoozeMin} мин") { goSettings("alarm") }
        menuRow(p, IconView.Kind.MOON_SMALL, D.LAVENDER, "Сон",
            "${if (prefs.windowSetting > 0) "окно ${prefs.windowSetting} мин" else "окно выкл"} · засыпаю за ${prefs.fallAsleepMin} мин") { goSettings("sleep") }
        val snoreVal = when {
            !prefs.snoreOn -> "выключена"
            !micGranted() -> "нужен доступ к микрофону"
            else -> "включена"
        }
        menuRow(p, IconView.Kind.MIC, D.CORAL, "Запись храпа", snoreVal,
            if (prefs.snoreOn && !micGranted()) D.GOLD else D.TEXT3) { goSettings("snore") }
        val watchVal = when {
            !hcAvailable -> "нет Health Connect"
            hcConnected && hcBgMissing -> "подключено · без фонового обновления"
            hcConnected -> "подключено"
            else -> "не подключено"
        }
        menuRow(p, IconView.Kind.WATCH, D.SUCCESS, "Часы", watchVal,
            if (hcConnected) D.SUCCESS else D.TEXT3) { goSettings("watch") }

        sectionLabel(p, "Проверка")
        p.addView(D.ghostButton(this, "Тестовый звонок через 15 секунд") { startTest() }, D.lp(-1, -2, dp(12)))
        p.addView(D.ghostButton(this, "Разрешения") {
            closeSheet(immediate = true)
            forceOnboarding = true
            route()
        }, D.lp(-1, -2, dp(10)))
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
        p.addView(D.text(this, "Биоритм $version", 12f, 500, D.TEXT3).apply { gravity = Gravity.CENTER }, D.lp(-1, -2, dp(18)))
    }

    private fun settingsAlarm(p: LinearLayout) {
        subHeader(p, "Будильник")
        sectionLabel(p, "Звонок")
        optionRow(p, listOf(0, 1, 2), prefs.soundMode, { when (it) { 0 -> "Звук + вибро"; 1 -> "Звук"; else -> "Вибро" } }) { v ->
            prefs.soundMode = v
            sheetRebuild?.invoke()
        }
        if (prefs.soundMode != 2) {
            val melody = D.horizontal(this).apply {
                background = D.glass(this@MainActivity, 18f, 0.06f, 0.12f)
                setPadding(dp(16), dp(14), dp(10), dp(14))
                D.pressable(this, 0.98f)
                setOnClickListener { pickMelody() }
            }
            melody.addView(D.text(this, "Мелодия", 15f, 700), LinearLayout.LayoutParams(0, -2, 1f))
            melody.addView(D.text(this, melodyTitle(), 14f, 600, D.LAVENDER).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; maxWidth = dp(180) })
            melody.addView(IconView(this, IconView.Kind.CHEVRON, D.TEXT3), LinearLayout.LayoutParams(dp(24), dp(24)))
            p.addView(melody, D.lp(-1, -2, dp(10)))
        }
        sectionLabel(p, "Нарастание")
        p.addView(D.text(this, when {
            prefs.rampSec == 0 -> "Сразу на полную громкость и сильную вибрацию."
            prefs.soundMode == 2 -> "Вибрация начинается редкими лёгкими толчками и плавно становится длинной и частой."
            else -> "Звук начинается почти шёпотом и плавно доходит до полной громкости, вибрация усиливается вместе с ним. Экран тоже чуть светлеет."
        }, 13f, 500, D.TEXT2), D.lp(-1, -2, dp(8)))
        optionRow(p, listOf(0, 30, 60, 180, 300), prefs.rampSec, { when (it) { 0 -> "Выкл"; 30 -> "30 с"; else -> "${it / 60} мин" } }) { v ->
            prefs.rampSec = v
            sheetRebuild?.invoke()
        }
        sectionLabel(p, "Отложить на")
        optionRow(p, listOf(5, 10, 15), prefs.snoozeMin, { "$it мин" }) { v ->
            prefs.snoozeMin = v
            sheetRebuild?.invoke()
        }
    }

    private fun settingsSleep(p: LinearLayout) {
        subHeader(p, "Сон")
        sectionLabel(p, "Умное окно")
        p.addView(D.text(this, "Телефон на кровати ловит поверхностный сон по движениям. Внутри окна будильник сработает в этот момент — так проснуться легче. Не поймал — разбудит ровно ко времени подъёма.", 13f, 500, D.TEXT2), D.lp(-1, -2, dp(8)))
        optionRow(p, listOf(0, 10, 20, 30), prefs.windowSetting, { if (it == 0) "Выкл" else "$it мин" }) { v ->
            prefs.windowSetting = v
            sheetRebuild?.invoke()
            updateHome(false)
        }
        sectionLabel(p, "Засыпаю примерно за")
        p.addView(D.text(this, "Учитывается при расчёте отбоя и длительности сна.", 13f, 500, D.TEXT2), D.lp(-1, -2, dp(8)))
        optionRow(p, listOf(5, 10, 15, 20, 30), prefs.fallAsleepMin, { "$it мин" }) { v ->
            prefs.fallAsleepMin = v
            sheetRebuild?.invoke()
            updateHome(true)
        }
        sectionLabel(p, "Записывать сон каждую ночь")
        p.addView(D.text(this, "Для статистики: график движений будет и без умного окна. Телефон — на кровать, лучше на зарядке.", 13f, 500, D.TEXT2), D.lp(-1, -2, dp(8)))
        optionRow(p, listOf(1, 0), if (prefs.alwaysTrack) 1 else 0, { if (it == 1) "Да" else "Нет" }) { v ->
            prefs.alwaysTrack = v == 1
            sheetRebuild?.invoke()
        }
    }

    private fun settingsSnore(p: LinearLayout) {
        subHeader(p, "Запись храпа")
        p.addView(D.text(this, if (prefs.snoreOn && !micGranted()) "Нужен доступ к микрофону. Звук анализируется прямо на телефоне, клипы храпа хранятся только здесь 30 ночей. Если спишь не один, предупреди партнёра."
            else "Микрофон слушает ночью и сохраняет короткие клипы храпа. Всё остаётся на телефоне, клипы хранятся 30 ночей. Если спишь не один, предупреди партнёра.", 13f, 500, D.TEXT2), D.lp(-1, -2, dp(16)))
        optionRow(p, listOf(1, 0), if (prefs.snoreOn) 1 else 0, { if (it == 1) "Включена" else "Выключена" }) { v ->
            prefs.snoreOn = v == 1
            if (v == 1 && !micGranted()) {
                if (!prefs.askedMic || shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                    prefs.askedMic = true
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 3)
                } else openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            sheetRebuild?.invoke()
        }
        if (prefs.snoreOn && !micGranted()) {
            p.addView(D.primaryButton(this, "Дать доступ к микрофону") {
                if (!prefs.askedMic || shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                    prefs.askedMic = true
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 3)
                } else openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }, D.lp(-1, dp(52), dp(14)))
        }
    }

    private fun settingsWatch(p: LinearLayout) {
        subHeader(p, "Часы")
        p.addView(D.text(this, when {
            !hcAvailable -> "Фазы сна, пульс и кислород с часов берутся из Health Connect. Его нет на телефоне — установи из Google Play."
            hcConnected -> "Подключено. Сон, пульс и SpO₂ приходят из Health Connect — туда их пишет Mi Fitness после синхронизации часов."
            else -> "Фазы сна, пульс и кислород с часов. В Mi Fitness включи передачу данных в Health Connect, затем подключи здесь."
        }, 13f, 500, D.TEXT2), D.lp(-1, -2, dp(16)))
        when {
            !hcAvailable -> p.addView(D.ghostButton(this, "Установить Health Connect") {
                openSettings(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata")))
            }, D.lp(-1, -2, dp(4)))
            hcConnected -> {
                if (hcBgMissing) {
                    p.addView(D.text(this, "Разреши чтение в фоне — тогда после будильника данные с часов подтянутся сами, даже если не открывать приложение.", 13f, 600, D.GOLD), D.lp(-1, -2, dp(4)))
                    p.addView(D.primaryButton(this, "Разрешить обновление в фоне") { requestHealth() }, D.lp(-1, dp(52), dp(10)))
                }
                p.addView(D.ghostButton(this, if (hcSyncing) "Обновляю…" else "Обновить данные с часов") { checkHealth(force = true); sheetRebuild?.invoke() }, D.lp(-1, -2, dp(10)))
                p.addView(D.ghostButton(this, "Открыть Mi Fitness") { openMiFitness() }, D.lp(-1, -2, dp(8)))
                p.addView(D.ghostButton(this, "Настройки Health Connect") { openSettings(HealthLink.settingsIntent()) }, D.lp(-1, -2, dp(8)))
            }
            else -> p.addView(D.primaryButton(this, "Подключить часы") { requestHealth() }, D.lp(-1, dp(52), dp(4)))
        }
    }

    private fun startTest() {
        val run = {
            if (AlarmScheduler.setAlarm(this, System.currentTimeMillis() + 15_000L, 0, test = true)) {
                toast("Зазвонит через 15 секунд — заблокируй экран")
                show(Screen.ARMED)
            } else toast("Нужно разрешение на точные будильники")
        }
        if (prefs.nextFireAt > System.currentTimeMillis()) {
            AlertDialog.Builder(this)
                .setMessage("Тест заменит будильник на ${Fmt.hm(prefs.nextFireAt)}. Продолжить?")
                .setPositiveButton("Да") { _, _ -> run() }
                .setNegativeButton("Нет", null)
                .show()
        } else run()
    }

    // =====================================================================
    // Шапка с вкладками
    // =====================================================================

    private fun header(active: Screen): View {
        val header = D.horizontal(this)
        val titles = D.vertical(this)
        titles.addView(D.text(this, greeting(), 14f, 600, D.TEXT2))
        val tabs = D.horizontal(this)
        for ((screen, label) in listOf(Screen.HOME to "Будильник", Screen.STATS to "Статистика")) {
            val on = screen == active
            val t = D.text(this, label, 24f, 800, if (on) Color.WHITE else D.withAlpha(Color.WHITE, 0.32f))
            t.setPadding(0, dp(2), dp(16), dp(2))
            if (!on) {
                D.pressable(t, 0.94f)
                t.setOnClickListener {
                    t.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    val target = if (screen == Screen.HOME) mainScreen() else screen
                    show(target, if (screen == Screen.STATS) 1 else -1)
                }
            }
            tabs.addView(t)
        }
        titles.addView(tabs, D.lp(-2, -2, dp(2)))
        header.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        val gear = FrameLayout(this).apply {
            background = D.glass(this@MainActivity, 22f, 0.08f, 0.14f)
            addView(IconView(this@MainActivity, IconView.Kind.GEAR, D.TEXT2), FrameLayout.LayoutParams(-1, -1))
            D.pressable(this)
            setOnClickListener { openSettingsSheet() }
        }
        header.addView(gear, LinearLayout.LayoutParams(dp(46), dp(46)))
        return header
    }

    private fun card(): LinearLayout = D.vertical(this).apply {
        background = D.glass(this@MainActivity, 24f)
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }

    private fun cardTitle(c: LinearLayout, title: String, sub: String? = null) {
        c.addView(D.text(this, title, 16f, 700))
        if (sub != null) c.addView(D.text(this, sub, 12f, 500, D.TEXT3), D.lp(-1, -2, dp(3)))
    }

    private fun tile(label: String, value: String, note: String?, noteColor: Int = D.TEXT3): LinearLayout = D.vertical(this).apply {
        background = D.glass(this@MainActivity, 20f, 0.05f, 0.09f)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        addView(D.text(this@MainActivity, label, 12f, 600, D.TEXT3))
        addView(D.text(this@MainActivity, value, 22f, 700), D.lp(-2, -2, dp(4)))
        if (note != null) addView(D.text(this@MainActivity, note, 12f, 600, noteColor), D.lp(-2, -2, dp(2)))
    }

    private fun shortDate(ms: Long): String =
        SimpleDateFormat("EE, d MMM", Locale("ru")).format(Date(ms)).replace(".", "").replaceFirstChar { it.uppercase() }

    // =====================================================================
    // Статистика
    // =====================================================================

    private fun buildStats(): View {
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val col = D.vertical(this).apply { setPadding(dp(20), dp(8), dp(20), dp(32)) }
        scroll.addView(col)
        val anim = ArrayList<View>()

        val head = header(Screen.STATS)
        col.addView(head); anim.add(head)

        val all = History.all(this)
        if (all.isEmpty()) {
            val empty = card().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), dp(24), dp(24), dp(28)) }
            empty.addView(MoonView(this), LinearLayout.LayoutParams(dp(140), dp(140)))
            empty.addView(D.text(this, "Пока пусто", 22f, 800).apply { gravity = Gravity.CENTER }, D.lp(-1, -2, dp(6)))
            empty.addView(D.text(this, "Поставь будильник и положи телефон на кровать. Утром здесь появится первая ночь, а через неделю — тренды.", 14f, 500, D.TEXT2).apply { gravity = Gravity.CENTER }, D.lp(-1, -2, dp(10)))
            col.addView(empty, D.lp(-1, -2, dp(22))); anim.add(empty)
            D.staggerIn(this, anim)
            return scroll
        }

        val seg = SegmentedView(this, listOf("Неделя", "Месяц")) { i ->
            statsDays = if (i == 0) 7 else 30
            stage.removeAllViews()
            stage.addView(buildStats(), FrameLayout.LayoutParams(-1, -1))
        }
        col.addView(seg, D.lp(-1, dp(46), dp(18))); anim.add(seg)
        seg.post { seg.select(if (statsDays == 7) 0 else 1, false) }

        val list = Stats.inPeriod(all, statsDays)
        val goal = prefs.cyclesSetting * 90

        // Сводка 2×2
        val grid = D.vertical(this)
        val r1 = D.horizontal(this); val r2 = D.horizontal(this)
        val avg = if (list.isNotEmpty()) list.map { it.sleptMin }.average().toInt() else 0
        val avgBed = Stats.avgClock(list.filter { it.bedAt > 0 }.map { it.bedAt })
        val avgWake = Stats.avgClock(list.map { it.wakeAt })
        val spread = Stats.spread(list.filter { it.bedAt > 0 }.map { it.bedAt })
        val diff = avg - goal
        r1.addView(tile("Средний сон", if (avg > 0) Fmt.duration(avg) else "—",
            if (avg > 0) (if (diff >= 0) "на цели" else "−${Fmt.duration(-diff)} до цели") else null,
            if (diff >= 0) D.SUCCESS else D.GOLD), LinearLayout.LayoutParams(0, -2, 1f))
        r1.addView(tile("Разброс режима", spread?.let { "±$it мин" } ?: "—",
            spread?.let { if (it < 30) "стабильно" else if (it < 60) "плавает" else "скачет" },
            spread?.let { if (it < 30) D.SUCCESS else if (it < 60) D.GOLD else D.DANGER } ?: D.TEXT3),
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(10) })
        r2.addView(tile("Ложишься", avgBed?.let { Fmt.hmMin(it) } ?: "—", "в среднем"), LinearLayout.LayoutParams(0, -2, 1f))
        r2.addView(tile("Встаёшь", avgWake?.let { Fmt.hmMin(it) } ?: "—", "в среднем"),
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(10) })
        grid.addView(r1); grid.addView(r2, D.lp(-1, -2, dp(10)))
        col.addView(grid, D.lp(-1, -2, dp(14))); anim.add(grid)

        // Сигналы
        val sig = card()
        cardTitle(sig, "Сигналы", "Подсказки по последней неделе — не диагноз")
        val signals = Signals.compute(all)
        if (Stats.inPeriod(all, 7).size < 3) {
            sig.addView(D.text(this, "Нужно хотя бы 3 ночи за неделю, чтобы делать выводы.", 14f, 500, D.TEXT2), D.lp(-1, -2, dp(10)))
        } else if (signals.isEmpty()) {
            sig.addView(D.text(this, "По последней неделе всё ровно — продолжай в том же духе.", 14f, 600, D.SUCCESS), D.lp(-1, -2, dp(10)))
        } else for (sg in signals) {
            val row = D.horizontal(this).apply { gravity = Gravity.TOP }
            val color = when (sg.level) { 2 -> D.DANGER; 1 -> D.GOLD; else -> D.LAVENDER }
            row.addView(View(this).apply { background = D.solid(this@MainActivity, color, 5f) },
                LinearLayout.LayoutParams(dp(10), dp(10)).apply { topMargin = dp(5) })
            val tx = D.vertical(this).apply { setPadding(dp(12), 0, 0, 0) }
            tx.addView(D.text(this, sg.title, 15f, 700, color))
            tx.addView(D.text(this, sg.text, 13f, 500, D.TEXT2), D.lp(-1, -2, dp(3)))
            row.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
            sig.addView(row, D.lp(-1, -2, dp(14)))
        }
        col.addView(sig, D.lp(-1, -2, dp(12))); anim.add(sig)

        // По часам
        val watchNights = list.mapNotNull { it.watch }
        if (watchNights.isNotEmpty()) {
            val wcard = card()
            cardTitle(wcard, "По часам")
            val staged = watchNights.filter { it.hasStages && it.asleepMin > 0 }
            val row = D.horizontal(this)
            row.addView(tile("Глубокий сон", if (staged.isNotEmpty()) "${staged.map { it.deepMin * 100.0 / it.asleepMin }.average().toInt()}%" else "—", "в среднем"),
                LinearLayout.LayoutParams(0, -2, 1f))
            val hrs = watchNights.map { it.hrAvg }.filter { it > 0 }
            row.addView(tile("Пульс во сне", if (hrs.isNotEmpty()) "${hrs.average().toInt()}" else "—", "уд/мин в среднем", D.CORAL),
                LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(10) })
            wcard.addView(row, D.lp(-1, -2, dp(12)))
            col.addView(wcard, D.lp(-1, -2, dp(12))); anim.add(wcard)
        } else if (hcAvailable && !hcConnected) {
            val hc = card()
            cardTitle(hc, "Часы", "Фазы сна, пульс и кислород из Mi Fitness")
            hc.addView(D.ghostButton(this, "Подключить часы") { requestHealth() }, D.lp(-1, -2, dp(10)))
            col.addView(hc, D.lp(-1, -2, dp(12))); anim.add(hc)
        }

        // Длительность
        val bars = card()
        cardTitle(bars, "Длительность сна", "Нажми на столбик, чтобы открыть ночь")
        val bv = DurationBarsView(this)
        bv.set(list, statsDays, goal)
        bv.onNight = { n -> openNight(n.id) }
        bars.addView(bv, D.lp(-1, dp(170), dp(12)))
        col.addView(bars, D.lp(-1, -2, dp(12))); anim.add(bars)

        // Режим
        val sched = card()
        cardTitle(sched, "Режим", "Когда ложишься и встаёшь. Чем ровнее полосы, тем легче утро")
        val sv = ScheduleView(this)
        sv.set(list, statsDays)
        sched.addView(sv, D.lp(-1, dp(210), dp(12)))
        col.addView(sched, D.lp(-1, -2, dp(12))); anim.add(sched)

        // Самочувствие
        val moodCard = card()
        cardTitle(moodCard, "Сколько сна тебе нужно")
        val rated = all.filter { it.mood != null }
        if (rated.size >= 3) {
            val maxAvg = rated.groupBy { it.mood!! }.values.maxOf { g -> g.map { it.sleptMin }.average() }
            for ((m, label) in listOf(1 to "Бодро", 0 to "Нормально", -1 to "Тяжело")) {
                val g = rated.filter { it.mood == m }
                val row = D.horizontal(this)
                row.addView(FaceView(this, m).apply { chosen = true }, LinearLayout.LayoutParams(dp(30), dp(30)))
                val mid = D.vertical(this).apply { setPadding(dp(12), 0, dp(8), 0) }
                mid.addView(D.text(this, label, 14f, 700))
                val track = FrameLayout(this).apply { background = D.solid(this@MainActivity, D.withAlpha(Color.WHITE, 0.06f), 4f) }
                val fill = View(this).apply { background = D.solid(this@MainActivity, moodTint(m), 4f); pivotX = 0f }
                val frac = if (g.isEmpty()) 0f else (g.map { it.sleptMin }.average() / maxAvg).toFloat()
                track.addView(fill, FrameLayout.LayoutParams(-1, -1))
                fill.scaleX = 0f
                fill.animate().scaleX(frac).setStartDelay(500).setDuration(900).setInterpolator(D.EASE_OUT).start()
                mid.addView(track, D.lp(-1, dp(8), dp(6)))
                row.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(D.text(this,
                    if (g.isEmpty()) "—" else "${Fmt.duration(g.map { it.sleptMin }.average().toInt())}\n${g.size} ${Fmt.plural(g.size, "ночь", "ночи", "ночей")}",
                    12f, 600, D.TEXT2).apply { gravity = Gravity.END })
                moodCard.addView(row, D.lp(-1, -2, dp(14)))
            }
            val good = rated.filter { it.mood == 1 }
            if (good.size >= 2) {
                val need = good.map { it.sleptMin }.average().toInt()
                moodCard.addView(D.text(this, "Бодрым ты обычно просыпаешься после ${Fmt.duration(need)} сна — это ≈ ${Math.round(need / 90.0)} ${Fmt.plural(Math.round(need / 90.0).toInt(), "цикл", "цикла", "циклов")}", 14f, 600, D.GOLD), D.lp(-1, -2, dp(14)))
            }
        } else {
            moodCard.addView(D.text(this, "Оценивай утро на экране «Доброе утро». После трёх оценок здесь станет видно, сколько сна тебе нужно, чтобы просыпаться бодрым. Сейчас оценок: ${rated.size}.", 14f, 500, D.TEXT2), D.lp(-1, -2, dp(8)))
        }
        col.addView(moodCard, D.lp(-1, -2, dp(12))); anim.add(moodCard)

        // Храп за период
        val withSnoreData = list.filter { it.snore.isNotEmpty() }
        if (withSnoreData.isNotEmpty()) {
            val sc = card()
            cardTitle(sc, "Храп", "Минуты храпа по ночам")
            val row = D.horizontal(this)
            val avgS = withSnoreData.map { it.snoreMin }.average().toInt()
            val nightsWith = withSnoreData.count { it.snoreMin >= 5 }
            row.addView(tile("В среднем", if (avgS > 0) Fmt.duration(avgS) else "нет", "за ночь", D.CORAL), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(tile("Ночей с храпом", "$nightsWith из ${withSnoreData.size}", "≥ 5 минут"),
                LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(10) })
            sc.addView(row, D.lp(-1, -2, dp(12)))
            val rated = withSnoreData.filter { it.mood != null }
            val heavy = rated.filter { it.mood == -1 }
            val good = rated.filter { it.mood == 1 }
            if (heavy.size >= 2 && good.size >= 2) {
                val h = heavy.map { it.snoreMin }.average().toInt()
                val g = good.map { it.snoreMin }.average().toInt()
                if (h > g + 5) sc.addView(D.text(this, "В тяжёлые утра храпа больше: ${Fmt.duration(h)} против ${Fmt.duration(g)} в бодрые", 14f, 600, D.CORAL), D.lp(-1, -2, dp(12)))
            }
            col.addView(sc, D.lp(-1, -2, dp(12))); anim.add(sc)
        }

        // Умное окно
        val withWindow = list.filter { it.windowMin > 0 }
        if (withWindow.isNotEmpty()) {
            val caught = withWindow.filter { it.earlyMin > 0 }
            val sc = card()
            cardTitle(sc, "Умное окно")
            val row = D.horizontal(this)
            row.addView(tile("Поймало лёгкий сон", "${caught.size} из ${withWindow.size}", "ночей"), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(tile("Будит раньше", if (caught.isNotEmpty()) "${caught.map { it.earlyMin }.average().toInt()} мин" else "—", "в среднем"),
                LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(10) })
            sc.addView(row, D.lp(-1, -2, dp(12)))
            col.addView(sc, D.lp(-1, -2, dp(12))); anim.add(sc)
        }

        // Список ночей
        val nl = card()
        cardTitle(nl, "Ночи")
        if (list.isEmpty()) nl.addView(D.text(this, "За этот период ночей нет", 14f, 500, D.TEXT2), D.lp(-1, -2, dp(8)))
        for (n in list) {
            val row = D.horizontal(this).apply {
                setPadding(0, dp(12), 0, dp(12))
                D.pressable(this, 0.98f)
                setOnClickListener { openNight(n.id) }
            }
            val left = D.vertical(this)
            left.addView(D.text(this, shortDate(n.wakeAt) + if (n.source == "watch") "  ·  часы" else "", 15f, 700))
            left.addView(D.text(this, "${if (n.bedAt > 0) Fmt.hm(n.bedAt) else "—"} → ${Fmt.hm(n.wakeAt)}", 13f, 500, D.TEXT3), D.lp(-2, -2, dp(2)))
            row.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
            if (n.mood != null) row.addView(View(this).apply { background = D.solid(this@MainActivity, moodTint(n.mood!!), 5f) },
                LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(10) })
            row.addView(D.text(this, Fmt.duration(n.sleptMin), 16f, 700, if (n.sleptMin >= goal) D.GOLD else Color.WHITE))
            row.addView(IconView(this, IconView.Kind.CHEVRON, D.TEXT3), LinearLayout.LayoutParams(dp(24), dp(24)))
            nl.addView(row)
        }
        col.addView(nl, D.lp(-1, -2, dp(12))); anim.add(nl)

        D.staggerIn(this, anim, 40L, 50L)
        return scroll
    }

    private fun moodTint(m: Int) = when (m) { 1 -> D.SUCCESS; 0 -> D.LAVENDER; else -> D.DANGER }

    private fun openNight(id: Long) {
        nightId = id
        show(Screen.NIGHT, 1)
    }

    // =====================================================================
    // Одна ночь подробно
    // =====================================================================

    private fun buildNight(): View {
        val n = History.get(this, nightId)
        if (n == null) {
            current = Screen.STATS
            return buildStats()
        }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val col = D.vertical(this).apply { setPadding(dp(20), dp(8), dp(20), dp(32)) }
        scroll.addView(col)
        val anim = ArrayList<View>()

        val top = D.horizontal(this)
        val back = FrameLayout(this).apply {
            background = D.glass(this@MainActivity, 22f, 0.08f, 0.14f)
            addView(IconView(this@MainActivity, IconView.Kind.BACK, Color.WHITE), FrameLayout.LayoutParams(-1, -1))
            D.pressable(this)
            setOnClickListener { show(Screen.STATS, -1) }
        }
        top.addView(back, LinearLayout.LayoutParams(dp(46), dp(46)))
        val dateFull = SimpleDateFormat("EEEE, d MMMM", Locale("ru")).format(Date(n.wakeAt)).replaceFirstChar { it.uppercase() }
        top.addView(D.text(this, dateFull, 17f, 700).apply { setPadding(dp(14), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(top); anim.add(top)

        val hero = D.vertical(this)
        hero.addView(D.text(this, "СОН", 11f, 800, D.TEXT3).apply { letterSpacing = 0.18f })
        val big = D.text(this, Fmt.duration(n.sleptMin), 48f, 300)
        hero.addView(big, D.lp(-2, -2, dp(4)))
        hero.addView(D.text(this, "${if (n.bedAt > 0) Fmt.hm(n.bedAt) else "—"} → ${Fmt.hm(n.wakeAt)}", 16f, 600, D.LAVENDER), D.lp(-2, -2, dp(2)))
        col.addView(hero, D.lp(-1, -2, dp(22))); anim.add(hero)

        val tiles = D.horizontal(this)
        tiles.addView(tile("Циклов ≈", "${Math.round(n.sleptMin / 90.0)}", null), LinearLayout.LayoutParams(0, -2, 1f))
        tiles.addView(tile("Окно", if (n.windowMin > 0) "${n.windowMin} мин" else "выкл",
            if (n.earlyMin > 0) "на ${n.earlyMin} мин раньше" else if (n.windowMin > 0) "до конца окна" else null, D.GOLD),
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(10) })
        col.addView(tiles, D.lp(-1, -2, dp(16))); anim.add(tiles)

        // С часов
        val w = n.watch
        if (w != null) {
            val wc = watchCard(w)
            col.addView(wc, D.lp(-1, -2, dp(12))); anim.add(wc)
        } else if (hcAvailable && !hcConnected) {
            val hc = card()
            cardTitle(hc, "Фазы сна и пульс с часов")
            hc.addView(D.text(this, "Подключи Health Connect — сюда подтянутся данные Mi Fitness.", 13f, 500, D.TEXT2), D.lp(-1, -2, dp(6)))
            hc.addView(D.ghostButton(this, "Подключить часы") { requestHealth() }, D.lp(-1, -2, dp(10)))
            col.addView(hc, D.lp(-1, -2, dp(12))); anim.add(hc)
        } else if (hcConnected) {
            col.addView(D.text(this, "Данных с часов за эту ночь пока нет — они придут после синхронизации Mi Fitness.", 12f, 500, D.TEXT3), D.lp(-1, -2, dp(12)))
            col.addView(D.ghostButton(this, "Открыть Mi Fitness") { openMiFitness() }, D.lp(-1, -2, dp(8)))
            startTicker(45_000L) { if (watchMissingHere()) checkHealth(force = true) else stopTicker() }
        }

        // Спокойный / беспокойный
        val phase = card()
        cardTitle(phase, "Спокойный и беспокойный сон")
        if (n.minutes.size >= 10) {
            val r = Stats.restless(n.minutes)
            val busyPct = Math.round(r.count { it } * 100.0 / r.size).toInt()
            val strip = HypnoStripView(this)
            strip.set(r)
            phase.addView(strip, D.lp(-1, dp(30), dp(14)))
            val times = D.horizontal(this)
            val startT = if (n.trackStart > 0) n.trackStart else n.bedAt
            times.addView(D.text(this, Fmt.hm(startT), 11f, 600, D.TEXT3), LinearLayout.LayoutParams(0, -2, 1f))
            times.addView(D.text(this, Fmt.hm(startT + n.minutes.size * 60_000L), 11f, 600, D.TEXT3))
            phase.addView(times, D.lp(-1, -2, dp(4)))
            val legend = D.horizontal(this)
            fun key(color: Int, text: String) {
                legend.addView(View(this).apply { background = D.solid(this@MainActivity, color, 3f) }, LinearLayout.LayoutParams(dp(12), dp(12)))
                legend.addView(D.text(this, text, 13f, 600, D.TEXT2).apply { setPadding(dp(8), 0, dp(18), 0) })
            }
            key(D.LAVENDER_DEEP, "Спокойный ${100 - busyPct}%")
            key(D.GOLD, "Беспокойный $busyPct%")
            phase.addView(legend, D.lp(-1, -2, dp(14)))
            phase.addView(D.text(this, "Самый долгий спокойный отрезок — ${Fmt.duration(Stats.longestCalm(r))}", 14f, 600), D.lp(-1, -2, dp(12)))
            phase.addView(D.text(this, "Оценка по движениям телефона на кровати, а не медицинские фазы сна.", 12f, 500, D.TEXT3), D.lp(-1, -2, dp(8)))
        } else {
            phase.addView(D.text(this, "В эту ночь движения не записывались. Включи «Записывать сон каждую ночь» в настройках.", 14f, 500, D.TEXT2), D.lp(-1, -2, dp(8)))
        }
        col.addView(phase, D.lp(-1, -2, dp(12))); anim.add(phase)

        if (n.minutes.size >= 10) {
            val ch = card()
            cardTitle(ch, "Движения", "Пики — ворочался, золотая зона — умное окно")
            val chart = NightChartView(this)
            chart.set(n.minutes, if (n.trackStart > 0) n.trackStart else n.bedAt,
                if (n.windowMin > 0 && n.plannedWake > 0) n.plannedWake - n.windowMin * 60_000L else 0L, n.wakeAt)
            ch.addView(chart, D.lp(-1, dp(170), dp(12)))
            col.addView(ch, D.lp(-1, -2, dp(12))); anim.add(ch)
        }

        // Храп
        val clipsList = Snore.clips(filesDir, n.clipKey)
        if (n.snore.isNotEmpty() || clipsList.isNotEmpty()) {
            val sc = card()
            cardTitle(sc, "Храп")
            val sm = n.snoreMin
            val ep = Snore.episodes(n.snore)
            val tilesRow = D.horizontal(this)
            tilesRow.addView(tile("Храп", if (sm > 0) Fmt.duration(sm) else "нет",
                if (n.sleptMin > 0 && sm > 0) "${Math.round(sm * 100.0 / n.sleptMin)}% ночи" else null, D.CORAL), LinearLayout.LayoutParams(0, -2, 1f))
            tilesRow.addView(tile("Эпизодов", "$ep", if (ep > 0) "серий храпа" else null),
                LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(10) })
            sc.addView(tilesRow, D.lp(-1, -2, dp(12)))
            if (sm > 0) {
                val tl = SnoreTimelineView(this)
                tl.set(n.snore, if (n.clipKey > 0) n.clipKey else n.bedAt, n.minutes.size)
                sc.addView(tl, D.lp(-1, dp(90), dp(14)))
            }
            if (clipsList.isNotEmpty()) {
                sc.addView(D.text(this, "Записи", 14f, 700), D.lp(-1, -2, dp(16)))
                for (f in clipsList) sc.addView(clipRow(f), D.lp(-1, -2, dp(10)))
                sc.addView(D.text(this, "Голос или шум вместо храпа? Детектор пока учится — такие записи помогут его настроить.", 12f, 500, D.TEXT3), D.lp(-1, -2, dp(10)))
            }
            sc.addView(D.text(this, "Это не диагноз. Если храп громкий почти каждую ночь, с паузами в дыхании или дневной сонливостью — стоит показаться врачу.", 12f, 500, D.TEXT3), D.lp(-1, -2, dp(10)))
            col.addView(sc, D.lp(-1, -2, dp(12))); anim.add(sc)
        }

        // Оценка
        val mc = card()
        cardTitle(mc, "Как проснулся")
        val faces = D.horizontal(this)
        for ((m, label) in listOf(-1 to "Тяжело", 0 to "Нормально", 1 to "Бодро")) {
            val cell = D.vertical(this).apply { gravity = Gravity.CENTER_HORIZONTAL }
            val f = FaceView(this, m).apply { chosen = n.mood == m }
            cell.addView(f, LinearLayout.LayoutParams(dp(54), dp(54)))
            cell.addView(D.text(this, label, 12f, 600, D.TEXT2), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
            D.pressable(cell, 0.92f)
            cell.setOnClickListener {
                History.setMood(this, n.id, m)
                cell.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                n.mood = m
                for (k in 0 until faces.childCount) {
                    val fv = (faces.getChildAt(k) as LinearLayout).getChildAt(0) as FaceView
                    fv.chosen = fv === f
                }
                f.scaleX = 0.8f; f.scaleY = 0.8f
                f.animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
            }
            faces.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        mc.addView(faces, D.lp(-1, -2, dp(14)))
        col.addView(mc, D.lp(-1, -2, dp(12))); anim.add(mc)

        val del = D.ghostButton(this, "Удалить ночь", D.DANGER) {
            AlertDialog.Builder(this)
                .setMessage("Удалить эту ночь из статистики?")
                .setPositiveButton("Удалить") { _, _ ->
                    History.delete(this, n.id)
                    show(Screen.STATS, -1)
                }
                .setNegativeButton("Отмена", null)
                .show()
        }
        col.addView(del, D.lp(-1, -2, dp(20))); anim.add(del)

        D.staggerIn(this, anim, 60L, 55L)
        if (n.sleptMin > 0) {
            ValueAnimator.ofInt(0, n.sleptMin).apply {
                duration = 1100; startDelay = 250; interpolator = D.EASE_OUT
                addUpdateListener { big.text = Fmt.duration(it.animatedValue as Int) }
                start()
            }
        }
        return scroll
    }

    private fun clipRow(f: java.io.File): View {
        val row = D.horizontal(this).apply {
            background = D.glass(this@MainActivity, 18f, 0.05f, 0.09f)
            setPadding(dp(10), dp(10), dp(14), dp(10))
        }
        val btn = FrameLayout(this).apply { background = D.solid(this@MainActivity, D.CORAL, 20f) }
        fun setIcon(kind: IconView.Kind) {
            btn.removeAllViews()
            btn.addView(IconView(this, kind, D.INK), FrameLayout.LayoutParams(-1, -1))
        }
        setIcon(IconView.Kind.PLAY)
        D.pressable(btn, 0.9f)
        row.addView(btn, LinearLayout.LayoutParams(dp(40), dp(40)))
        val wave = WaveformView(this)
        wave.set(Snore.envelope(f, 48))
        row.addView(wave, LinearLayout.LayoutParams(0, dp(34), 1f).apply { leftMargin = dp(12); rightMargin = dp(12) })
        row.addView(D.text(this, Fmt.hm(Snore.clipTime(f)), 14f, 700, D.TEXT2))
        btn.setOnClickListener {
            val wasThis = playerStop != null && btn.tag == "playing"
            releasePlayer()
            if (wasThis) return@setOnClickListener
            try {
                val mp = android.media.MediaPlayer()
                mp.setDataSource(f.absolutePath)
                mp.prepare()
                mp.start()
                player = mp
                btn.tag = "playing"
                setIcon(IconView.Kind.PAUSE)
                playerStop = {
                    btn.tag = null
                    setIcon(IconView.Kind.PLAY)
                    wave.progress = 0f
                }
                mp.setOnCompletionListener { releasePlayer() }
                val t = object : Runnable {
                    override fun run() {
                        val p = player ?: return
                        try { wave.progress = p.currentPosition / p.duration.toFloat().coerceAtLeast(1f) } catch (_: Exception) {}
                        handler.postDelayed(this, 50L)
                    }
                }
                playerTick = t
                handler.post(t)
            } catch (e: Exception) {
                toast("Не удалось воспроизвести запись")
            }
        }
        return row
    }

    private fun releasePlayer() {
        playerTick?.let { handler.removeCallbacks(it) }
        playerTick = null
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
        val stop = playerStop
        playerStop = null
        stop?.invoke()
    }

    private fun melodyTitle(): String {
        val uri = prefs.alarmUri?.let { Uri.parse(it) }
            ?: android.media.RingtoneManager.getActualDefaultRingtoneUri(this, android.media.RingtoneManager.TYPE_ALARM)
            ?: return "Системная"
        return try {
            val t = android.media.RingtoneManager.getRingtone(this, uri)?.getTitle(this)
            if (prefs.alarmUri == null) "Системная${if (t != null) " · $t" else ""}" else t ?: "Своя"
        } catch (e: Exception) { "Системная" }
    }

    private fun pickMelody() {
        val current = prefs.alarmUri?.let { Uri.parse(it) }
            ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
        val i = Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER)
            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE, android.media.RingtoneManager.TYPE_ALARM)
            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TITLE, "Мелодия будильника")
            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, current)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, 10)
        } catch (e: Exception) { toast("Не удалось открыть выбор мелодии") }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 20) {
            hcConnected = false
            checkHealth(force = true, rebuild = true)
            return
        }
        if (requestCode == 10 && resultCode == RESULT_OK && data != null) {
            val uri: Uri? = data.getParcelableExtra(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            val isDefault = uri == null || uri == Settings.System.DEFAULT_ALARM_ALERT_URI
            prefs.alarmUri = if (isDefault) null else uri.toString()
            sheetRebuild?.invoke()
        }
    }

    private fun startFreeSleep() {
        if (prefs.snoreOn && !micGranted() && !prefs.askedMic) {
            prefs.askedMic = true
            pendingFree = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 4)
            return
        }
        AlarmScheduler.startFree(this)
        root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        show(Screen.FREE)
    }

    private fun buildFree(): View {
        val frame = FrameLayout(this)
        val col = D.vertical(this).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(16), dp(24), dp(20))
        }
        frame.addView(col, FrameLayout.LayoutParams(-1, -1))

        val statsLink = D.text(this, "Статистика", 14f, 700, D.LAVENDER).apply {
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = D.glass(this@MainActivity, 18f, 0.06f, 0.10f)
            D.pressable(this)
            setOnClickListener { show(Screen.STATS, 1) }
        }
        val moon = MoonView(this)
        val clock = D.text(this, "", 84f, 200).apply { gravity = Gravity.CENTER }
        val title = D.text(this, "Сон без будильника", 18f, 600, D.TEXT2).apply { gravity = Gravity.CENTER }
        val elapsed = D.text(this, "", 15f, 600, D.LAVENDER).apply { gravity = Gravity.CENTER }
        val pill = D.horizontal(this).apply {
            background = D.glass(this@MainActivity, 20f, 0.07f, 0.12f)
            setPadding(dp(14), dp(10), dp(16), dp(10))
        }
        val dot = View(this).apply { background = D.solid(this@MainActivity, D.SUCCESS, 5f) }
        val pillText = D.text(this, "", 14f, 600)
        pill.addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)))
        pill.addView(pillText, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        val pulse = D.loop(1800L) { t ->
            val a = 0.35f + 0.65f * (0.5f + 0.5f * kotlin.math.cos(t * 2 * Math.PI).toFloat())
            dot.alpha = a
            dot.scaleX = 0.8f + 0.3f * a
            dot.scaleY = dot.scaleX
        }
        frame.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { pulse.cancel() }
        })
        val hint = D.text(this, "Положи телефон на кровать рядом с подушкой.\nУтром нажми «Проснулся» — здесь или в уведомлении.", 14f, 500, D.TEXT3).apply { gravity = Gravity.CENTER }

        val wake = D.primaryButton(this, "Проснулся") {
            AlarmScheduler.finishFree(this, true)
            show(Screen.MORNING)
        }
        val row = D.horizontal(this)
        row.addView(D.ghostButton(this, "Затемнить") { enterDim() }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(D.ghostButton(this, "Не сохранять", D.DANGER) {
            AlertDialog.Builder(this)
                .setTitle("Остановить без сохранения?")
                .setMessage("Запись этой ночи не попадёт в статистику.")
                .setPositiveButton("Остановить") { _, _ ->
                    AlarmScheduler.finishFree(this, false)
                    show(Screen.HOME)
                }
                .setNegativeButton("Продолжить", null)
                .show()
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })

        col.addView(statsLink, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
        col.addView(View(this), LinearLayout.LayoutParams(1, 0, 0.6f))
        col.addView(moon, LinearLayout.LayoutParams(dp(200), dp(200)))
        col.addView(clock, D.lp(-1, -2, dp(4)))
        col.addView(title, D.lp(-1, -2, dp(8)))
        col.addView(elapsed, D.lp(-1, -2, dp(6)))
        col.addView(pill, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(20) })
        col.addView(hint, D.lp(-1, -2, dp(16)))
        col.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        col.addView(wake, D.lp(-1, dp(60)))
        col.addView(row, D.lp(-1, -2, dp(12)))

        D.staggerIn(this, listOf<View>(statsLink, moon, clock, title, elapsed, pill, hint, wake, row), 120L, 70L)

        startTicker(1_000L) {
            if (!prefs.freeSleep) {
                handler.post { route() }
            } else {
                val now = System.currentTimeMillis()
                clock.text = Fmt.hm(now)
                val min = ((now - prefs.freeStartAt) / 60_000L).toInt().coerceAtLeast(0)
                elapsed.text = if (min < 1) "запись началась" else "в постели ${Fmt.duration(min)}"
                val tracking = SleepTrackService.running
                pillText.text = when {
                    tracking && SleepTrackService.listening -> "Записываю сон и храп"
                    tracking -> "Записываю сон"
                    else -> "Запись остановлена — нажми «Проснулся»"
                }
                dot.background = D.solid(this, if (tracking) D.SUCCESS else D.GOLD, 5f)
            }
        }
        return frame
    }

    private fun requestHealth() {
        var bgOk = false
        bg({ bgOk = HealthLink.backgroundSupported(this) }) {
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(HealthLink.requestIntent(this, bgOk), 20)
            } catch (e: Exception) {
                if (!openSettings(HealthLink.settingsIntent())) toast("Не удалось открыть Health Connect")
            }
        }
    }

    /** Карточка «С часов»: фазы, пульс, кислород. */
    private fun watchCard(w: WatchData): View {
        val c = card()
        cardTitle(c, "С часов", "Фазы — оценка часов по пульсу и движению")
        if (w.hasStages) {
            val hyp = HypnogramView(this)
            hyp.set(w)
            c.addView(hyp, D.lp(-1, dp(130), dp(12)))
            val total = w.asleepMin.coerceAtLeast(1)
            val row1 = D.horizontal(this)
            row1.addView(stageTile("Глубокий", w.deepMin, total, HypnogramView.C_DEEP), LinearLayout.LayoutParams(0, -2, 1f))
            row1.addView(stageTile("Лёгкий", w.lightMin, total, HypnogramView.C_LIGHT), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
            row1.addView(stageTile("REM", w.remMin, total, HypnogramView.C_REM), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
            c.addView(row1, D.lp(-1, -2, dp(12)))
            c.addView(D.text(this, "Пробуждений: ${w.awakenings} · без сна в постели ${Fmt.duration(w.awakeMin)}", 13f, 600, D.TEXT2), D.lp(-1, -2, dp(10)))
        } else {
            c.addView(D.text(this, "Часы передали только начало и конец сна, без фаз. Включи в Mi Fitness постоянный пульс и расширенный мониторинг сна.", 13f, 500, D.TEXT2), D.lp(-1, -2, dp(10)))
        }
        if (w.hrAvg > 0) {
            c.addView(D.text(this, "Пульс во сне: мин ${w.hrMin} · средний ${w.hrAvg} уд/мин", 14f, 700), D.lp(-1, -2, dp(16)))
            val hl = HeartLineView(this)
            hl.set(w.hr, w.start)
            c.addView(hl, D.lp(-1, dp(90), dp(8)))
        }
        val spoAvg = w.spoAvg
        if (spoAvg != null) {
            val low = w.spoLow
            c.addView(D.text(this, "Кислород (SpO₂): средний ${spoAvg.toInt()}% · мин ${w.spoMin?.toInt()}%" +
                if (low > 0) " · ниже 90%: $low ${Fmt.plural(low, "замер", "замера", "замеров")}" else "",
                14f, 700, if (low > 0) D.CORAL else Color.WHITE), D.lp(-1, -2, dp(14)))
        }
        return c
    }

    private fun stageTile(label: String, min: Int, total: Int, color: Int): LinearLayout = D.vertical(this).apply {
        background = D.glass(this@MainActivity, 16f, 0.05f, 0.09f)
        setPadding(dp(10), dp(10), dp(10), dp(10))
        val head = D.horizontal(this@MainActivity)
        head.addView(View(this@MainActivity).apply { background = D.solid(this@MainActivity, color, 4f) }, LinearLayout.LayoutParams(dp(8), dp(8)))
        head.addView(D.text(this@MainActivity, label, 12f, 600, D.TEXT2).apply { setPadding(dp(6), 0, 0, 0) })
        addView(head)
        addView(D.text(this@MainActivity, Fmt.duration(min), 15f, 700), D.lp(-2, -2, dp(4)))
        addView(D.text(this@MainActivity, "${Math.round(min * 100.0 / total)}%", 12f, 600, D.TEXT3), D.lp(-2, -2, dp(2)))
    }

    /** Проснулся раньше будильника: снять его, сохранить ночь, показать утро. */
    private fun wakeEarly() {
        val test = prefs.isTest
        AlarmScheduler.wakeEarly(this)
        root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        show(if (test) Screen.HOME else Screen.MORNING)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
