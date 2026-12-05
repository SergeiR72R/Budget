package family.budget.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

enum class PaceLevel { BELOW, USUAL, ABOVE }

/**
 * «Сейчас» против «обычно к этому дню периода». Обычное — медиана по прошлым бюджетным периодам,
 * [lowCents]..[highCents] — наименьшее и наибольшее значение за те же периоды.
 */
data class Pace(
    val spentCents: Long,
    val typicalCents: Long,
    val lowCents: Long,
    val highCents: Long,
    /** Сколько обычно уходит за весь период. */
    val typicalFullCents: Long,
    /** Сколько обычно уходит за оставшиеся дни периода. */
    val restCents: Long,
) {
    val diffCents: Long get() = spentCents - typicalCents
    val diffPercent: Long get() = if (typicalCents > 0) abs(diffCents) * 100 / typicalCents else 0
    /** Ожидаемый итог периода: уже потраченное плюс обычный остаток. */
    val projectedCents: Long get() = spentCents + restCents

    /** Заметное отклонение — за пределами всего, что бывало раньше, и не на копейки. */
    val level: PaceLevel
        get() {
            val notable = abs(diffCents) >= maxOf(Insights.NOTABLE_CENTS, typicalCents * Insights.NOTABLE_PERCENT / 100)
            return when {
                notable && spentCents > highCents -> PaceLevel.ABOVE
                notable && spentCents < lowCents -> PaceLevel.BELOW
                else -> PaceLevel.USUAL
            }
        }
}

data class CategoryPace(
    val category: Category,
    val pace: Pace,
    /** Лимит категории целиком, как на вкладке «Бюджет»; 0 — лимита нет. */
    val limitCents: Long = 0,
    /** На сколько процентов два последних периода отличаются от предыдущих; null — мало истории или разница мала. */
    val trendPercent: Int? = null,
    /** Среднее за два последних периода и за предыдущие — для объяснения тренда. */
    val recentCents: Long = 0,
    val earlierCents: Long = 0,
    /** Регулярные платежи плана в этой категории за период: они входят в лимит, но не в повседневные траты. */
    val plannedCents: Long = 0,
) {
    /** Часть лимита на свободные траты; 0 — лимита нет или он целиком занят платежами плана. */
    val flexibleLimitCents: Long get() = (limitCents - plannedCents).coerceAtLeast(0)
    /** Ожидаемый итог категории вместе с платежами плана — его и сравниваем с лимитом. */
    val projectedTotalCents: Long get() = pace.projectedCents + plannedCents
}

enum class Tone { GOOD, INFO, WARN }

data class Finding(val tone: Tone, val text: String)

/** Точка графика: день периода, обычный накопленный расход с разбросом и текущий (null — день ещё не наступил). */
data class CurvePoint(val day: Int, val typicalCents: Long, val lowCents: Long, val highCents: Long, val currentCents: Long?)

/** Утренний разбор: как идут повседневные траты по сравнению с обычным. */
data class DailyInsight(
    val today: LocalDate,
    val period: BudgetPeriod,
    /** Сколько дней периода прошло; вчерашний — последний. */
    val day: Int,
    /** Сегодня день зарплаты: разбор подводит итог только что закончившегося периода. */
    val closed: Boolean,
    /** По скольким прошлым периодам посчитано «обычно». */
    val periods: Int,
    val total: Pace,
    val categories: List<CategoryPace>,
    val yesterdayCents: Long,
    /** Порог крупной разовой покупки и такие покупки в этом периоде: в сравнение они не входят. */
    val largeCents: Long,
    val largeCount: Int,
    val largeTotalCents: Long,
    val curve: List<CurvePoint>,
    val findings: List<Finding>,
    val headline: String,
) {
    val daysLeft: Int get() = (period.totalDays - day).toInt().coerceAtLeast(0)
}

/**
 * Анализ динамики повседневных трат — без ИИ, по истории операций.
 *
 * Сравнение идёт не с равномерным темпом, а с тем, как семья обычно тратит к этому дню периода: после зарплаты
 * траты выше, к концу периода ниже, и линейная оценка в первые дни ложно показывала бы перерасход.
 * Повседневные траты — всё, что не привязано к платежам плана; возвраты уменьшают расход категории;
 * крупные разовые покупки (см. [Budget.largePurchaseCents]) считаются отдельно.
 */
object Insights {
    const val MAX_PERIODS = 6
    const val MIN_PERIODS = 3
    /** Отклонение меньше этого — не новость. */
    const val NOTABLE_CENTS = 3_000L
    const val NOTABLE_PERCENT = 15L
    private const val TREND_PERCENT = 25
    private const val TREND_CENTS = 5_000L

    private fun category(tx: Transaction): Category = tx.category ?: if (tx.amountCents < 0) Category.OTHER else Category.INCOME
    private fun isEveryday(tx: Transaction): Boolean = tx.plannedId == null && category(tx).isSpending

    /** Накопленные повседневные траты одного периода по дням: индекс n — сумма за первые n дней. */
    class Curve(val period: BudgetPeriod, txs: List<Transaction>, largeCents: Long) {
        private val length = period.totalDays.toInt()
        private val byCategory = HashMap<Category, LongArray>()
        private val all = LongArray(length + 1)
        var largeCount = 0; private set
        var largeTotalCents = 0L; private set

        init {
            for (tx in txs) {
                if (tx.date !in period || !isEveryday(tx)) continue
                if (-tx.amountCents > largeCents) { largeCount++; largeTotalCents -= tx.amountCents; continue }
                val index = ChronoUnit.DAYS.between(period.start, tx.date).toInt() + 1
                byCategory.getOrPut(category(tx)) { LongArray(length + 1) }[index] -= tx.amountCents
                all[index] -= tx.amountCents
            }
            for (array in byCategory.values + listOf(all)) for (i in 1..length) array[i] += array[i - 1]
        }

        val categories: Set<Category> get() = byCategory.keys
        /** Потрачено за первые [days] дней периода; [category] = null — по всем категориям. */
        fun spent(category: Category?, days: Int): Long {
            val array = if (category == null) all else byCategory[category] ?: return 0
            return array[days.coerceIn(0, length)]
        }
        fun full(category: Category?): Long = spent(category, length)
    }

    /** Прошлые полные периоды (от старых к новым), по которым считается «обычно». */
    class History(val curves: List<Curve>, val largeCents: Long) {
        fun pace(category: Category?, days: Int, spentCents: Long): Pace {
            val at = curves.map { it.spent(category, days) }
            val full = curves.map { it.full(category) }
            return Pace(spentCents, median(at), at.min(), at.max(), median(full), median(full.zip(at) { f, a -> f - a }))
        }

        /** Сколько обычно уходит по каждой категории за дни периода после [days]-го. */
        fun rest(days: Int): Map<Category, Long> =
            curves.flatMapTo(HashSet()) { it.categories }.associateWith { c -> median(curves.map { it.full(c) - it.spent(c, days) }).coerceAtLeast(0) }
    }

    fun median(values: List<Long>): Long {
        if (values.isEmpty()) return 0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }

    /** Полные бюджетные периоды до [before], покрытые историей операций; null — их меньше [MIN_PERIODS]. */
    fun history(planned: List<Planned>, txs: List<Transaction>, before: LocalDate): History? {
        val main = Budget.mainIncome(planned) ?: return null
        val first = txs.minOfOrNull { it.date } ?: return null
        val starts = main.schedule.copy(shift = DayShift.NONE).occurrences(first, before)
        val periods = starts.zipWithNext { a, b -> BudgetPeriod(a, b) }.takeLast(MAX_PERIODS)
        if (periods.size < MIN_PERIODS) return null
        val everyday = txs.filter { isEveryday(it) && it.amountCents < 0 && it.date >= periods.first().start && it.date < before }
        val large = Budget.largePurchaseCents(everyday.map { -it.amountCents })
        return History(periods.map { Curve(it, txs, large) }, large)
    }

    /**
     * Сколько обычно тратится по категориям за оставшиеся дни текущего периода (сегодняшний день включён) —
     * для прогноза расхода к концу периода. null — истории мало.
     */
    fun expectedRest(planned: List<Planned>, txs: List<Transaction>, today: LocalDate): Map<Category, Long>? {
        val period = Budget.period(planned, today)
        return history(planned, txs, period.start)?.rest(ChronoUnit.DAYS.between(period.start, today).toInt())
    }

    /**
     * Утренний разбор на [today]. [limits] — лимиты категорий, [fixed] — регулярные платежи плана по категориям
     * за период (см. [Budget.plannedByCategory]), [forecast] — прогноз счёта (нужен для вывода «хватит ли до
     * зарплаты»). null — истории меньше [MIN_PERIODS] периодов.
     */
    fun daily(
        planned: List<Planned>,
        txs: List<Transaction>,
        today: LocalDate,
        limits: Map<Category, Long> = emptyMap(),
        forecast: Forecast? = null,
        fixed: Map<Category, Long> = emptyMap(),
    ): DailyInsight? {
        val current = Budget.period(planned, today)
        val passed = ChronoUnit.DAYS.between(current.start, today).toInt()
        // В день зарплаты новый период ещё пуст: подводим итог закончившегося.
        val closed = passed == 0
        val period = if (closed) Budget.period(planned, today.minusDays(1)) else current
        val day = if (closed) period.totalDays.toInt() else passed
        val history = history(planned, txs, period.start) ?: return null
        val now = Curve(period, txs, history.largeCents)

        val total = history.pace(null, day, now.spent(null, day))
        val categories = (now.categories + history.curves.flatMap { it.categories }).distinct().map { c ->
            val pace = history.pace(c, day, now.spent(c, day))
            val full = history.curves.map { it.full(c) }
            val recent = full.takeLast(2).average().toLong()
            val earlier = if (full.size >= 4) full.dropLast(2).average().toLong() else 0
            val trend = if (earlier > 0 && abs(recent - earlier) >= TREND_CENTS) ((recent - earlier) * 100 / earlier).toInt() else null
            CategoryPace(c, pace, limits[c] ?: 0, trend?.takeIf { abs(it) >= TREND_PERCENT }, recent, earlier, fixed[c] ?: 0)
        }.filter { it.pace.spentCents != 0L || it.pace.typicalFullCents > 0 || it.pace.highCents > 0 }
            .sortedByDescending { maxOf(it.pace.spentCents, it.pace.typicalCents) }

        val yesterday = now.spent(null, day) - now.spent(null, day - 1)
        val curve = (0..period.totalDays.toInt()).map { d ->
            val p = history.pace(null, d, 0)
            CurvePoint(d, p.typicalCents, p.lowCents, p.highCents, if (d <= day) now.spent(null, d) else null)
        }
        val unsorted = txs.filter { it.date in period && it.date < today && isEveryday(it) && it.amountCents < 0 && it.category == null }
        val draft = DailyInsight(
            today, period, day, closed, history.curves.size, total, categories, yesterday,
            history.largeCents, now.largeCount, now.largeTotalCents, curve, emptyList(), "",
        )
        val findings = findings(draft, forecast, unsorted.size, -unsorted.sumOf { it.amountCents })
        return draft.copy(findings = findings, headline = headline(draft, forecast))
    }

    /** Сколько обычно уходит до ближайшей зарплаты: остаток периода, приведённый к числу дней до неё. */
    fun restUntilIncome(insight: DailyInsight, forecast: Forecast): Long {
        val until = forecast.nextMainIncome?.let { ChronoUnit.DAYS.between(insight.today, it) } ?: insight.daysLeft.toLong()
        return if (insight.daysLeft > 0) insight.total.restCents * until / insight.daysLeft else 0
    }

    private fun headline(i: DailyInsight, forecast: Forecast?): String {
        if (!i.closed && forecast != null) {
            if (forecast.shortfallCents > 0) return "Не хватает ${Money.round(forecast.shortfallCents)} на платежи плана"
            val gap = restUntilIncome(i, forecast) - forecast.allowanceUntilIncomeCents
            if (gap >= NOTABLE_CENTS) return "До зарплаты может не хватить ${Money.round(gap)}"
        }
        val scope = if (i.closed) "Период закрыт: траты" else "Траты"
        return when (i.total.level) {
            PaceLevel.ABOVE -> "$scope на ${i.total.diffPercent} % выше обычного"
            PaceLevel.BELOW -> "$scope на ${i.total.diffPercent} % ниже обычного"
            PaceLevel.USUAL -> if (i.closed) "Период закрыт: траты как обычно" else "Траты идут как обычно"
        }
    }

    private fun findings(i: DailyInsight, forecast: Forecast?, unsortedCount: Int, unsortedCents: Long): List<Finding> {
        val out = ArrayList<Finding>()
        val t = i.total
        val moment = if (i.closed) "за период" else "к этому дню"
        val start = if (i.closed) "За закончившийся период потрачено" else "С начала периода потрачено"
        out += when (t.level) {
            PaceLevel.ABOVE -> Finding(Tone.WARN, "$start ${Money.round(t.spentCents)} — на ${Money.round(t.diffCents)} (${t.diffPercent} %) больше обычного $moment (${Money.round(t.typicalCents)}).")
            PaceLevel.BELOW -> Finding(Tone.GOOD, "$start ${Money.round(t.spentCents)} — на ${Money.round(-t.diffCents)} (${t.diffPercent} %) меньше обычного $moment (${Money.round(t.typicalCents)}).")
            PaceLevel.USUAL -> Finding(Tone.INFO, "$start ${Money.round(t.spentCents)} — близко к обычному $moment (${Money.round(t.typicalCents)}; в прошлые периоды от ${Money.round(t.lowCents)} до ${Money.round(t.highCents)}).")
        }
        if (!i.closed && forecast != null) {
            val allowance = forecast.dailyAllowanceCents
            if (i.yesterdayCents > 0 && forecast.shortfallCents == 0L) {
                out += if (i.yesterdayCents > allowance) Finding(Tone.WARN, "Вчера потрачено ${Money.round(i.yesterdayCents)} — больше дневного лимита ${Money.round(allowance)}.")
                else Finding(Tone.GOOD, "Вчера потрачено ${Money.round(i.yesterdayCents)} — в пределах дневного лимита ${Money.round(allowance)}.")
            }
            val rest = restUntilIncome(i, forecast)
            val free = forecast.allowanceUntilIncomeCents
            if (forecast.shortfallCents > 0) {
                out += Finding(Tone.WARN, "Свободных денег до зарплаты нет: на платежи плана не хватает ${Money.round(forecast.shortfallCents)}, а на повседневное обычно уходит ещё ${Money.round(rest)}.")
            } else if (rest - free >= NOTABLE_CENTS) {
                out += Finding(Tone.WARN, "До зарплаты обычно уходит ещё ${Money.round(rest)}, а свободно ${Money.round(free)} — не хватит около ${Money.round(rest - free)}. Чтобы уложиться, держитесь ${Money.round(allowance)} в день.")
            } else if (rest > 0) {
                out += Finding(Tone.GOOD, "До зарплаты обычно уходит ещё ${Money.round(rest)} — свободных ${Money.round(free)} на это хватает.")
            }
        } else if (i.yesterdayCents > 0 && !i.closed) {
            out += Finding(Tone.INFO, "Вчера потрачено ${Money.round(i.yesterdayCents)}.")
        }

        val above = i.categories.filter { it.pace.level == PaceLevel.ABOVE }.sortedByDescending { it.pace.diffCents }
        for (c in above.take(3)) {
            out += Finding(Tone.WARN, "${c.category.title}: ${Money.round(c.pace.spentCents)} — на ${Money.round(c.pace.diffCents)} больше обычного $moment (${Money.round(c.pace.typicalCents)}), такого в прошлые периоды не было.")
        }
        if (!i.closed) {
            val over = i.categories
                .filter { it.flexibleLimitCents > 0 && it !in above.take(3) && it.projectedTotalCents - it.limitCents >= NOTABLE_CENTS }
                .sortedByDescending { it.projectedTotalCents - it.limitCents }
            for (c in over.take(2)) {
                val withPlan = if (c.plannedCents > 0) " вместе с платежами плана" else ""
                out += Finding(Tone.WARN, "${c.category.title}: при обычных тратах к концу периода$withPlan выйдет около ${Money.round(c.projectedTotalCents)} при лимите ${Money.round(c.limitCents)}.")
            }
        }
        i.categories.filter { it.pace.level == PaceLevel.BELOW }.maxByOrNull { -it.pace.diffCents }?.let { c ->
            out += Finding(Tone.GOOD, "${c.category.title}: ${Money.round(c.pace.spentCents)} — на ${Money.round(-c.pace.diffCents)} меньше обычного $moment (${Money.round(c.pace.typicalCents)}).")
        }
        if (i.largeCount > 0) {
            out += Finding(Tone.INFO, "Крупные покупки (дороже ${Money.round(i.largeCents)}) в этом периоде: ${i.largeCount} на ${Money.round(i.largeTotalCents)} — в сравнение с обычным они не входят.")
        }
        i.categories.filter { (it.trendPercent ?: 0) > 0 }.maxByOrNull { it.recentCents - it.earlierCents }?.let { c ->
            out += Finding(Tone.INFO, "${c.category.title} растёт: за два последних периода в среднем ${Money.round(c.recentCents)} против ${Money.round(c.earlierCents)} раньше.")
        }
        if (unsortedCount > 0 && unsortedCents >= NOTABLE_CENTS) {
            out += Finding(Tone.INFO, "Без категории: операций — $unsortedCount, на ${Money.round(unsortedCents)}. Разберите их в журнале, и разбор станет точнее.")
        }
        return out
    }
}
