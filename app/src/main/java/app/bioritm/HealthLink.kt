package app.bioritm

import android.content.Context
import android.content.Intent
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.time.Instant
import kotlin.math.max
import kotlin.math.min

/** Данные ночи с часов (через Health Connect): фазы, пульс, кислород. */
class WatchData(
    val start: Long,
    val end: Long,
    val stages: List<Stage>,
    /** Средний пульс по 5-минутным отрезкам от start; 0 — нет данных. */
    val hr: IntArray,
    val hrMin: Int,
    val hrAvg: Int,
    /** Замеры SpO₂: время → процент. */
    val spo: List<Pair<Long, Float>>,
    val source: String
) {
    class Stage(val s: Long, val e: Long, val t: Int)

    companion object {
        const val AWAKE = 1; const val SLEEPING = 2; const val OUT_OF_BED = 3
        const val LIGHT = 4; const val DEEP = 5; const val REM = 6; const val AWAKE_IN_BED = 7

        fun isAwake(t: Int) = t == AWAKE || t == OUT_OF_BED || t == AWAKE_IN_BED

        fun fromJson(o: JSONObject): WatchData {
            val st = o.optString("st").split(';').mapNotNull { part ->
                val f = part.split(',')
                if (f.size == 3) Stage(f[0].toLongOrNull() ?: return@mapNotNull null, f[1].toLongOrNull() ?: 0L, f[2].toIntOrNull() ?: 0) else null
            }
            val sp = o.optString("spo").split(';').mapNotNull { part ->
                val f = part.split(':')
                if (f.size == 2) (f[0].toLongOrNull() ?: return@mapNotNull null) to (f[1].toFloatOrNull() ?: 0f) else null
            }
            return WatchData(o.optLong("s"), o.optLong("e"), st,
                o.optString("hr").split(',').mapNotNull { it.toIntOrNull() }.toIntArray(),
                o.optInt("hrMin"), o.optInt("hrAvg"), sp, o.optString("src"))
        }
    }

    private fun minutes(pred: (Int) -> Boolean) =
        (stages.filter { pred(it.t) }.sumOf { it.e - it.s } / 60_000L).toInt()

    val hasStages: Boolean get() = stages.any { it.t == DEEP || it.t == REM || it.t == LIGHT }
    val deepMin get() = minutes { it == DEEP }
    val remMin get() = minutes { it == REM }
    val lightMin get() = minutes { it == LIGHT || it == SLEEPING }
    val awakeMin get() = minutes { isAwake(it) }
    val asleepMin: Int get() = if (stages.isEmpty()) ((end - start) / 60_000L).toInt() else minutes { !isAwake(it) && it != 0 }
    /** Пробуждения посреди ночи (не считая самого начала и конца). */
    val awakenings: Int get() {
        if (stages.size < 3) return 0
        return stages.drop(1).dropLast(1).count { isAwake(it.t) && it.e - it.s >= 2 * 60_000L }
    }
    val spoMin: Float? get() = spo.minOfOrNull { it.second }
    val spoAvg: Float? get() = if (spo.isEmpty()) null else spo.map { it.second }.average().toFloat()
    val spoLow: Int get() = spo.count { it.second < 90f }

    fun toJson(): JSONObject = JSONObject().apply {
        put("s", start); put("e", end)
        put("st", stages.joinToString(";") { "${it.s},${it.e},${it.t}" })
        put("hr", hr.joinToString(","))
        put("hrMin", hrMin); put("hrAvg", hrAvg)
        put("spo", spo.joinToString(";") { "${it.first}:${it.second}" })
        put("src", source)
    }
}

/** Связь с Health Connect: разрешения и чтение сна, пульса, SpO₂. */
object HealthLink {
    val PERMS: Set<String> = setOf(
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(OxygenSaturationRecord::class)
    )
    private val SLEEP_PERM = HealthPermission.getReadPermission(SleepSessionRecord::class)

    fun available(ctx: Context): Boolean = try {
        HealthConnectClient.getSdkStatus(ctx) == HealthConnectClient.SDK_AVAILABLE
    } catch (e: Exception) { false }

    private fun client(ctx: Context) = HealthConnectClient.getOrCreate(ctx)

    /** Выданные разрешения. Вызывать не на главном потоке. */
    fun granted(ctx: Context): Set<String> = try {
        if (!available(ctx)) emptySet() else runBlocking { client(ctx).permissionController.getGrantedPermissions() }
    } catch (e: Exception) { emptySet() }

    fun connected(ctx: Context) = granted(ctx).contains(SLEEP_PERM)

    const val BG_PERM = "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND"

    /** Можно ли читать данные в фоне (новые версии Health Connect). Вызывать не на главном потоке. */
    fun backgroundSupported(ctx: Context): Boolean = try {
        available(ctx) && client(ctx).features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
    } catch (e: Throwable) { false }

    fun requestIntent(ctx: Context, withBackground: Boolean): Intent =
        PermissionController.createRequestPermissionResultContract()
            .createIntent(ctx, if (withBackground) PERMS + BG_PERM else PERMS)

    fun settingsIntent(): Intent = Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)

    /** Все сессии сна за период, с пульсом и кислородом. Вызывать не на главном потоке. */
    fun readNights(ctx: Context, from: Long, to: Long): List<WatchData> {
        if (!available(ctx)) return emptyList()
        val c = client(ctx)
        val perms = granted(ctx)
        val canHr = perms.contains(HealthPermission.getReadPermission(HeartRateRecord::class))
        val canSpo = perms.contains(HealthPermission.getReadPermission(OxygenSaturationRecord::class))
        if (!perms.contains(SLEEP_PERM)) return emptyList()
        return try {
            runBlocking {
                val sessions = c.readRecords(ReadRecordsRequest(
                    recordType = SleepSessionRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(Instant.ofEpochMilli(from), Instant.ofEpochMilli(to))
                )).records
                sessions.map { s ->
                    val st = s.startTime.toEpochMilli()
                    val en = s.endTime.toEpochMilli()
                    val range = TimeRangeFilter.between(s.startTime, s.endTime)
                    val stages = s.stages.map { WatchData.Stage(it.startTime.toEpochMilli(), it.endTime.toEpochMilli(), it.stage) }
                        .sortedBy { it.s }

                    // Пульс → средние по 5 минут
                    val buckets = max(1, ((en - st) / 300_000L).toInt() + 1)
                    val sum = LongArray(buckets); val cnt = IntArray(buckets)
                    var hMin = Int.MAX_VALUE; var hSum = 0L; var hN = 0
                    if (canHr) {
                        val hrRecs = c.readRecords(ReadRecordsRequest(recordType = HeartRateRecord::class, timeRangeFilter = range)).records
                        for (r in hrRecs) for (smp in r.samples) {
                            val t = smp.time.toEpochMilli()
                            val bpm = smp.beatsPerMinute.toInt()
                            if (t < st || t > en || bpm <= 20) continue
                            val b = min(buckets - 1, ((t - st) / 300_000L).toInt())
                            sum[b] += bpm.toLong(); cnt[b]++
                            hSum += bpm; hN++
                            if (bpm < hMin) hMin = bpm
                        }
                    }
                    val hr = IntArray(buckets) { if (cnt[it] > 0) (sum[it] / cnt[it]).toInt() else 0 }

                    val spo = if (canSpo) {
                        c.readRecords(ReadRecordsRequest(recordType = OxygenSaturationRecord::class, timeRangeFilter = range)).records
                            .map { it.time.toEpochMilli() to it.percentage.value.toFloat() }
                            .filter { it.second in 50f..100f }
                    } else emptyList()

                    WatchData(st, en, stages, hr, if (hN > 0) hMin else 0, if (hN > 0) (hSum / hN).toInt() else 0,
                        spo, s.metadata.dataOrigin.packageName)
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Подобрать сессию часов к ночи приложения: максимальное пересечение по времени. */
    fun match(sessions: List<WatchData>, bed: Long, wake: Long): WatchData? =
        sessions.maxByOrNull { overlap(it.start, it.end, bed, wake) }?.takeIf { overlap(it.start, it.end, bed, wake) > 30 * 60_000L }

    fun overlap(a1: Long, a2: Long, b1: Long, b2: Long) = max(0L, min(a2, b2) - max(a1, b1))

    /**
     * Синхронизация за последние дни: к ночам приложения добавляем данные часов,
     * а ночи, которые были только на часах (будильник не ставили), импортируем.
     * Возвращает true, если что-то изменилось.
     */
    fun sync(ctx: Context, days: Int = 30): Boolean {
        val now = System.currentTimeMillis()
        val sessions = readNights(ctx, now - days * 86_400_000L, now).filter { it.end - it.start >= 2 * 3_600_000L }
        if (sessions.isEmpty()) return false
        var changed = false
        val nights = History.all(ctx)
        val used = HashSet<Long>()
        for (n in nights) {
            val bed = if (n.bedAt > 0) n.bedAt else n.wakeAt - 8 * 3_600_000L
            val m = match(sessions, bed, n.wakeAt) ?: continue
            used.add(m.start)
            if (n.watch == null || n.watch!!.end != m.end || n.watch!!.hr.size != m.hr.size || n.watch!!.spo.size != m.spo.size) {
                n.watch = m
                History.update(ctx, n)
                changed = true
            }
        }
        for (s in sessions) {
            if (s.start in used) continue
            val n = Night(s.end, s.start, s.end, 0L, 0, false, 0L, IntArray(0), null, IntArray(0), 0L, "watch")
            n.watch = s
            History.add(ctx, n)
            changed = true
        }
        return changed
    }
}
