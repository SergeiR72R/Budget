package family.budget.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Ожидаемая операция. Если платёж уже частично оплачен, сумма в [planned] — только остаток,
 * а [paidCents] — сколько внесено раньше.
 */
data class ForecastEvent(val planned: Planned, val nominalDate: LocalDate, val overdue: Boolean = false, val paidCents: Long = 0)

data class DayPoint(
    val date: LocalDate,
    /** Остаток на конец дня, если тратить только на платежи плана. */
    val balanceCents: Long,
    val events: List<ForecastEvent>,
    /** Остаток на конец дня, если сверх плана тратить как обычно (см. [Forecast.usualDailyCents]). */
    val usualBalanceCents: Long = balanceCents,
)

data class Forecast(
    val today: LocalDate,
    val startBalanceCents: Long,
    val bufferCents: Long,
    val days: List<DayPoint>,
    /** Сколько можно тратить в день, чтобы ни разу не опуститься ниже подушки. 0, если денег уже не хватает. */
    val dailyAllowanceCents: Long,
    /** Сколько не хватает до подушки в худший день, если вообще ничего не тратить. 0, если хватает. */
    val shortfallCents: Long,
    val nextMainIncome: LocalDate?,
    /** Сумма регулярных списаний до главного поступления — эти деньги уже «заняты». */
    val reservedUntilIncomeCents: Long,
    /**
     * Свободные деньги: сколько можно потратить прямо сейчас одной покупкой, чтобы до главного поступления
     * хватило на все регулярные списания и остаток ни разу не опустился ниже подушки.
     */
    val freeNowCents: Long,
    /** Привычные траты в день сверх плана, по которым построена линия «как обычно»; 0 — истории пока мало. */
    val usualDailyCents: Long = 0,
) {
    val lowest: DayPoint get() = days.minBy { it.balanceCents }
    val firstBelowBuffer: DayPoint? get() = days.firstOrNull { it.balanceCents < bufferCents }
    /** День, когда при обычных тратах остаток впервые опустится ниже подушки. */
    val firstUsualBelowBuffer: DayPoint? get() = if (usualDailyCents > 0) days.firstOrNull { it.usualBalanceCents < bufferCents } else null
    val firstNegative: DayPoint? get() = days.firstOrNull { it.balanceCents < 0 }

    /** Дни до главного поступления: по ним считаются «занятые» и свободные деньги. */
    val untilIncome: List<DayPoint> get() = ForecastEngine.untilIncome(days, nextMainIncome)

    /** Поступления помимо главного, которых ждём до него (зарплата супруги, пособия). */
    val incomeUntilIncomeCents: Long
        get() = untilIncome.sumOf { day -> day.events.filter { it.planned.isIncome }.sumOf { it.planned.amountCents } }

    /**
     * Сколько останется сверх подушки к главному поступлению, если платить только по плану:
     * остаток + поступления − платежи плана − подушка. Отрицательное — столько не хватает.
     */
    val leftUntilIncomeCents: Long
        get() = startBalanceCents + incomeUntilIncomeCents - reservedUntilIncomeCents - bufferCents

    /** «Можно тратить до зарплаты» — дневной лимит, умноженный на дни до главного поступления. */
    val allowanceUntilIncomeCents: Long
        get() {
            val until = nextMainIncome ?: return dailyAllowanceCents * days.size
            val count = ChronoUnit.DAYS.between(today, until).coerceAtLeast(1)
            val byRate = dailyAllowanceCents * count
            // Дневной лимит округлён вниз до цента. Если его определяет именно остаток к зарплате,
            // показываем этот остаток целиком, без потерянных на округлении центов.
            return if (leftUntilIncomeCents - byRate in 0 until count) leftUntilIncomeCents else byRate
        }
}

/**
 * Прогноз остатка по дням.
 *
 * Сознательно осторожный: списания ставятся на номинальную дату (банк не спишет раньше, а позже — нам же лучше),
 * поступления — на следующий банковский день. Просроченные и ещё не пришедшие операции не теряются:
 * списание считается ожидаемым сегодня, поступление — завтра.
 */
object ForecastEngine {
    const val DEFAULT_HORIZON_DAYS = 90L
    /** Дневной лимит считаем по ближайшим неделям: дальше прогноз всё равно пересчитается. */
    const val ALLOWANCE_WINDOW_DAYS = 35L
    /** Сколько дней ждём операцию, не найденную в выписке, прежде чем считать её отменённой. */
    const val GRACE_DAYS = 6L
    /** Зарплата «того же месяца» для платежа после зарплаты — ближайшая в пределах стольких дней. */
    const val AFTER_INCOME_WINDOW_DAYS = 10L
    /** Сколько дней ждём неоплаченный платёж «в день зарплаты»: почти до следующего. */
    const val AFTER_INCOME_GRACE_DAYS = 20L

    /**
     * @param settled идентификаторы уже состоявшихся операций в виде "plannedId@номинальная-дата", см. [key]
     * @param usualDailyCents сколько семья обычно тратит в день сверх плана (для линии «как обычно»), см. [Budget.habit]
     * @param partPaid сколько уже внесено частями по платежам, см. [Ledger.partPaid]: в прогнозе остаётся только остаток
     */
    fun run(
        today: LocalDate,
        balanceCents: Long,
        planned: List<Planned>,
        settled: Set<String> = emptySet(),
        bufferCents: Long = 15_000,
        horizonDays: Long = DEFAULT_HORIZON_DAYS,
        usualDailyCents: Long = 0,
        partPaid: Map<String, Long> = emptyMap(),
    ): Forecast {
        val end = today.plusDays(horizonDays)
        val mainIncome = Budget.mainIncome(planned)
        class Pending(val planned: Planned, val date: LocalDate, var actual: LocalDate, val overdue: Boolean, val paid: Long)
        val pending = ArrayList<Pending>()
        for (p in planned.filter { it.active }) {
            val effective = if (p.isIncome && p.schedule.shift == DayShift.NONE) {
                p.copy(schedule = p.schedule.copy(shift = DayShift.NEXT_BUSINESS_DAY))
            } else p
            // Операции привязываются к номинальной дате (25-е), а в календаре платёж стоит на банковском дне (28-е):
            // состоявшимся считаем платёж, закрытый по любой из двух дат.
            val shift = effective.schedule.shift
            val nominalByActual = if (shift == DayShift.NONE) emptyMap() else {
                effective.schedule.copy(shift = DayShift.NONE).occurrences(today.minusDays(GRACE_DAYS + 10), end).associateBy { BankDays.shift(it, shift) }
            }
            // Платёж «в день зарплаты» обязателен: ждём его, пока не оплачен, а не списываем со счетов через неделю.
            val grace = if (p.afterIncome == true && !p.isIncome) AFTER_INCOME_GRACE_DAYS else GRACE_DAYS
            for (date in effective.occurrences(today.minusDays(grace), end)) {
                val nominal = nominalByActual[date] ?: date
                if (key(p.id, date) in settled || key(p.id, nominal) in settled) continue
                val paid = (partPaid[key(p.id, nominal)] ?: 0) + if (nominal != date) partPaid[key(p.id, date)] ?: 0 else 0
                // Части в сумме покрыли план — платёж состоялся.
                if (paid != 0L && p.restAfter(paid) == 0L) continue
                val overdue = date < today
                val actual = when {
                    !overdue -> date
                    p.isIncome -> BankDays.shift(today.plusDays(1), DayShift.NEXT_BUSINESS_DAY)
                    else -> today
                }
                pending += Pending(p, date, actual, overdue, paid)
            }
        }
        // Платёж, который делают сами с зарплаты (аренда), стоит в прогнозе в день зарплаты своего месяца:
        // пока она не пришла — вместе с ней, когда бы её ни ждали; когда пришла, а платёж ещё не сделан — сегодня.
        val incomes = pending.filter { it.planned.id == mainIncome?.id }.associateBy { it.date }
        val paydays = mainIncome?.let { main ->
            val shifted = if (main.schedule.shift == DayShift.NONE) main.copy(schedule = main.schedule.copy(shift = DayShift.NEXT_BUSINESS_DAY)) else main
            shifted.occurrences(today.minusDays(AFTER_INCOME_GRACE_DAYS + AFTER_INCOME_WINDOW_DAYS), end)
        }.orEmpty()
        for (e in pending) {
            if (e.planned.afterIncome != true || e.planned.isIncome) continue
            val payday = paydays.minByOrNull { kotlin.math.abs(ChronoUnit.DAYS.between(it, e.date)) } ?: continue
            if (kotlin.math.abs(ChronoUnit.DAYS.between(payday, e.date)) > AFTER_INCOME_WINDOW_DAYS) continue
            e.actual = incomes[payday]?.actual ?: today
        }
        val byDate = HashMap<LocalDate, MutableList<ForecastEvent>>()
        for (e in pending) {
            byDate.getOrPut(e.actual) { ArrayList() } += ForecastEvent(if (e.paid == 0L) e.planned else e.planned.copy(amountCents = e.planned.restAfter(e.paid)), e.date, e.overdue, e.paid)
        }

        // Разовый платёж за горизонтом обычного окна тоже должен влиять на дневной лимит уже сегодня:
        // на отпуск через два месяца деньги откладываются постепенно, а не в последний день.
        val lastOneTime = byDate.entries.filter { (_, events) -> events.any { it.planned.isOneTime && !it.planned.isIncome } }.maxOfOrNull { it.key }
        val window = maxOf(ALLOWANCE_WINDOW_DAYS, lastOneTime?.let { ChronoUnit.DAYS.between(today, it) + 1 } ?: 0)

        val days = ArrayList<DayPoint>()
        var fixedOnly = balanceCents
        var worstRatePerDay = Long.MAX_VALUE
        var worstGap = Long.MAX_VALUE
        var d = today
        var index = 0L
        while (d <= end) {
            val events = byDate[d].orEmpty().sortedBy { it.planned.amountCents }
            fixedOnly += events.sumOf { it.planned.amountCents }
            index++
            if (index <= window) {
                val room = fixedOnly - bufferCents
                worstGap = minOf(worstGap, room)
                worstRatePerDay = minOf(worstRatePerDay, Math.floorDiv(room, index))
            }
            days += DayPoint(d, fixedOnly, events, fixedOnly - usualDailyCents * index)
            d = d.plusDays(1)
        }

        val nextMain = days.firstOrNull { day -> day.date > today && day.events.any { it.planned.id == mainIncome?.id } }?.date

        val untilIncome = untilIncome(days, nextMain)
        val reserved = -untilIncome.sumOf { day -> day.events.filter { !it.planned.isIncome }.sumOf { it.planned.amountCents } }
        // Худшая точка до зарплаты без учёта повседневных трат: всё, что выше подушки в этот день, свободно уже сегодня.
        val free = untilIncome.minOfOrNull { it.balanceCents - bufferCents } ?: 0

        return Forecast(
            today = today,
            startBalanceCents = balanceCents,
            bufferCents = bufferCents,
            days = days,
            dailyAllowanceCents = worstRatePerDay.coerceAtLeast(0),
            shortfallCents = (-worstGap).coerceAtLeast(0),
            nextMainIncome = nextMain,
            reservedUntilIncomeCents = reserved,
            freeNowCents = free.coerceAtLeast(0),
            usualDailyCents = usualDailyCents,
        )
    }

    fun untilIncome(days: List<DayPoint>, nextMain: LocalDate?): List<DayPoint> =
        days.takeWhile { nextMain == null || it.date < nextMain }.take(ALLOWANCE_WINDOW_DAYS.toInt())

    fun key(plannedId: String, nominalDate: LocalDate): String = "$plannedId@$nominalDate"
}
