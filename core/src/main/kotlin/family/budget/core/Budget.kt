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
    /** Регулярные списания категории за период — обязательная часть лимита. */
    val fixedCents: Long = 0,
    /** Траты, не привязанные к регулярным платежам. */
    val irregularCents: Long = spentCents,
    /** Лимит, заданный в настройках, — до подгонки под свободные деньги (см. [Budget.fit]). */
    val plannedLimitCents: Long = limitCents,
) {
    val remainingCents: Long get() = limitCents - spentCents
    /** Часть лимита сверх регулярных списаний — то, чем можно распоряжаться. */
    val flexibleLimitCents: Long get() = limitCents - fixedCents
    val perDayLeftCents: Long get() = if (daysLeft > 0) (remainingCents / daysLeft).coerceAtLeast(0) else 0
    val status: LimitStatus
        get() = when {
            spentCents > limitCents -> LimitStatus.OVER
            // Аренда, списанная в первый день, — не повод для тревоги: порог 80 % считаем по свободной части лимита.
            flexibleLimitCents <= 0 -> LimitStatus.OK
            irregularCents * 100 >= flexibleLimitCents * Budget.WARNING_PERCENT -> LimitStatus.WARNING
            // По темпу предупреждаем, только когда потрачена уже заметная часть: одна заправка в начале месяца — не тревога.
            // Подогнанный под деньги лимит по определению по карману — темп сравниваем только с заданным.
            !reduced && projectedCents > limitCents && irregularCents * 100 >= flexibleLimitCents * Budget.PACE_PERCENT -> LimitStatus.WARNING
            else -> LimitStatus.OK
        }

    /** Лимит уменьшен относительно заданного, потому что свободных денег меньше, чем запланировано потратить. */
    val reduced: Boolean get() = limitCents < plannedLimitCents

    /** Сколько ещё можно потратить по лимиту на свободные траты — без регулярных списаний, которые впереди. */
    val freeLeftCents: Long get() = if (limitCents > 0) (flexibleLimitCents - irregularCents).coerceAtLeast(0) else 0
}

/**
 * Привычные траты: [dailyCents] в день по истории за [days] дней; покупки крупнее [capCents] учтены как [capCents].
 */
data class Habit(val dailyCents: Long, val days: Int, val capCents: Long)

object Budget {
    const val WARNING_PERCENT = 80L
    const val PACE_PERCENT = 50L

    /**
     * Подгонка лимитов под реальные деньги. [availableCents] — сколько можно потратить до зарплаты сверх
     * регулярных списаний и подушки. Если по лимитам собирались потратить больше, остатки всех категорий
     * уменьшаются в одной пропорции — так сумма «осталось» никогда не превышает того, что есть на самом деле.
     * Уже потраченное и регулярные списания не трогаем; когда денег хватает, лимиты остаются как заданы.
     */
    fun fit(progress: List<LimitProgress>, availableCents: Long): List<LimitProgress> {
        val wish = progress.sumOf { it.freeLeftCents }
        val available = availableCents.coerceAtLeast(0)
        if (wish <= available) return progress
        return progress.map { p ->
            val left = p.freeLeftCents * available / wish / 100 * 100
            if (p.freeLeftCents == 0L) p else p.copy(limitCents = p.limitCents - (p.freeLeftCents - left))
        }
    }

    /**
     * Расход по категориям за период. Возвраты уменьшают расход своей категории.
     * Операции без категории попадают в «Прочее», чтобы ни одна трата не терялась.
     */
    /** За сколько последних дней считаем привычный темп трат. */
    const val HABIT_WINDOW_DAYS = 90L
    /** Меньше этого истории — темп слишком случаен, линию «как обычно» не показываем. */
    const val HABIT_MIN_DAYS = 14L
    private const val HABIT_MIN_PURCHASES = 10

    /**
     * Привычный темп трат сверх платежей плана — для линии прогноза «если тратить как обычно».
     *
     * Среднее за последние [HABIT_WINDOW_DAYS] дней, где каждая покупка учтена не больше 98-го процентиля их
     * размеров: редкие крупные покупки (отпуск, техника) не повторяются каждый месяц и иначе завышали бы темп.
     * На истории за полгода такая оценка ошибалась в сумме трат на 30 дней вперёд вдвое меньше простого
     * среднего; разбивка по дням недели точности не добавляет — банк проводит покупки выходных в понедельник.
     */
    fun habit(txs: List<Transaction>, today: LocalDate): Habit? {
        val first = txs.minOfOrNull { it.date } ?: return null
        val from = maxOf(first, today.minusDays(HABIT_WINDOW_DAYS))
        val days = ChronoUnit.DAYS.between(from, today)
        if (days < HABIT_MIN_DAYS) return null
        val sizes = txs.asSequence()
            .filter { it.plannedId == null && it.isExpense && it.date >= from && it.date < today && (it.category ?: Category.OTHER).isSpending }
            .map { -it.amountCents }
            .sorted().toList()
        if (sizes.size < HABIT_MIN_PURCHASES) return null
        val cap = sizes[(sizes.size - 1) * 98 / 100]
        return Habit(sizes.sumOf { minOf(it, cap) } / days, days.toInt(), cap)
    }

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
        /** Регулярные списания по категориям за период (см. [plannedByCategory]). */
        fixed: Map<Category, Long> = emptyMap(),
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
            // Регулярная часть известна заранее, по темпу продлеваем только нерегулярные траты.
            val regular = maxOf(s - v, fixed[c] ?: 0)
            val projected = if (elapsed >= MIN_DAYS_FOR_PACE) regular + v * period.totalDays / elapsed else maxOf(s, regular + v)
            LimitProgress(c, limits[c] ?: 0, s, daysLeft, projected, fixed[c] ?: 0, v)
        }.sortedWith(compareByDescending<LimitProgress> { it.status }.thenByDescending { it.spentCents })
    }

    /** Главное поступление — самое крупное из активных; по нему считается бюджетный период. */
    fun mainIncome(planned: List<Planned>): Planned? = planned.filter { it.active && it.isIncome && !it.isOneTime }.maxByOrNull { it.amountCents }

    fun period(planned: List<Planned>, today: LocalDate): BudgetPeriod =
        mainIncome(planned)?.let { BudgetPeriod.around(today, it.schedule) }
            ?: BudgetPeriod(today.withDayOfMonth(1), today.withDayOfMonth(1).plusMonths(1))

    /**
     * Регулярные списания категории, приходящиеся на период, — обязательная часть лимита.
     * [settled] — ключи уже прошедших платежей: они в сумму не входят.
     */
    fun plannedByCategory(planned: List<Planned>, period: BudgetPeriod, settled: Set<String> = emptySet()): Map<Category, Long> =
        planned.filter { !it.isIncome && it.category.isSpending }
            .groupBy { it.category }
            .mapValues { (_, list) ->
                list.sumOf { p ->
                    p.occurrences(period.start, period.endExclusive.minusDays(1)).count { ForecastEngine.key(p.id, it) !in settled } * kotlin.math.abs(p.amountCents)
                }
            }
            .filterValues { it > 0 }

    fun plannedIncome(planned: List<Planned>, period: BudgetPeriod): Long =
        planned.filter { it.isIncome }.sumOf { p -> p.occurrences(period.start, period.endExclusive.minusDays(1)).size * p.amountCents }

    const val HISTORY_MONTHS = 3L

    /**
     * Предложение лимитов: обязательная часть (регулярные списания категории за период) плюс средние
     * нерегулярные траты за последние месяцы. Если в сумме выходит больше дохода, нерегулярная часть
     * урезается пропорционально, чтобы план сходился с доходом.
     */
    fun suggestLimits(planned: List<Planned>, txs: List<Transaction>, period: BudgetPeriod, incomeCents: Long = plannedIncome(planned, period)): Map<Category, Long> {
        val fixed = plannedByCategory(planned, period)
        val from = period.start.minusMonths(HISTORY_MONTHS)
        val history = txs.filter { it.plannedId == null && it.date >= from && it.date < period.start }
        val months = history.minOfOrNull { it.date }?.let { ((ChronoUnit.DAYS.between(it, period.start) + 29) / 30).coerceIn(1, HISTORY_MONTHS) } ?: 1
        var flexible = spentByCategory(history, BudgetPeriod(from, period.start))
            .mapValues { (_, v) -> roundUp(v / months, 1_000) }
            .filterValues { it > 0 }
        val fixedTotal = fixed.values.sum()
        val flexibleTotal = flexible.values.sum()
        if (incomeCents > 0 && flexibleTotal > 0 && fixedTotal + flexibleTotal > incomeCents) {
            val available = (incomeCents - fixedTotal).coerceAtLeast(0)
            flexible = flexible.mapValues { (_, v) -> v * available / flexibleTotal / 500 * 500 }
        }
        return (fixed.keys + flexible.keys).associateWith { (fixed[it] ?: 0) + (flexible[it] ?: 0) }.filterValues { it > 0 }
    }

    private fun roundUp(value: Long, step: Long): Long = (value + step - 1) / step * step
}
