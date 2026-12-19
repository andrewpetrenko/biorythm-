package app.bioritm

import android.app.Activity
import android.os.Bundle
import android.widget.ScrollView

/** Объяснение, зачем «Биоритму» данные Health Connect (требование Health Connect). */
class PrivacyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = D.vertical(this).apply {
            setBackgroundColor(D.NIGHT_MID)
            val p = D.dpi(this@PrivacyActivity, 24)
            setPadding(p, p * 2, p, p)
        }
        col.addView(D.text(this, "Данные о здоровье", 26f, 800))
        col.addView(D.text(this,
            "«Биоритм» читает из Health Connect только сон, пульс и уровень кислорода (SpO₂), которые записывают твои часы.\n\n" +
                "Они нужны, чтобы показать фазы сна, пульс за ночь и подсказки в статистике.\n\n" +
                "Данные хранятся только на этом телефоне и никуда не отправляются. Доступ можно отозвать в любой момент в настройках Health Connect.",
            16f, 500, D.TEXT2), D.lp(-1, -2, D.dpi(this, 16)))
        setContentView(ScrollView(this).apply { setBackgroundColor(D.NIGHT_MID); addView(col) })
    }
}
