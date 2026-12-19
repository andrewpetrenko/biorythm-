package app.bioritm

import android.content.Context
import android.content.SharedPreferences

/** Всё состояние будильника хранится здесь, чтобы пережить выгрузку и перезагрузку. */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("bioritm", Context.MODE_PRIVATE)

    /** Время, когда будильник реально должен зазвонить (с учётом «отложить»). 0 — нет. */
    var nextFireAt: Long
        get() = sp.getLong("nextFireAt", 0L)
        set(v) = sp.edit().putLong("nextFireAt", v).apply()

    /** Целевое время подъёма (конец умного окна). */
    var wakeAt: Long
        get() = sp.getLong("wakeAt", 0L)
        set(v) = sp.edit().putLong("wakeAt", v).apply()

    /** Длина умного окна у текущего будильника, минут. 0 — обычный будильник. */
    var activeWindowMin: Int
        get() = sp.getInt("activeWindowMin", 0)
        set(v) = sp.edit().putInt("activeWindowMin", v).apply()

    var snoozed: Boolean
        get() = sp.getBoolean("snoozed", false)
        set(v) = sp.edit().putBoolean("snoozed", v).apply()

    /** Сработало ли умное окно раньше конца (для статуса). */
    var smartTriggered: Boolean
        get() = sp.getBoolean("smartTriggered", false)
        set(v) = sp.edit().putBoolean("smartTriggered", v).apply()

    /** Выбранная по умолчанию длина умного окна. */
    var windowSetting: Int
        get() = sp.getInt("windowSetting", 30)
        set(v) = sp.edit().putInt("windowSetting", v).apply()

    /** Последнее выбранное «встать к» в минутах от полуночи. */
    var targetMinutes: Int
        get() = sp.getInt("targetMinutes", 7 * 60)
        set(v) = sp.edit().putInt("targetMinutes", v).apply()

    fun clearAlarm() {
        sp.edit()
            .putLong("nextFireAt", 0L)
            .putLong("wakeAt", 0L)
            .putInt("activeWindowMin", 0)
            .putBoolean("snoozed", false)
            .putBoolean("smartTriggered", false)
            .apply()
    }
}
