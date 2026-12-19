package app.bioritm

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Умное окно: всю ночь считает движения по акселерометру (телефон лежит на кровати).
 * Внутри окна, когда движений заметно больше обычного для этой ночи (поверхностный сон),
 * будит раньше. Если не поймал момент — звонит жёсткий будильник в конце окна.
 */
class SleepTrackService : Service(), SensorEventListener {

    companion object {
        private const val EXTRA_START = "start"
        private const val EXTRA_END = "end"
        private const val EXTRA_SMART = "smart"
        private const val MOVE_THRESHOLD = 0.12f   // м/с², изменение модуля ускорения
        private const val SKIP_FIRST_MIN = 20       // засыпание не учитываем в «норме»

        @Volatile var running = false
            private set

        fun start(ctx: Context, windowStart: Long, windowEnd: Long, smart: Boolean) {
            val i = Intent(ctx, SleepTrackService::class.java)
                .putExtra(EXTRA_START, windowStart)
                .putExtra(EXTRA_END, windowEnd)
                .putExtra(EXTRA_SMART, smart)
            ctx.startForegroundService(i)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, SleepTrackService::class.java))
        }

        /** Решение «пора будить»: последние 2 минуты против типичной активности за ночь. */
        fun isLightSleep(minutes: List<Int>): Boolean {
            if (minutes.size < 2) return false
            val last2 = minutes[minutes.size - 1] + minutes[minutes.size - 2]
            val history = minutes.dropLast(2).drop(SKIP_FIRST_MIN)
            val threshold = if (history.size >= 30) {
                val sorted = history.sorted()
                val p75 = sorted[(sorted.size * 3) / 4]
                max(4, p75 * 3 + 2)
            } else 6
            return last2 >= threshold
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var sensorManager: SensorManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val minuteCounts = ArrayList<Int>()
    @Volatile private var currentCount = 0
    private var prevMag = Float.NaN
    private var windowStart = 0L
    private var windowEnd = 0L
    private var smart = true

    private val tick = object : Runnable {
        override fun run() {
            minuteCounts.add(currentCount)
            currentCount = 0
            Prefs(this@SleepTrackService).nightData = minuteCounts.joinToString(",")
            val now = System.currentTimeMillis()
            when {
                now >= windowEnd -> stopSelf() // жёсткий будильник уже на подходе
                smart && now >= windowStart && isLightSleep(minuteCounts) -> {
                    AlarmScheduler.fireSoon(this@SleepTrackService)
                    stopSelf()
                }
                else -> handler.postDelayed(this, 60_000L)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val p = Prefs(this)
        windowEnd = intent?.getLongExtra(EXTRA_END, 0L)?.takeIf { it > 0 } ?: p.wakeAt
        windowStart = intent?.getLongExtra(EXTRA_START, 0L)?.takeIf { it > 0 }
            ?: (windowEnd - p.activeWindowMin * 60_000L)
        smart = intent?.getBooleanExtra(EXTRA_SMART, p.activeWindowMin > 0) ?: (p.activeWindowMin > 0)
        if (windowEnd <= System.currentTimeMillis()) { stopSelf(); return START_NOT_STICKY }

        Notifs.ensureChannels(this)
        if (!goForeground()) { stopSelf(); return START_NOT_STICKY }
        if (running) return START_REDELIVER_INTENT
        running = true
        if (p.trackStartAt == 0L) p.trackStartAt = System.currentTimeMillis()

        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bioritm:sleep").apply {
            acquire(windowEnd - System.currentTimeMillis() + 10 * 60_000L)
        }
        sensorManager = getSystemService(SensorManager::class.java)
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        handler.postDelayed(tick, 60_000L)
        return START_REDELIVER_INTENT
    }

    private fun goForeground(): Boolean {
        val n = buildNotification()
        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                try {
                    startForeground(Notifs.ID_TRACK, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
                } catch (e: Exception) {
                    startForeground(Notifs.ID_TRACK, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                }
            } else {
                startForeground(Notifs.ID_TRACK, n)
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun buildNotification(): Notification {
        val f = SimpleDateFormat("HH:mm", Locale.getDefault())
        val open = PendingIntent.getActivity(
            this, 30, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, Notifs.CH_TRACK)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (smart) "Слежу за сном" else "Записываю сон")
            .setContentText(
                if (smart) "Разбужу между ${f.format(Date(windowStart))} и ${f.format(Date(windowEnd))}. Телефон — на кровать, лучше на зарядке"
                else "Будильник в ${f.format(Date(windowEnd))}. Телефон — на кровать, лучше на зарядке"
            )
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
        val mag = sqrt(x * x + y * y + z * z)
        if (!prevMag.isNaN() && abs(mag - prevMag) > MOVE_THRESHOLD) currentCount++
        prevMag = mag
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        sensorManager?.unregisterListener(this)
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        running = false
        super.onDestroy()
    }
}
