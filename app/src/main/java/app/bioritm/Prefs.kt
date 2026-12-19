package app.bioritm

import android.content.Context
import android.content.SharedPreferences

/** Всё состояние хранится здесь, чтобы пережить выгрузку и перезагрузку. */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("bioritm", Context.MODE_PRIVATE)

    private fun long(k: String, d: Long = 0L) = sp.getLong(k, d)
    private fun int(k: String, d: Int) = sp.getInt(k, d)
    private fun bool(k: String, d: Boolean = false) = sp.getBoolean(k, d)
    private fun put(block: SharedPreferences.Editor.() -> Unit) = sp.edit().apply(block).apply()

    // ---- текущий будильник ----
    /** Когда будильник реально зазвонит (с учётом «отложить»). 0 — нет. */
    var nextFireAt: Long get() = long("nextFireAt"); set(v) = put { putLong("nextFireAt", v) }
    /** Целевое время подъёма (конец умного окна). */
    var wakeAt: Long get() = long("wakeAt"); set(v) = put { putLong("wakeAt", v) }
    var activeWindowMin: Int get() = int("activeWindowMin", 0); set(v) = put { putInt("activeWindowMin", v) }
    var snoozed: Boolean get() = bool("snoozed"); set(v) = put { putBoolean("snoozed", v) }
    var smartTriggered: Boolean get() = bool("smartTriggered"); set(v) = put { putBoolean("smartTriggered", v) }
    var isTest: Boolean get() = bool("isTest"); set(v) = put { putBoolean("isTest", v) }
    var alarmSetAt: Long get() = long("alarmSetAt"); set(v) = put { putLong("alarmSetAt", v) }

    // ---- данные ночи ----
    var trackStartAt: Long get() = long("trackStartAt"); set(v) = put { putLong("trackStartAt", v) }
    /** Движения по минутам, через запятую. */
    var nightData: String get() = sp.getString("nightData", "") ?: ""; set(v) = put { putString("nightData", v) }

    // ---- утро ----
    var pendingMorning: Boolean get() = bool("pendingMorning"); set(v) = put { putBoolean("pendingMorning", v) }
    var mDismissedAt: Long get() = long("mDismissedAt"); set(v) = put { putLong("mDismissedAt", v) }
    var mPlannedWake: Long get() = long("mPlannedWake"); set(v) = put { putLong("mPlannedWake", v) }
    var mWindowMin: Int get() = int("mWindowMin", 0); set(v) = put { putInt("mWindowMin", v) }
    var mSmart: Boolean get() = bool("mSmart"); set(v) = put { putBoolean("mSmart", v) }
    var mBedAt: Long get() = long("mBedAt"); set(v) = put { putLong("mBedAt", v) }
    var mTrackStart: Long get() = long("mTrackStart"); set(v) = put { putLong("mTrackStart", v) }
    /** История оценок: «время:оценка;…». */
    var moodLog: String get() = sp.getString("moodLog", "") ?: ""; set(v) = put { putString("moodLog", v) }

    // ---- настройки ----
    var windowSetting: Int get() = int("windowSetting", 30); set(v) = put { putInt("windowSetting", v) }
    var targetMinutes: Int get() = int("targetMinutes", 7 * 60); set(v) = put { putInt("targetMinutes", v) }
    var cyclesSetting: Int get() = int("cyclesSetting", 5); set(v) = put { putInt("cyclesSetting", v) }
    /** 0 — «Встать к», 1 — «Лечь сейчас». */
    var mode: Int get() = int("mode", 0); set(v) = put { putInt("mode", v) }
    var fallAsleepMin: Int get() = int("fallAsleepMin", 15); set(v) = put { putInt("fallAsleepMin", v) }
    var snoozeMin: Int get() = int("snoozeMin", 5); set(v) = put { putInt("snoozeMin", v) }
    var onboardingDone: Boolean get() = bool("onboardingDone"); set(v) = put { putBoolean("onboardingDone", v) }
    /** Записывать движения каждую ночь, даже без умного окна. */
    var alwaysTrack: Boolean get() = bool("alwaysTrack", true); set(v) = put { putBoolean("alwaysTrack", v) }
    /** Записывать звук и искать храп. */
    var snoreOn: Boolean get() = bool("snoreOn", true); set(v) = put { putBoolean("snoreOn", v) }
    var askedMic: Boolean get() = bool("askedMic"); set(v) = put { putBoolean("askedMic", v) }
    /** Храп по минутам этой ночи. */
    var snoreData: String get() = sp.getString("snoreData", "") ?: ""; set(v) = put { putString("snoreData", v) }
    /** 0 — мелодия и вибрация, 1 — только мелодия, 2 — только вибрация. */
    var soundMode: Int get() = int("soundMode", 0); set(v) = put { putInt("soundMode", v) }
    /** Выбранная мелодия; null — системная мелодия будильника. */
    var alarmUri: String? get() = sp.getString("alarmUri", null); set(v) = put { putString("alarmUri", v) }
    /** Нарастание громкости, секунд; 0 — сразу на полную. */
    var rampSec: Int get() = int("rampSec", 60); set(v) = put { putInt("rampSec", v) }
    /** Сон без будильника: идёт запись, утром — кнопка «Проснулся». */
    var freeSleep: Boolean get() = bool("freeSleep"); set(v) = put { putBoolean("freeSleep", v) }
    var freeStartAt: Long get() = long("freeStartAt"); set(v) = put { putLong("freeStartAt", v) }
    var lastHcSync: Long get() = long("lastHcSync"); set(v) = put { putLong("lastHcSync", v) }
    var askedNotif: Boolean get() = bool("askedNotif"); set(v) = put { putBoolean("askedNotif", v) }

    fun clearAlarm() = put {
        putLong("nextFireAt", 0L); putLong("wakeAt", 0L); putInt("activeWindowMin", 0)
        putBoolean("snoozed", false); putBoolean("smartTriggered", false); putBoolean("isTest", false)
    }

    /** Запоминаем ночь перед сбросом будильника — для утреннего экрана. */
    fun saveMorningSnapshot(now: Long) = put {
        val track = trackStartAt
        putBoolean("pendingMorning", true)
        putLong("mDismissedAt", now)
        putLong("mPlannedWake", wakeAt)
        putInt("mWindowMin", activeWindowMin)
        putBoolean("mSmart", smartTriggered)
        putLong("mTrackStart", track)
        val bedBase = if (track > 0) track else alarmSetAt
        putLong("mBedAt", if (bedBase > 0) bedBase + fallAsleepMin * 60_000L else 0L)
    }

    fun snoreMinutesArr(): IntArray =
        snoreData.split(',').mapNotNull { it.trim().toIntOrNull() }.toIntArray()

    fun nightMinutes(): IntArray =
        nightData.split(',').mapNotNull { it.trim().toIntOrNull() }.toIntArray()
}
