package app.bioritm

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * После пробуждения часы попадают в Health Connect не сразу: сначала Mi Fitness должен
 * синхронизироваться. Поэтому несколько раз проверяем в фоне (каждые 10 минут, до 2 часов)
 * и, как только данные появились, присылаем короткий итог ночи.
 */
object HcSync {
    private const val ACTION = "app.bioritm.HC_SYNC"
    private const val EXTRA_NIGHT = "night"
    private const val EXTRA_TRY = "try"
    private const val MAX_TRIES = 12
    const val CH_REPORT = "report"
    private const val ID_REPORT = 12

    fun schedule(ctx: Context, nightId: Long, attempt: Int = 0, delayMin: Int = 10) {
        if (attempt >= MAX_TRIES) return
        val i = Intent(ctx, HcSyncReceiver::class.java).setAction(ACTION)
            .putExtra(EXTRA_NIGHT, nightId).putExtra(EXTRA_TRY, attempt)
        val pi = PendingIntent.getBroadcast(ctx, 40, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + delayMin * 60_000L, pi)
    }

    /** Одна попытка. true — данные часов для ночи получены. */
    fun runOnce(ctx: Context, nightId: Long): Boolean {
        if (History.get(ctx, nightId)?.watch != null) return true
        HealthLink.sync(ctx, 3)
        Prefs(ctx).lastHcSync = System.currentTimeMillis()
        val n = History.get(ctx, nightId) ?: return false
        val w = n.watch ?: return false
        notifyReady(ctx, n, w)
        return true
    }

    private fun notifyReady(ctx: Context, n: Night, w: WatchData) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_REPORT, "Итоги ночи", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null); enableVibration(false); setShowBadge(false)
        })
        val parts = ArrayList<String>()
        if (w.hasStages) parts.add("глубокий ${Fmt.duration(w.deepMin)}, REM ${Fmt.duration(w.remMin)}")
        if (w.hrAvg > 0) parts.add("пульс ${w.hrAvg}")
        w.spoMin?.let { parts.add("SpO₂ мин ${it.toInt()}%") }
        val open = PendingIntent.getActivity(ctx, 41, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try {
            nm.notify(ID_REPORT, Notification.Builder(ctx, CH_REPORT)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("Ночь с часов: ${Fmt.duration(n.sleptMin)} сна")
                .setContentText(parts.joinToString(" · ").ifEmpty { "Данные с часов подтянулись" })
                .setContentIntent(open)
                .setAutoCancel(true)
                .build())
        } catch (_: SecurityException) {}
    }

    fun handle(ctx: Context, intent: Intent) {
        val night = intent.getLongExtra(EXTRA_NIGHT, 0L)
        val attempt = intent.getIntExtra(EXTRA_TRY, 0)
        if (night == 0L) return
        val ok = try { runOnce(ctx, night) } catch (e: Exception) { false }
        if (!ok) schedule(ctx, night, attempt + 1)
    }
}

class HcSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            try { HcSync.handle(context.applicationContext, intent) } finally { pending.finish() }
        }.start()
    }
}
