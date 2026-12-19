package app.bioritm

/** Сигнал по данным сна. level: 0 — к сведению, 1 — внимание, 2 — стоит обсудить с врачом. */
class Signal(val level: Int, val title: String, val text: String)

/** Понятные правила поверх статистики — без диагнозов. */
object Signals {
    fun compute(all: List<Night>): List<Signal> {
        val week = Stats.inPeriod(all, 7)
        val prevWeek = Stats.inPeriod(all, 14).filter { it !in week }
        val res = ArrayList<Signal>()
        if (week.size < 3) return res

        // Короткий сон
        val short = week.count { it.sleptMin in 1 until 360 }
        if (short >= 4) res.add(Signal(1, "Мало сна",
            "$short из ${week.size} последних ночей короче 6 часов. Взрослым обычно нужно 7–9 часов — недосып копится и сказывается на внимании и настроении."))

        // Режим
        val spread = Stats.spread(week.filter { it.bedAt > 0 }.map { it.bedAt })
        if (spread != null && spread >= 60) res.add(Signal(0, "Режим скачет",
            "Время отбоя гуляет примерно на ±${Fmt.duration(spread)}. Ровный режим — один из самых простых способов просыпаться легче."))

        // Храп
        val snoreNights = week.filter { it.snore.isNotEmpty() }
        val heavySnore = snoreNights.count { it.snoreMin >= 30 }
        val heavyMornings = week.count { it.mood == -1 }

        // Кислород с часов
        val spoNights = week.mapNotNull { it.watch }.filter { it.spo.size >= 3 }
        val lowSpo = spoNights.count { (it.spoMin ?: 100f) < 90f || it.spoLow >= 3 }

        if (lowSpo >= 2 && heavySnore >= 2) {
            res.add(Signal(2, "Храп и падения кислорода",
                "В $lowSpo ночах из ${spoNights.size} кислород по часам опускался ниже 90%, и в эти же дни много храпа. Такое сочетание бывает при апноэ сна — стоит обсудить с врачом домашний тест или полисомнографию."))
        } else {
            if (heavySnore >= 3) res.add(Signal(if (heavyMornings >= 2) 2 else 1, "Частый храп",
                "Больше 30 минут храпа в $heavySnore из ${snoreNights.size} ночей" +
                    (if (heavyMornings >= 2) " и тяжёлые утра. Если ещё бывает дневная сонливость или кто-то замечал остановки дыхания — покажись врачу." else ". Иногда помогает сон на боку и отказ от алкоголя вечером.")))
            if (lowSpo >= 2) res.add(Signal(1, "Кислород ночью ниже 90%",
                "В $lowSpo ночах из ${spoNights.size} часы фиксировали SpO₂ ниже 90%. Бывает из-за того, как сидит браслет, но если повторяется — стоит обсудить с врачом."))
        }

        // Пульс во сне выше обычного
        val hrNow = week.mapNotNull { it.watch?.hrAvg?.takeIf { v -> v > 0 } }
        val hrPrev = prevWeek.mapNotNull { it.watch?.hrAvg?.takeIf { v -> v > 0 } }
        if (hrNow.size >= 3 && hrPrev.size >= 3) {
            val d = hrNow.average() - hrPrev.average()
            if (d >= 5) res.add(Signal(0, "Пульс во сне выше обычного",
                "В среднем на ${d.toInt()} уд/мин выше, чем неделей раньше. Так бывает при начале простуды, стрессе, алкоголе или позднем ужине."))
        }

        // Глубокий сон
        val staged = week.mapNotNull { it.watch }.filter { it.hasStages && it.asleepMin > 180 }
        if (staged.size >= 3) {
            val deepPct = staged.map { it.deepMin * 100.0 / it.asleepMin }.average()
            if (deepPct < 10) res.add(Signal(0, "Мало глубокого сна",
                "По часам глубокий сон — около ${deepPct.toInt()}% ночи (обычно 13–23%). Часы оценивают фазы приблизительно, но тренд показательный: помогают регулярный режим, прохладная спальня и меньше кофеина после обеда."))
        }
        return res.sortedByDescending { it.level }
    }
}
