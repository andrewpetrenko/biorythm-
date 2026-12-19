package app.bioritm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

object Notifs {
    const val CH_RING = "ring"
    const val CH_TRACK = "track"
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
        val track = NotificationChannel(CH_TRACK, "Слежение за сном", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Работает ночью в режиме умного окна"
            setSound(null, null)
        }
        nm.createNotificationChannel(ring)
        nm.createNotificationChannel(track)
    }
}
