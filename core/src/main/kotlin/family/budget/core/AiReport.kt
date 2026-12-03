package family.budget.core

import java.time.temporal.ChronoUnit

/**
 * Запрос к ИИ на разбор месяца. В него попадают только обезличенные итоги: суммы по категориям, лимиты,
 * доходы и прогноз. Названий получателей, дат отдельных операций и реквизитов в запросе нет.
 */
object AiReport {
    fun buildPrompt(
        period: BudgetPeriod,
        forecast: Forecast,
        progress: List<LimitProgress>,
        plannedByCategory: Map<Category, Long>,
        incomeCents: Long,
    ): String = buildString {
        val today = forecast.today
        val passed = (ChronoUnit.DAYS.between(period.start, today) + 1).coerceIn(1, period.totalDays)
        append("Ты помощник по семейному бюджету (семья с ребёнком, Германия). Суммы в евро.\n")
        append("Бюджетный период от зарплаты до зарплаты: ${period.totalDays} дн., прошло $passed.\n")
        append("Доходы за период по плану: ${eur(incomeCents)}\n")
        append("Регулярные списания за период: ${eur(plannedByCategory.values.sum())}\n")
        append("Остаток на счёте: ${eur(forecast.startBalanceCents)}, подушка: ${eur(forecast.bufferCents)}\n")
        append("Регулярные списания до ближайшей зарплаты: ${eur(forecast.reservedUntilIncomeCents)}\n")
        if (forecast.shortfallCents > 0) append("До зарплаты не хватает: ${eur(forecast.shortfallCents)}\n")
        else append("Можно тратить в день до зарплаты: ${eur(forecast.dailyAllowanceCents)}\n")
        append("Категории (потрачено / лимит / из лимита регулярные списания):\n")
        for (p in progress.sortedByDescending { it.spentCents }) {
            if (p.spentCents == 0L && p.plannedLimitCents == 0L) continue
            // Лимит — тот, что задан в настройках: подгонка под остаток видна по строке о свободных деньгах.
            val limit = if (p.plannedLimitCents > 0) eur(p.plannedLimitCents) else "нет"
            append("- ${p.category.title}: ${eur(p.spentCents)} / $limit / ${eur(plannedByCategory[p.category] ?: 0)}\n")
        }
        append("Дай 5–7 коротких конкретных советов на русском: где перерасход или опасный темп, что именно урезать и на сколько, ")
        append("хватит ли денег на регулярные списания до зарплаты, какой дневной расход безопасен. ")
        append("Опирайся только на эти цифры, не выдумывай данные. Обычный текст без markdown, каждый совет с новой строки и с тире.")
    }

    private fun eur(cents: Long): String = "%d.%02d".format(cents / 100, kotlin.math.abs(cents % 100))
}
