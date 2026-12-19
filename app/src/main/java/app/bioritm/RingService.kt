package app.bioritm

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings

/** Звонит: мелодия с плавным нарастанием, вибрация, полноэкранный экран поверх блокировки. */
class RingService : Service() {

    companion object {
        const val ACTION_DISMISS = "app.bioritm.DISMISS"
        const val ACTION_SNOOZE = "app.bioritm.SNOOZE"
        private const val AUTO_SNOOZE_MS = 10 * 60_000L

        @Volatile var isRinging = false
            private set

        /** Экран будильника подписывается, чтобы закрыться, когда звонок остановлен. */
        var onStopped: (() -> Unit)? = null

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, RingService::class.java))
        }

        fun send(ctx: Context, action: String) {
            ctx.startService(Intent(ctx, RingService::class.java).setAction(action))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var volume = 0.03f
    private var rampStart = 0L
    private var rampMs = 60_000L
    private var vibStage = -1

    /** Нарастание: громкость по кривой (t/T)^1.6 — на слух равномерно; вибрация в 3 ступени. */
    private val ramp = object : Runnable {
        override fun run() {
            val t = ((System.currentTimeMillis() - rampStart).toFloat() / rampMs).coerceIn(0f, 1f)
            volume = 0.03f + 0.97f * Math.pow(t.toDouble(), 1.6).toFloat()
            try { player?.setVolume(volume, volume) } catch (_: Exception) {}
            val stage = when { t < 0.34f -> 0; t < 0.67f -> 1; else -> 2 }
            if (stage != vibStage) applyVibration(stage)
            if (t < 1f) handler.postDelayed(this, 500L)
        }
    }

    private val autoSnooze = Runnable { snooze() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISMISS -> { dismiss(); return START_NOT_STICKY }
            ACTION_SNOOZE -> { snooze(); return START_NOT_STICKY }
        }
        Notifs.ensureChannels(this)
        startForeground(Notifs.ID_RING, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        if (!isRinging) {
            isRinging = true
            val p = Prefs(this)
            rampMs = p.rampSec * 1000L
            rampStart = System.currentTimeMillis()
            if (p.soundMode != 2) startSound()
            if (p.soundMode != 1) startVibration()
            if (rampMs > 0) handler.post(ramp) else { volume = 1f; player?.setVolume(1f, 1f) }
            handler.postDelayed(autoSnooze, AUTO_SNOOZE_MS)
            // Если экран включён и разблокирован, пробуем открыть экран будильника сразу
            try {
                startActivity(Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {}
        }
        return START_STICKY
    }

    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val full = PendingIntent.getActivity(
            this, 20,
            Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags
        )
        val dismiss = PendingIntent.getService(
            this, 21, Intent(this, RingService::class.java).setAction(ACTION_DISMISS), flags
        )
        val snooze = PendingIntent.getService(
            this, 22, Intent(this, RingService::class.java).setAction(ACTION_SNOOZE), flags
        )
        val icon = Icon.createWithResource(this, android.R.drawable.ic_lock_idle_alarm)
        val text = if (Prefs(this).smartTriggered) "Лёгкий сон — самое время вставать" else "Пора вставать"
        return Notification.Builder(this, Notifs.CH_RING)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Биоритм")
            .setContentText(text)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .addAction(Notification.Action.Builder(icon, "Отложить ${Prefs(this).snoozeMin} мин", snooze).build())
            .addAction(Notification.Action.Builder(icon, "Выключить", dismiss).build())
            .build()
    }

    private fun alarmUri(): Uri? =
        Prefs(this).alarmUri?.let { Uri.parse(it) }
            ?: RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)

    private fun startSound() {
        // Если громкость будильников на нуле — поднимаем, иначе проспишь
        val am = getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        if (am.getStreamVolume(AudioManager.STREAM_ALARM) < max / 3) {
            try { am.setStreamVolume(AudioManager.STREAM_ALARM, (max * 0.7f).toInt().coerceAtLeast(1), 0) } catch (_: Exception) {}
        }
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        for (uri in listOfNotNull(alarmUri(), Settings.System.DEFAULT_ALARM_ALERT_URI, Settings.System.DEFAULT_RINGTONE_URI)) {
            try {
                val mp = MediaPlayer()
                mp.setAudioAttributes(attrs)
                mp.setDataSource(this, uri)
                mp.isLooping = true
                val v0 = if (rampMs > 0) volume else 1f
                mp.setVolume(v0, v0)
                mp.prepare()
                mp.start()
                player = mp
                return
            } catch (_: Exception) {
                // пробуем следующую мелодию
            }
        }
    }

    private fun startVibration() {
        val v: Vibrator = if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        vibrator = v
        applyVibration(if (rampMs > 0) 0 else 2)
    }

    /** Ступень вибрации: 0 — мягкие короткие импульсы, 2 — сильные длинные. */
    private fun applyVibration(stage: Int) {
        vibStage = stage
        val v = vibrator ?: return
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        val effect = if (v.hasAmplitudeControl()) {
            when (stage) {
                0 -> VibrationEffect.createWaveform(longArrayOf(0, 250, 1500), intArrayOf(0, 70, 0), 0)
                1 -> VibrationEffect.createWaveform(longArrayOf(0, 450, 900), intArrayOf(0, 150, 0), 0)
                else -> VibrationEffect.createWaveform(longArrayOf(0, 700, 600), intArrayOf(0, 255, 0), 0)
            }
        } else {
            when (stage) {
                0 -> VibrationEffect.createWaveform(longArrayOf(0, 200, 1500), 0)
                1 -> VibrationEffect.createWaveform(longArrayOf(0, 400, 900), 0)
                else -> VibrationEffect.createWaveform(longArrayOf(0, 700, 600), 0)
            }
        }
        try {
            v.cancel()
            @Suppress("DEPRECATION")
            v.vibrate(effect, attrs)
        } catch (_: Exception) {}
    }

    private fun stopAll() {
        handler.removeCallbacksAndMessages(null)
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
        try { vibrator?.cancel() } catch (_: Exception) {}
        isRinging = false
        onStopped?.invoke()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun dismiss() {
        val p = Prefs(this)
        if (!p.isTest) {
            p.saveMorningSnapshot(System.currentTimeMillis())
            try { History.add(this, History.fromPrefs(p)) } catch (_: Exception) {}
            HcSync.schedule(this, p.mDismissedAt, 0, 5)
        }
        AlarmScheduler.cancel(this)
        stopAll()
    }

    private fun snooze() {
        AlarmScheduler.snooze(this)
        stopAll()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try { player?.release() } catch (_: Exception) {}
        try { vibrator?.cancel() } catch (_: Exception) {}
        isRinging = false
        super.onDestroy()
    }
}
