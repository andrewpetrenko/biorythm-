package app.bioritm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Будильник ставится через AlarmManager.setAlarmClock(): система сама разбудит
 * приложение в нужное время, даже если оно выгружено, а телефон в режиме Doze.
 */
object AlarmScheduler {
    const val ACTION_FIRE = "app.bioritm.FIRE"
    const val ACTION_CANCEL = "app.bioritm.CANCEL"
    private const val REQ_FIRE = 1
    private const val REQ_SHOW = 2

    private fun firePending(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, REQ_FIRE,
            Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_FIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun showPending(ctx: Context): PendingIntent =
        PendingIntent.getActivity(
            ctx, REQ_SHOW,
            Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    fun canSchedule(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        return android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    }

    /** Низкоуровневая постановка звонка на конкретное время. */
    fun scheduleAt(ctx: Context, time: Long): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java)
        return try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(time, showPending(ctx)), firePending(ctx))
            Prefs(ctx).nextFireAt = time
            true
        } catch (e: SecurityException) {
            false
        }
    }

    /** Поставить будильник. windowMin > 0 — включить умное окно перед wakeAt. */
    fun setAlarm(ctx: Context, wakeAt: Long, windowMin: Int, test: Boolean = false): Boolean {
        SleepTrackService.stop(ctx)
        val p = Prefs(ctx)
        p.clearAlarm()
        p.alarmSetAt = System.currentTimeMillis()
        p.trackStartAt = 0L
        p.nightData = ""
        p.snoreData = ""
        p.isTest = test
        // Жёсткий будильник на конец окна ставится всегда — это страховка.
        if (!scheduleAt(ctx, wakeAt)) return false
        p.wakeAt = wakeAt
        p.activeWindowMin = windowMin
        Notifs.showStatus(ctx)
        val micOk = p.snoreOn && ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!test && (windowMin > 0 || p.alwaysTrack || micOk)) {
            SleepTrackService.start(ctx, wakeAt - windowMin * 60_000L, wakeAt, windowMin > 0)
        }
        return true
    }

    /** Умное окно поймало лёгкий сон — звоним прямо сейчас через тот же механизм. */
    fun fireSoon(ctx: Context) {
        Prefs(ctx).smartTriggered = true
        scheduleAt(ctx, System.currentTimeMillis() + 1_000L)
    }

    fun snooze(ctx: Context) {
        val p = Prefs(ctx)
        p.activeWindowMin = 0
        p.snoozed = true
        scheduleAt(ctx, System.currentTimeMillis() + p.snoozeMin * 60_000L)
        Notifs.showStatus(ctx)
    }

    /** Начать сон без будильника: только запись движений и храпа, до 16 часов. */
    fun startFree(ctx: Context) {
        SleepTrackService.stop(ctx)
        ctx.getSystemService(AlarmManager::class.java).cancel(firePending(ctx))
        val p = Prefs(ctx)
        p.clearAlarm()
        val now = System.currentTimeMillis()
        p.alarmSetAt = now
        p.trackStartAt = 0L
        p.nightData = ""
        p.snoreData = ""
        p.freeSleep = true
        p.freeStartAt = now
        p.pendingMorning = false
        Notifs.showStatus(ctx)
        val end = now + 16 * 3_600_000L
        SleepTrackService.start(ctx, end, end, false)
    }

    /**
     * Проснулся раньше будильника: снять будильник, сохранить ночь и запустить
     * подтягивание данных с часов. Тестовый звонок просто отменяется.
     */
    fun wakeEarly(ctx: Context) {
        val p = Prefs(ctx)
        if (!p.isTest) {
            p.saveMorningSnapshot(System.currentTimeMillis())
            try { History.add(ctx, History.fromPrefs(p)) } catch (_: Exception) {}
            HcSync.schedule(ctx, p.mDismissedAt, 0, 5)
        }
        cancel(ctx)
    }

    /** «Проснулся»: сохранить ночь (если save) и остановить запись. */
    fun finishFree(ctx: Context, save: Boolean) {
        val p = Prefs(ctx)
        if (!p.freeSleep) return
        if (save) {
            p.saveMorningSnapshot(System.currentTimeMillis())
            try { History.add(ctx, History.fromPrefs(p)) } catch (_: Exception) {}
            HcSync.schedule(ctx, p.mDismissedAt, 0, 5)
        }
        p.freeSleep = false
        SleepTrackService.stop(ctx)
        Notifs.clearStatus(ctx)
    }

    fun cancel(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java).cancel(firePending(ctx))
        SleepTrackService.stop(ctx)
        Prefs(ctx).clearAlarm()
        Notifs.clearStatus(ctx)
    }
}
