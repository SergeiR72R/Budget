package family.budget.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

data class DetectedRecurring(
    val planned: Planned,
    val occurrences: Int,
    val lastDate: LocalDate,
    /** Давно не списывалось — похоже, подписку уже отменили. В календарь не попадает, но показывается в списке. */
    val ended: Boolean,
)

/**
 * Поиск регулярных списаний и поступлений в истории операций.
 *
 * Идея: операции одного получателя с одинаковой суммой, идущие с шагом в месяц (4 недели, квартал), —
 * это договор или подписка. Если шаг ровный, а сумма плавает (счёт за связь, кредитка) — это тоже
 * регулярный платёж, но с переменной суммой. Продукты и парковки отсекаются сами: у них нет ровного шага.
 */
object RecurringDetector {
    private data class Cadence(val period: Period, val minGap: Long, val maxGap: Long, val minCount: Int)

    private val cadences = listOf(
        Cadence(Period.MONTHLY, 24, 38, 3),
        Cadence(Period.EVERY_2_MONTHS, 54, 68, 2),
        Cadence(Period.QUARTERLY, 82, 100, 2),
    )

    /** Категории, где платёж по своей природе договорной: здесь хватает «по разу в месяц три месяца подряд». */
    private val contractLike = setOf(Category.SUBSCRIPTIONS, Category.TELECOM, Category.INSURANCE, Category.LOANS, Category.HOUSING)

    fun detect(history: List<Transaction>, asOf: LocalDate = history.maxOfOrNull { it.date } ?: LocalDate.now()): List<DetectedRecurring> {
        val result = ArrayList<DetectedRecurring>()
        val candidates = history.filter {
            it.type != TxType.REFUND && it.type != TxType.CASH_WITHDRAWAL && it.type != TxType.CASH_DEPOSIT && it.payee.isNotBlank()
        }
        // Списание по договору и ручной перевод тому же получателю — разные платежи, поэтому тип входит в ключ.
        for ((key, all) in candidates.groupBy { Triple(Categorizer.payeeKey(it.payee), it.amountCents > 0, channel(it.type)) }) {
            if (key.first.length < 3) continue
            val rest = all.sortedBy { it.date }.toMutableList()

            // 1. Одинаковая сумма: у одного получателя может быть несколько подписок сразу.
            for (cluster in clusterByAmount(rest)) {
                val found = fit(cluster, variable = false, asOf, groupSize = all.size) ?: continue
                result += found
                rest.removeAll(cluster)
            }
            // 2. Ровный шаг при плавающей сумме (счёт за связь, кредитная карта).
            if (rest.size >= 2) fit(rest, variable = true, asOf, groupSize = all.size)?.let { result += it }
        }
        return result.sortedBy { it.planned.amountCents }
    }

    /** Не меньше двух третей дат лежат в пределах ±4 дней от типичного дня месяца (с переходом через конец месяца). */
    private fun sameDayOfMonth(dates: List<LocalDate>): Boolean {
        val typical = dates.map { it.dayOfMonth }.sorted()[dates.size / 2]
        val near = dates.count { d -> abs(d.dayOfMonth - typical).let { minOf(it, 30 - it) } <= 4 }
        return near * 3 >= dates.size * 2
    }

    private fun channel(type: TxType): Int = when (type) {
        TxType.DIRECT_DEBIT -> 1
        TxType.TRANSFER -> 2
        else -> 0
    }

    private fun clusterByAmount(txs: List<Transaction>): List<List<Transaction>> {
        val clusters = ArrayList<MutableList<Transaction>>()
        for (t in txs.sortedBy { it.amountCents }) {
            val last = clusters.lastOrNull()
            val ref = last?.last()?.amountCents
            if (ref != null && abs(t.amountCents - ref) <= maxOf(abs(ref) * 2 / 100, 5)) last += t else clusters += mutableListOf(t)
        }
        return clusters.filter { it.size >= 2 }.map { c -> c.sortedBy { it.date } }
    }

    private fun fit(txs: List<Transaction>, variable: Boolean, asOf: LocalDate, groupSize: Int): DetectedRecurring? {
        val dates = txs.map { it.date }.distinct().sorted()
        if (dates.size < 2) return null
        val last = txs.maxBy { it.date }
        val category = Categorizer().categorize(last).category
        val contract = last.type == TxType.DIRECT_DEBIT || last.type == TxType.SALARY || (last.type == TxType.TRANSFER && !variable)
        val gaps = dates.zipWithNext { a, b -> ChronoUnit.DAYS.between(a, b) }
        val median = gaps.sorted()[gaps.size / 2]

        var cadence = cadences.firstOrNull { median in it.minGap..it.maxGap }
        // Шаг должен быть ровным: не меньше двух третей интервалов в допуске (пропуск 1–2 месяцев простителен).
        val regular = cadence != null && gaps.count { g -> (1..3).any { k -> g in cadence!!.minGap * k..cadence!!.maxGap * k } } * 3 >= gaps.size * 2
        if (!regular) {
            // Запасной признак для подписок и договоров: по одному списанию в каждом из трёх месяцев подряд.
            val months = dates.map { it.year * 12 + it.monthValue }.distinct()
            val consecutive = months.size >= 3 && months.zipWithNext().all { (a, b) -> b - a == 1 } && txs.size <= months.size + 1
            if (!(consecutive && category in contractLike)) return null
            cadence = cadences.first()
        }
        cadence!!

        val ended = ChronoUnit.DAYS.between(last.date, asOf) > cadence.maxGap + 10
        val minCount = when {
            // Договорной платёж узнаём уже со второго месяца — но только пока он свежий.
            cadence.period == Period.MONTHLY && contract && !ended -> 2
            // Картой с плавающей суммой раз в месяц платят и случайно — нужно больше подтверждений.
            variable && !contract && category !in contractLike -> 4
            else -> cadence.minCount
        }
        if (dates.size < minCount) return null
        // Два-три совпадения у магазина, где покупают каждую неделю, — случайность, а не договор.
        if (dates.size < 4 && txs.size * 2 < groupSize) return null
        if (variable && txs.size > dates.size * 3 / 2 + 1) return null
        // Подписка списывается в один и тот же день месяца; покупки в магазине и парковка — когда придётся.
        if (!contract && category !in contractLike && !sameDayOfMonth(dates)) return null

        // Ровно 28 дней между списаниями — предоплаченные тарифы, а не календарный месяц.
        val period = if (cadence.period == Period.MONTHLY && gaps.size >= 3 && gaps.all { it in 27..29 } && gaps.count { it == 28L } * 2 > gaps.size) {
            Period.EVERY_4_WEEKS
        } else cadence.period

        // Постоянная сумма — берём последнюю (тариф мог вырасти); плавающая — медиану четырёх последних списаний.
        val amount = if (variable) txs.sortedBy { it.date }.takeLast(4).map { it.amountCents }.sorted().let { it[it.size / 2] } else last.amountCents
        val planned = Planned(
            id = "auto-" + Integer.toHexString((Categorizer.payeeKey(last.payee) + "|" + amount / 100 + "|" + period).hashCode()),
            name = last.payee,
            amountCents = amount,
            schedule = Schedule(period, last.date, if (amount > 0) DayShift.NEXT_BUSINESS_DAY else DayShift.NONE),
            category = category ?: if (amount > 0) Category.INCOME else Category.OTHER,
            matchPayee = last.payee,
            variableAmount = variable,
            active = !ended,
        )
        return DetectedRecurring(planned, txs.size, last.date, ended)
    }
}
