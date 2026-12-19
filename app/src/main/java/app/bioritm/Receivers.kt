package app.bioritm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Срабатывание будильника от системы. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AlarmScheduler.ACTION_CANCEL) {
            AlarmScheduler.cancel(context)
            return
        }
        if (intent.action != AlarmScheduler.ACTION_FIRE) return
        SleepTrackService.stop(context)
        Notifs.clearStatus(context)
        RingService.start(context)
    }
}

/** После перезагрузки или обновления приложения ставим будильник заново. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val p = Prefs(context)
        val next = p.nextFireAt
        if (next <= 0L) return
        val now = System.currentTimeMillis()
        when {
            next > now -> {
                AlarmScheduler.scheduleAt(context, next)
                Notifs.showStatus(context)
                // Слежение за сном после перезагрузки не восстанавливаем:
                // остаётся жёсткий будильник на конец окна.
            }
            now - next < 30 * 60_000L -> AlarmScheduler.scheduleAt(context, now + 2_000L) // пропущенный звонок
            else -> p.clearAlarm()
        }
    }
}
