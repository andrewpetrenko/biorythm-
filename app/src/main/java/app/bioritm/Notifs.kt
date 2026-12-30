package app.bioritm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon

object Notifs {
    const val CH_RING = "ring"
    /** Новый канал «статус»: обычная важность без звука — иначе Pixel прячет значок «тихих» уведомлений. */
    const val CH_TRACK = "status"
    const val ID_RING = 10
    const val ID_TRACK = 11

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val ring = NotificationChannel(CH_RING, "Будильник", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Звонок будильника"
            setSound(null, null) // звук играет сам сервис
            enableVibration(false)
            setBypassDnd(true)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        val track = NotificationChannel(CH_TRACK, "Статус будильника", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Значок в строке состояния, пока будильник включён"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        try { nm.deleteNotificationChannel("track") } catch (_: Exception) {}
        nm.createNotificationChannel(ring)
        nm.createNotificationChannel(track)
    }

    /** Уведомление-статус: значок в строке состояния и живой обратный отсчёт. */
    const val ACTION_WAKE = "app.bioritm.WAKE"

    fun buildStatus(ctx: Context, extra: String?): Notification {
        val p = Prefs(ctx)
        if (p.freeSleep) return buildFree(ctx, extra)
        val next = p.nextFireAt
        val w = p.activeWindowMin
        val title = when {
            p.isTest -> "Тестовый звонок в ${Fmt.hm(next)}"
            p.snoozed -> "Отложен до ${Fmt.hm(next)}"
            w > 0 -> "Подъём ${Fmt.hm(p.wakeAt - w * 60_000L)}–${Fmt.hm(p.wakeAt)}"
            else -> "Будильник на ${Fmt.hm(next)}"
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(ctx, 30, Intent(ctx, MainActivity::class.java), flags)
        val cancel = PendingIntent.getBroadcast(ctx, 31,
            Intent(ctx, AlarmReceiver::class.java).setAction(AlarmScheduler.ACTION_CANCEL), flags)
        val icon = Icon.createWithResource(ctx, android.R.drawable.ic_lock_idle_alarm)
        val wakeEarly = PendingIntent.getActivity(ctx, 33,
            Intent(ctx, MainActivity::class.java).setAction(ACTION_WAKE).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        return Notification.Builder(ctx, CH_TRACK)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(extra ?: "Коснись, чтобы открыть Биоритм")
            .setWhen(next)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(icon, "Проснулся", wakeEarly).build())
            .addAction(Notification.Action.Builder(icon, "Отменить будильник", cancel).build())
            .build()
    }

    private fun buildFree(ctx: Context, extra: String?): Notification {
        val p = Prefs(ctx)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(ctx, 30, Intent(ctx, MainActivity::class.java), flags)
        val wake = PendingIntent.getActivity(ctx, 32,
            Intent(ctx, MainActivity::class.java).setAction(ACTION_WAKE).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val icon = Icon.createWithResource(ctx, android.R.drawable.ic_lock_idle_alarm)
        return Notification.Builder(ctx, CH_TRACK)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Сон без будильника")
            .setContentText(extra ?: "Нажми «Проснулся», когда встанешь")
            .setWhen(p.freeStartAt)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(icon, "Проснулся", wake).build())
            .build()
    }

    fun showStatus(ctx: Context) {
        val pp = Prefs(ctx)
        if (!pp.freeSleep && pp.nextFireAt <= System.currentTimeMillis()) return
        ensureChannels(ctx)
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(ID_TRACK, buildStatus(ctx, null))
        } catch (_: SecurityException) {}
    }

    fun clearStatus(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).cancel(ID_TRACK)
    }
}
