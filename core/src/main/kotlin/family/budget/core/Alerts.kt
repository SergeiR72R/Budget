package family.budget.core

import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** Уведомление: что показать пользователю. [id] один и тот же для обновляемых уведомлений. */
data class Alert(val id: String, val title: String, val text: String, val urgent: Boolean)

/** Решает, о чём и когда предупреждать. Само показывает приложение. */
object Alerts {
    const val STATUS_ID = "status"
    const val SHORTFALL_ID = "shortfall"
    const val MORNING_ID = "morning"
    /** О списаниях от этой суммы предупреждаем заранее. */
    const val BIG_CHARGE_CENTS = 10_000L
    const val ANNOUNCE_DAYS = 2L

    /**
     * После новых операций из SMS: тихая строка «сколько можно тратить» и громкое предупреждение,
     * если именно эти операции привели к нехватке денег на регулярные списания.
     */
    fun afterOperations(before: Forecast, after: Forecast, added: List<Transaction>): List<Alert> {
        if (added.isEmpty()) return emptyList()
        val shown = added.take(3).joinToString(", ") { "${Money.format(it.amountCents, withSign = true)} ${it.payee}" }
        val more = if (added.size > 3) " и ещё ${added.size - 3}" else ""
        val title = if (after.shortfallCents > 0) "Не хватает ${Money.format(after.shortfallCents)}"
        else "Можно тратить ${Money.format(after.dailyAllowanceCents)} в день"
        val status = Alert(STATUS_ID, title, "$shown$more · свободно сейчас ${Money.format(after.freeNowCents)}", urgent = false)
        return if (after.shortfallCents > 0 && before.shortfallCents == 0L) listOf(status, shortfall(after)) else listOf(status)
    }

    /**
     * Утренняя проверка: крупные списания в ближайшие два дня (каждое — один раз, [announced] хранит уже
     * показанные ключи) и напоминание, если денег не хватает.
     */
    fun daily(forecast: Forecast, announced: Set<String> = emptySet()): List<Alert> {
        val out = ArrayList<Alert>()
        for (day in forecast.days) {
            val inDays = ChronoUnit.DAYS.between(forecast.today, day.date)
            if (inDays > ANNOUNCE_DAYS) break
            for (event in day.events) {
                val amount = abs(event.planned.amountCents)
                if (event.overdue || event.planned.isIncome || amount < BIG_CHARGE_CENTS) continue
                val key = ForecastEngine.key(event.planned.id, event.nominalDate)
                if (key in announced) continue
                val whenText = when (inDays) { 0L -> "Сегодня"; 1L -> "Завтра"; else -> "Послезавтра" }
                out += Alert(
                    id = key,
                    title = "$whenText спишется ${Money.format(amount)}: ${event.planned.name}",
                    text = "Остаток после списания: ${Money.format(day.balanceCents)}",
                    urgent = day.balanceCents < forecast.bufferCents,
                )
            }
        }
        if (forecast.shortfallCents > 0) out += shortfall(forecast)
        return out
    }

    /**
     * Лимиты по категориям: предупреждаем один раз, когда категория перешла порог 80 % (или траты идут
     * быстрее лимита) и ещё раз — когда лимит превышен. [before] и [after] — состояние до и после новых операций.
     */
    fun limits(before: List<LimitProgress>, after: List<LimitProgress>, period: BudgetPeriod): List<Alert> =
        after.filter { it.limitCents > 0 }.mapNotNull { now ->
            val was = before.firstOrNull { it.category == now.category && it.limitCents > 0 }?.status ?: LimitStatus.OK
            if (now.status <= was) return@mapNotNull null
            val name = now.category.title
            val limit = Money.format(now.limitCents)
            when (now.status) {
                LimitStatus.OVER -> Alert(
                    "limit-${now.category.name}-over-${period.start}", "$name: лимит превышен",
                    "Потрачено ${Money.format(now.spentCents)} из $limit. До конца периода ${now.daysLeft} дн.", urgent = true,
                )
                LimitStatus.WARNING -> {
                    val percent = now.spentCents * 100 / now.limitCents
                    val title = if (percent >= Budget.WARNING_PERCENT) "$name: израсходовано $percent % лимита" else "$name: траты идут быстрее лимита"
                    Alert(
                        "limit-${now.category.name}-warn-${period.start}", title,
                        "Осталось ${Money.format(now.remainingCents)} из $limit на ${now.daysLeft} дн. — это ${Money.format(now.perDayLeftCents)} в день.", urgent = true,
                    )
                }
                LimitStatus.OK -> null
            }
        }

    /**
     * Утренний разбор трат: заголовок — главный вывод, в тексте три важнейших наблюдения и совет ИИ, если он есть.
     */
    fun morning(insight: DailyInsight, advice: String = ""): Alert {
        val text = insight.findings.take(3).joinToString("\n") { it.text } + if (advice.isBlank()) "" else "\n\nСовет ИИ:\n${advice.trim()}"
        return Alert(MORNING_ID, insight.headline, text, urgent = false)
    }

    private fun shortfall(f: Forecast): Alert {
        val day = f.firstBelowBuffer?.date
        val whenText = if (day == null) "" else " ${day.dayOfMonth}.${"%02d".format(day.monthValue)} остаток опустится ниже подушки ${Money.format(f.bufferCents)}."
        return Alert(SHORTFALL_ID, "Денег не хватит на регулярные списания", "Не хватает ${Money.format(f.shortfallCents)}.$whenText Пополните счёт или отложите траты.", urgent = true)
    }
}
