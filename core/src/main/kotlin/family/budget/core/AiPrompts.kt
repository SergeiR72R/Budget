package family.budget.core

import java.time.temporal.ChronoUnit

/**
 * Готовые запросы для сторонних моделей. Всё посчитано приложением заранее — модель только формулирует выводы.
 * В запрос попадают лишь обезличенные итоги, округлённые до евро: суммы по категориям, лимиты и прогноз.
 * Названий магазинов и получателей, дат отдельных операций и реквизитов в нём нет.
 */
object AiPrompts {
    private const val ROLE = "Ты помощник по семейному бюджету (семья с ребёнком, Германия). Все суммы в евро, округлены."

    /** Короткий утренний запрос: что главное сегодня. */
    fun daily(insight: DailyInsight, forecast: Forecast?): String = buildString {
        append(facts(insight, forecast))
        append("\nЗадача: дай 3–4 коротких совета на сегодня на русском. Что сейчас главное, какую категорию придержать и на сколько евро, ")
        append("какой расход на сегодня разумен. Если всё в порядке — так и скажи одной строкой и не выдумывай проблем. ")
        append(RULES)
    }

    /** Подробный разбор периода: где перерасход, что урезать, хватит ли денег. */
    fun period(insight: DailyInsight, forecast: Forecast?, incomeCents: Long, plannedCents: Long): String = buildString {
        append(facts(insight, forecast))
        append("Доходы за период по плану: ${eur(incomeCents)}. Регулярные платежи плана за период: ${eur(plannedCents)}.\n")
        append("\nЗадача: дай 5–7 конкретных советов на русском по этому периоду: где перерасход относительно обычного и лимитов, ")
        append("что именно урезать и на сколько евро, хватит ли денег до зарплаты, какие категории растут от периода к периоду и что с этим делать. ")
        append(RULES)
    }

    /** Свой вопрос с подставленными актуальными данными. */
    fun question(insight: DailyInsight, forecast: Forecast?, question: String): String = buildString {
        append(facts(insight, forecast))
        append("\nВопрос: ${question.trim().take(MAX_QUESTION)}\n")
        append("Ответь на русском коротко и по делу. ")
        append(RULES)
    }

    const val MAX_QUESTION = 500
    private const val RULES = "Опирайся только на приведённые цифры: не пересчитывай их и не придумывай новых данных. " +
        "Обычный текст без markdown, каждая мысль с новой строки и с тире."

    /** Блок данных, общий для всех запросов: всегда собирается заново из текущего состояния. */
    fun facts(i: DailyInsight, forecast: Forecast?): String = buildString {
        append(ROLE).append('\n')
        append("Данные посчитаны приложением на ${i.today}. Бюджетный период — от зарплаты до зарплаты, ${i.period.totalDays} дн.; ")
        append(if (i.closed) "период только что закончился, ниже его итог.\n" else "прошло ${i.day} дн., осталось ${i.daysLeft}.\n")
        append("«Обычно» — медиана за ${i.periods} прошлых периодов на тот же день периода, в скобках наименьшее и наибольшее.\n")
        append("Повседневные траты — всё, кроме регулярных платежей плана и крупных разовых покупок дороже ${eur(i.largeCents)}.\n\n")

        val t = i.total
        append("Повседневные траты всего: ${eur(t.spentCents)}; обычно к этому дню ${eur(t.typicalCents)} (${eur(t.lowCents)}–${eur(t.highCents)}); ")
        append("обычно за весь период ${eur(t.typicalFullCents)}")
        if (!i.closed) append("; ожидаемый итог периода ${eur(t.projectedCents)}")
        append(".\n")
        if (!i.closed) append("Вчера потрачено: ${eur(i.yesterdayCents)}.\n")
        if (i.largeCount > 0) append("Крупные покупки в этом периоде (в сравнение не входят): ${i.largeCount} на ${eur(i.largeTotalCents)}.\n")

        append("\nКатегории: сейчас / обычно к этому дню (мин–макс) / обычно за период / лимит на свободные траты / тренд двух последних периодов:\n")
        for (c in i.categories) {
            val p = c.pace
            if (p.spentCents == 0L && p.typicalFullCents < Insights.NOTABLE_CENTS) continue
            val limit = if (c.flexibleLimitCents > 0) eur(c.flexibleLimitCents) else "нет"
            val trend = c.trendPercent?.let { (if (it > 0) "+" else "") + "$it %" } ?: "ровно"
            append("- ${c.category.title}: ${eur(p.spentCents)} / ${eur(p.typicalCents)} (${eur(p.lowCents)}–${eur(p.highCents)}) / ${eur(p.typicalFullCents)} / $limit / $trend\n")
        }

        if (forecast != null && !i.closed) {
            val until = forecast.nextMainIncome?.let { ChronoUnit.DAYS.between(i.today, it) }
            append("\nДеньги: на счёте ${eur(forecast.startBalanceCents)}, подушка ${eur(forecast.bufferCents)}, ")
            append("платежи плана до зарплаты ${eur(forecast.reservedUntilIncomeCents)}, ещё поступит ${eur(forecast.incomeUntilIncomeCents)}.\n")
            if (forecast.shortfallCents > 0) append("На платежи плана не хватает ${eur(forecast.shortfallCents)}.\n")
            else append("Свободно до зарплаты ${eur(forecast.allowanceUntilIncomeCents)}${until?.let { " на $it дн." } ?: ""} — это ${eur(forecast.dailyAllowanceCents)} в день.\n")
            append("Обычно за оставшиеся до зарплаты дни уходит ещё ${eur(Insights.restUntilIncome(i, forecast))}.\n")
        }

        append("\nВыводы приложения:\n")
        for (f in i.findings) append("- ${f.text}\n")
    }

    private fun eur(cents: Long): String = ((if (cents < 0) -1 else 1) * ((kotlin.math.abs(cents) + 50) / 100)).toString()
}
