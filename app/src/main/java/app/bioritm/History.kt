package app.bioritm

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.sqrt

/** Одна ночь. id — момент выключения будильника. */
class Night(
    val id: Long,
    val bedAt: Long,
    val wakeAt: Long,
    val plannedWake: Long,
    val windowMin: Int,
    val smart: Boolean,
    val trackStart: Long,
    val minutes: IntArray,
    var mood: Int?,
    val snore: IntArray = IntArray(0),
    /** Ключ папки с клипами храпа (= начало записи). */
    val clipKey: Long = 0L,
    /** "app" — ночь из приложения, "watch" — импортирована с часов. */
    val source: String = "app"
) {
    /** Данные с часов, если есть. */
    var watch: WatchData? = null
    val snoreMin: Int get() = Snore.snoreMinutes(snore)
    /** Сон: по часам (без пробуждений), если они есть, иначе по приложению. */
    val sleptMin: Int get() = watch?.asleepMin?.takeIf { it > 0 }
        ?: if (bedAt > 0 && wakeAt > bedAt) ((wakeAt - bedAt) / 60_000L).toInt() else 0
    val earlyMin: Int get() = if (smart && plannedWake > wakeAt) ((plannedWake - wakeAt) / 60_000L).toInt() else 0

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("bed", bedAt); put("wake", wakeAt); put("planned", plannedWake)
        put("win", windowMin); put("smart", smart); put("track", trackStart)
        put("min", minutes.joinToString(","))
        if (mood != null) put("mood", mood)
        put("snore", snore.joinToString(","))
        put("clips", clipKey)
        put("src", source)
        watch?.let { put("watch", it.toJson()) }
    }

    companion object {
        fun fromJson(o: JSONObject) = Night(
            o.optLong("id"), o.optLong("bed"), o.optLong("wake"), o.optLong("planned"),
            o.optInt("win"), o.optBoolean("smart"), o.optLong("track"),
            o.optString("min").split(',').mapNotNull { it.trim().toIntOrNull() }.toIntArray(),
            if (o.has("mood")) o.optInt("mood") else null,
            o.optString("snore").split(',').mapNotNull { it.trim().toIntOrNull() }.toIntArray(),
            o.optLong("clips"),
            o.optString("src", "app")
        ).also { n -> o.optJSONObject("watch")?.let { n.watch = WatchData.fromJson(it) } }
    }
}

/** История ночей в файле nights.json (последние 180). */
object History {
    private const val MAX = 180
    private fun file(ctx: Context) = File(ctx.filesDir, "nights.json")

    @Synchronized
    fun all(ctx: Context): List<Night> = try {
        val f = file(ctx)
        if (!f.exists()) emptyList() else {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { Night.fromJson(arr.getJSONObject(it)) }.sortedByDescending { it.id }
        }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    private fun save(ctx: Context, nights: List<Night>) {
        val arr = JSONArray()
        nights.sortedByDescending { it.id }.take(MAX).forEach { arr.put(it.toJson()) }
        val tmp = File(ctx.filesDir, "nights.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file(ctx))
    }

    fun add(ctx: Context, n: Night) {
        if (n.sleptMin < 30) return // дневная дрёма или ошибка — не засоряем статистику
        // Ночь из приложения заменяет импортированную с часов за то же время
        val list = all(ctx).filter { it.id != n.id &&
            !(it.source == "watch" && n.source == "app" && HealthLink.overlap(it.bedAt, it.wakeAt, n.bedAt, n.wakeAt) > 60 * 60_000L)
        } + n
        save(ctx, list)
        // Клипы храпа храним за последние 30 ночей
        val keep = list.sortedByDescending { it.id }.take(30).map { it.clipKey.toString() }.toSet()
        java.io.File(ctx.filesDir, "snore").listFiles()?.forEach { if (it.name !in keep) it.deleteRecursively() }
    }

    fun get(ctx: Context, id: Long): Night? = all(ctx).firstOrNull { it.id == id }

    fun update(ctx: Context, n: Night) = save(ctx, all(ctx).filter { it.id != n.id } + n)

    fun setMood(ctx: Context, id: Long, mood: Int) {
        val list = all(ctx)
        list.firstOrNull { it.id == id }?.mood = mood
        save(ctx, list)
    }

    fun delete(ctx: Context, id: Long) {
        get(ctx, id)?.let { if (it.clipKey > 0) Snore.dir(ctx.filesDir, it.clipKey).deleteRecursively() }
        save(ctx, all(ctx).filter { it.id != id })
    }

    /** Собирает ночь из «утреннего снимка» в Prefs. */
    fun fromPrefs(p: Prefs): Night = Night(
        p.mDismissedAt, p.mBedAt, p.mDismissedAt, p.mPlannedWake, p.mWindowMin,
        p.mSmart, p.mTrackStart, p.nightMinutes(), null,
        p.snoreMinutesArr(), p.mTrackStart
    )
}

/** Расчёты для статистики. */
object Stats {
    /** Минуты от полудня — чтобы полночь не рвала среднее (23:50 и 00:10 рядом). */
    private fun fromNoon(ms: Long): Int = (Fmt.minOfDay(ms) + 720) % 1440

    fun avgClock(times: List<Long>): Int? {
        if (times.isEmpty()) return null
        return ((times.map { fromNoon(it) }.average().toInt()) + 720) % 1440
    }

    /** Разброс времени (стандартное отклонение), минуты. */
    fun spread(times: List<Long>): Int? {
        if (times.size < 2) return null
        val v = times.map { fromNoon(it).toDouble() }
        val m = v.average()
        return sqrt(v.sumOf { (it - m) * (it - m) } / v.size).toInt()
    }

    fun startOfDay(ms: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ms
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** Ночи за последние days дней, по дню подъёма. */
    fun inPeriod(all: List<Night>, days: Int): List<Night> {
        val from = startOfDay(System.currentTimeMillis()) - (days - 1) * 86_400_000L
        return all.filter { it.wakeAt >= from }
    }

    /** Спокойный/беспокойный сон по минутам движения. true — беспокойная минута. */
    fun restless(minutes: IntArray): BooleanArray {
        if (minutes.isEmpty()) return BooleanArray(0)
        val sm = DoubleArray(minutes.size) { i ->
            var s = 0.0; var c = 0
            for (k in (i - 2)..(i + 2)) if (k in minutes.indices) { s += minutes[k]; c++ }
            s / c
        }
        val sorted = sm.sorted()
        val median = sorted[sorted.size / 2]
        val thr = maxOf(1.5, median * 2.2)
        return BooleanArray(sm.size) { sm[it] > thr }
    }

    fun longestCalm(r: BooleanArray): Int {
        var best = 0; var cur = 0
        for (b in r) { if (!b) { cur++; if (cur > best) best = cur } else cur = 0 }
        return best
    }

    @Suppress("unused")
    fun diffMin(a: Long, b: Long) = abs(a - b) / 60_000L
}
