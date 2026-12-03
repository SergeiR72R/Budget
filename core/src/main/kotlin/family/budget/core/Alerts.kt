package family.budget.core

import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** Уведомление: что показать пользователю. [id] один и тот же для обновляемых уведомлений. */
data class Alert(val id: String, val title: String, val text: String, val urgent: Boolean)

/** Решает, о чём и когда предупреждать. Само показывает приложение. */
object Alerts {
    const val STATUS_ID = "status"
    const val SHORTFALL_ID = "shortfall"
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

    private fun shortfall(f: Forecast): Alert {
        val day = f.firstBelowBuffer?.date
        val whenText = if (day == null) "" else " ${day.dayOfMonth}.${"%02d".format(day.monthValue)} остаток опустится ниже подушки ${Money.format(f.bufferCents)}."
        return Alert(SHORTFALL_ID, "Денег не хватит на регулярные списания", "Не хватает ${Money.format(f.shortfallCents)}.$whenText Пополните счёт или отложите траты.", urgent = true)
    }
}
