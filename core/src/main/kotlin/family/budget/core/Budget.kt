package family.budget.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Бюджетный период: от главного поступления до следующего (например, с 25-го по 24-е). */
data class BudgetPeriod(val start: LocalDate, val endExclusive: LocalDate) {
    val totalDays: Long get() = ChronoUnit.DAYS.between(start, endExclusive)
    operator fun contains(d: LocalDate) = d >= start && d < endExclusive

    companion object {
        /** Период, в который попадает [today], по номинальному дню зарплаты (без сдвига на выходные). */
        fun around(today: LocalDate, payday: Schedule): BudgetPeriod {
            val nominal = payday.copy(shift = DayShift.NONE)
            val start = nominal.previous(today) ?: today.withDayOfMonth(1)
            return BudgetPeriod(start, nominal.next(start.plusDays(1)))
        }
    }
}

enum class LimitStatus { OK, WARNING, OVER }

data class LimitProgress(
    val category: Category,
    val limitCents: Long,
    val spentCents: Long,
    val daysLeft: Long,
    /** Прогноз трат к концу периода при нынешнем темпе. */
    val projectedCents: Long,
) {
    val remainingCents: Long get() = limitCents - spentCents
    val perDayLeftCents: Long get() = if (daysLeft > 0) (remainingCents / daysLeft).coerceAtLeast(0) else 0
    val status: LimitStatus
        get() = when {
            spentCents > limitCents -> LimitStatus.OVER
            spentCents * 100 >= limitCents * Budget.WARNING_PERCENT || projectedCents > limitCents -> LimitStatus.WARNING
            else -> LimitStatus.OK
        }
}

object Budget {
    const val WARNING_PERCENT = 80L

    /**
     * Расход по категориям за период. Возвраты уменьшают расход своей категории.
     * Операции без категории попадают в «Прочее», чтобы ни одна трата не терялась.
     */
    fun spentByCategory(txs: List<Transaction>, period: BudgetPeriod): Map<Category, Long> =
        txs.asSequence()
            .filter { it.date in period }
            .map { (it.category ?: if (it.amountCents < 0) Category.OTHER else Category.INCOME) to it }
            .filter { (c, _) -> c.isSpending }
            .groupBy({ it.first }, { -it.second.amountCents })
            .mapValues { (_, v) -> v.sum().coerceAtLeast(0) }

    /** Раньше этого дня периода темп трат слишком шумный, чтобы по нему предупреждать. */
    const val MIN_DAYS_FOR_PACE = 5L

    fun progress(
        limits: Map<Category, Long>,
        txs: List<Transaction>,
        period: BudgetPeriod,
        today: LocalDate,
    ): List<LimitProgress> {
        val inPeriod = txs.filter { it.date in period }
        val spent = spentByCategory(inPeriod, period)
        // Темп считаем только по нерегулярным тратам: аренда, списанная в первый день, не «разгоняет» прогноз.
        val irregular = spentByCategory(inPeriod.filter { it.plannedId == null }, period)
        val elapsed = (ChronoUnit.DAYS.between(period.start, today) + 1).coerceIn(1, period.totalDays)
        val daysLeft = (period.totalDays - elapsed + 1).coerceAtLeast(0)
        return (limits.keys + spent.keys).distinct().map { c ->
            val s = spent[c] ?: 0
            val v = irregular[c] ?: 0
            val projected = if (elapsed >= MIN_DAYS_FOR_PACE) (s - v) + v * period.totalDays / elapsed else s
            LimitProgress(c, limits[c] ?: 0, s, daysLeft, projected)
        }.sortedWith(compareByDescending<LimitProgress> { it.status }.thenByDescending { it.spentCents })
    }
}
