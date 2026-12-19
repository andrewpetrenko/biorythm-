package app.bioritm

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Слушает микрофон всю ночь и ищет храп прямо на телефоне — звук никуда не отправляется.
 *
 * Храп — это громкие низкочастотные звуки 0,25–3,5 с, которые повторяются в ритме дыхания
 * (каждые 1,5–9 с). Отдельный стук или голос так не повторяется, поэтому считаем храпом
 * только серии из 3+ таких звуков. Эпизоды сохраняем 10-секундными WAV-клипами.
 */
class SnoreDetector(private val clipDir: File, private val startAt: Long) {

    companion object {
        const val RATE = 16_000
        private const val FRAME = 800                 // 50 мс
        private const val RING_SEC = 12
        private const val CLIP_SEC = 10
        private const val MAX_CLIPS = 15
        private const val MIN_CLIP_GAP_MS = 4 * 60_000L
    }

    @Volatile private var running = false
    private var thread: Thread? = null

    private val perMinute = ArrayList<Int>()          // события храпа по минутам
    private val ring = ShortArray(RATE * RING_SEC)
    private var ringPos = 0
    private var framesSeen = 0L

    private var floor = 40.0                          // адаптивный уровень фонового шума, дБ
    private var lp = 0.0                              // однополюсный фильтр низких частот (~500 Гц)
    private val lpA = 1.0 - exp(-2.0 * Math.PI * 500.0 / RATE)

    private var eventFrames = 0
    private var quietFrames = 0
    private var eventPeak = 0.0
    private val recentEvents = ArrayList<Long>()
    private var clips = 0
    private var lastClipAt = 0L
    private var clipDueFrame = -1L

    fun minutes(): IntArray = synchronized(perMinute) { perMinute.toIntArray() }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 4)
        } catch (e: Exception) { return false }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return false }
        clipDir.mkdirs()
        clips = clipDir.listFiles()?.size ?: 0
        running = true
        thread = Thread({
            val buf = ShortArray(FRAME)
            try {
                rec.startRecording()
                while (running) {
                    val n = rec.read(buf, 0, FRAME)
                    if (n > 0) process(buf, n)
                }
            } catch (_: Exception) {
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                rec.release()
            }
        }, "snore").apply { priority = Thread.NORM_PRIORITY - 1; start() }
        return true
    }

    fun stop() {
        running = false
        try { thread?.join(1500) } catch (_: Exception) {}
        thread = null
    }

    private fun process(buf: ShortArray, n: Int) {
        var total = 0.0
        var low = 0.0
        for (i in 0 until n) {
            val x = buf[i].toDouble()
            lp += lpA * (x - lp)
            total += x * x
            low += lp * lp
            ring[ringPos] = buf[i]
            ringPos = (ringPos + 1) % ring.size
        }
        framesSeen++
        val rms = sqrt(total / n)
        val db = 20 * log10(rms + 1.0)
        val lowRatio = if (total > 0) low / total else 0.0

        // Фон: быстро опускается, медленно (≈0,4 дБ/с) поднимается
        floor = if (db < floor) floor * 0.7 + db * 0.3 else floor + 0.02

        val loud = db > floor + 12 && lowRatio > 0.55
        if (loud) {
            eventFrames++; quietFrames = 0
            if (db > eventPeak) eventPeak = db
        } else if (eventFrames > 0) {
            quietFrames++
            if (quietFrames >= 4) finishEvent()       // 200 мс тишины — звук закончился
        }

        if (clipDueFrame in 1..framesSeen) {
            clipDueFrame = -1
            saveClip()
        }
    }

    private fun finishEvent() {
        val durMs = eventFrames * 50
        eventFrames = 0; quietFrames = 0
        eventPeak = 0.0
        if (durMs !in 250..3500) return
        val now = System.currentTimeMillis()
        recentEvents.add(now)
        while (recentEvents.size > 4) recentEvents.removeAt(0)
        if (recentEvents.size < 3) return
        val a = recentEvents[recentEvents.size - 3]
        val b = recentEvents[recentEvents.size - 2]
        val c = recentEvents[recentEvents.size - 1]
        val rhythmic = (b - a) in 1500..9000 && (c - b) in 1500..9000
        if (!rhythmic) return

        val minute = ((now - startAt) / 60_000L).toInt().coerceAtLeast(0)
        synchronized(perMinute) {
            while (perMinute.size <= minute) perMinute.add(0)
            perMinute[minute] = perMinute[minute] + 1
        }
        // Клип: 7 секунд до и 3 после текущего звука
        if (clips < MAX_CLIPS && now - lastClipAt > MIN_CLIP_GAP_MS && clipDueFrame < 0) {
            clipDueFrame = framesSeen + 60
            lastClipAt = now
        }
    }

    private fun saveClip() {
        val samples = RATE * CLIP_SEC
        val out = ShortArray(samples)
        var p = (ringPos - samples + ring.size) % ring.size
        for (i in 0 until samples) { out[i] = ring[p]; p = (p + 1) % ring.size }
        val start = System.currentTimeMillis() - CLIP_SEC * 1000L
        try {
            writeWav(File(clipDir, "$start.wav"), out)
            clips++
        } catch (_: Exception) {}
    }

    private fun writeWav(f: File, pcm: ShortArray) {
        val dataLen = pcm.size * 2
        val bb = ByteBuffer.allocate(44 + dataLen).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()); bb.putInt(36 + dataLen); bb.put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()); bb.putInt(16); bb.putShort(1); bb.putShort(1)
        bb.putInt(RATE); bb.putInt(RATE * 2); bb.putShort(2); bb.putShort(16)
        bb.put("data".toByteArray()); bb.putInt(dataLen)
        for (s in pcm) bb.putShort(s)
        FileOutputStream(f).use { it.write(bb.array()) }
    }
}

/** Клипы и сводка храпа. */
object Snore {
    fun dir(filesDir: File, key: Long) = File(filesDir, "snore/$key")

    fun clips(filesDir: File, key: Long): List<File> =
        if (key <= 0) emptyList()
        else dir(filesDir, key).listFiles { f -> f.name.endsWith(".wav") }?.sortedBy { it.name } ?: emptyList()

    fun clipTime(f: File): Long = f.nameWithoutExtension.toLongOrNull() ?: f.lastModified()

    /** Минут с храпом: в минуте хотя бы 2 храповых звука. */
    fun snoreMinutes(m: IntArray) = m.count { it >= 2 }

    /** Эпизоды: непрерывные отрезки храпа (паузы до 3 минут не разрывают эпизод). */
    fun episodes(m: IntArray): Int {
        var count = 0; var gap = 99
        for (v in m) {
            if (v >= 2) { if (gap > 3) count++; gap = 0 } else gap++
        }
        return count
    }

    /** Простая огибающая для мини-волны клипа. */
    fun envelope(f: File, bars: Int): FloatArray {
        val res = FloatArray(bars)
        try {
            val bytes = f.readBytes()
            if (bytes.size <= 44) return res
            val bb = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
            val n = (bytes.size - 44) / 2
            val per = maxOf(1, n / bars)
            var mx = 1f
            for (b in 0 until bars) {
                var s = 0.0
                var c = 0
                for (i in 0 until per) {
                    if (bb.remaining() < 2) break
                    val v = bb.short.toDouble(); s += v * v; c++
                }
                res[b] = if (c > 0) sqrt(s / c).toFloat() else 0f
                if (res[b] > mx) mx = res[b]
            }
            for (b in 0 until bars) res[b] /= mx
        } catch (_: Exception) {}
        return res
    }
}
