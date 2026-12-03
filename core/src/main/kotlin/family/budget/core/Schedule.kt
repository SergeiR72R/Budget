package family.budget.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit

enum class Period(val title: String, val months: Long = 0, val days: Long = 0) {
    MONTHLY("каждый месяц", months = 1),
    EVERY_4_WEEKS("каждые 4 недели", days = 28),
    EVERY_2_MONTHS("раз в 2 месяца", months = 2),
    QUARTERLY("раз в квартал", months = 3),
    HALF_YEARLY("раз в полгода", months = 6),
    YEARLY("раз в год", months = 12),
    /** Разовый платёж: одна дата, без повторений. */
    ONCE("один раз"),
}

enum class DayShift { NONE, NEXT_BUSINESS_DAY, PREVIOUS_BUSINESS_DAY }

/** Банковские дни по календарю TARGET2 — по нему проводятся SEPA-списания и зачисления. */
object BankDays {
    fun isBusinessDay(d: LocalDate): Boolean {
        if (d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY) return false
        if (d.dayOfMonth == 1 && (d.monthValue == 1 || d.monthValue == 5)) return false
        if (d.monthValue == 12 && (d.dayOfMonth == 25 || d.dayOfMonth == 26)) return false
        val easter = easterSunday(d.year)
        return d != easter.minusDays(2) && d != easter.plusDays(1)
    }

    fun shift(d: LocalDate, shift: DayShift): LocalDate {
        var r = d
        when (shift) {
            DayShift.NONE -> {}
            DayShift.NEXT_BUSINESS_DAY -> while (!isBusinessDay(r)) r = r.plusDays(1)
            DayShift.PREVIOUS_BUSINESS_DAY -> while (!isBusinessDay(r)) r = r.minusDays(1)
        }
        return r
    }

    /** Алгоритм Гаусса (григорианский календарь). */
    fun easterSunday(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = (h + l - 7 * m + 114) % 31 + 1
        return LocalDate.of(year, month, day)
    }
}

/**
 * Расписание: [anchor] — любая дата, на которую платёж приходится (например, прошлое списание).
 * Для месячных периодов день месяца берётся из anchor и обрезается по длине месяца (31 -> 28/30).
 */
data class Schedule(
    val period: Period,
    val anchor: LocalDate,
    val shift: DayShift = DayShift.NONE,
) {
    /** Номинальная дата k-го повторения относительно anchor (k может быть отрицательным). */
    private fun nominal(k: Long): LocalDate =
        if (period.days > 0) anchor.plusDays(k * period.days) else anchor.plusMonths(k * period.months)

    /** Все даты в [from, to] включительно, по возрастанию, уже со сдвигом на банковский день. */
    fun occurrences(from: LocalDate, to: LocalDate): List<LocalDate> {
        if (to < from) return emptyList()
        if (period == Period.ONCE) return listOfNotNull(BankDays.shift(anchor, shift).takeIf { it in from..to })
        // Грубая оценка стартового индекса с запасом в обе стороны: сдвиг на банковский день двигает дату.
        // Оценка снизу: вперёд делим на самый длинный шаг, назад — на самый короткий.
        val daysFromAnchor = ChronoUnit.DAYS.between(anchor, from)
        val step = when {
            period.days > 0 -> period.days
            daysFromAnchor >= 0 -> period.months * 31
            else -> period.months * 28
        }
        var k = Math.floorDiv(daysFromAnchor, step) - 2
        val result = ArrayList<LocalDate>()
        while (true) {
            val nominalDate = nominal(k)
            if (nominalDate > to.plusDays(7)) break
            val actual = BankDays.shift(nominalDate, shift)
            if (actual in from..to) result += actual
            k++
        }
        return result
    }

    fun next(onOrAfter: LocalDate): LocalDate = occurrences(onOrAfter, onOrAfter.plusMonths(13)).first()
    fun previous(onOrBefore: LocalDate): LocalDate? = occurrences(onOrBefore.minusMonths(13), onOrBefore).lastOrNull()
}

/**
 * Запланированное регулярное движение денег: списание (amountCents < 0) или поступление (> 0).
 * Зарплаты, пособия, аренда, подписки — всё это один и тот же тип, поэтому календарь и прогноз общие.
 */
data class Planned(
    val id: String,
    val name: String,
    val amountCents: Long,
    val schedule: Schedule,
    val category: Category,
    /** Начало названия получателя, как оно приходит из банка (регистр не важен). */
    val matchPayee: String = name,
    /** Сумма плавает (счёт за связь, кредитная карта) — сопоставляем с широким допуском. */
    val variableAmount: Boolean = false,
    val active: Boolean = true,
    /** Первая выплата не раньше этой даты (например, пособие после Sperrzeit). */
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
    val owner: String = "",
    /**
     * Платёж делается вручную после главного поступления (аренда переводом после зарплаты): если зарплата из-за
     * выходных или праздников придёт позже даты платежа, прогноз ставит платёж на день её прихода.
     * null — ещё не определено: решается по истории, см. [Ledger.paidAfterIncome].
     */
    val afterIncome: Boolean? = null,
) {
    val isIncome: Boolean get() = amountCents > 0

    /** Разовый платёж или поступление (отпуск, ремонт, возврат налога), а не регулярный. */
    val isOneTime: Boolean get() = schedule.period == Period.ONCE

    /** Сколько платежей осталось, начиная с [from]; null — платёж бессрочный. */
    fun remaining(from: LocalDate): Int? = endDate?.let { occurrences(from, it).size }

    /** Рассрочка: оставить ровно [count] платежей, начиная с [from], после чего платёж сам исчезает из календаря. */
    fun endingAfter(count: Int, from: LocalDate): Planned {
        require(count > 0) { "Нужен хотя бы один платёж" }
        val open = copy(endDate = null)
        val dates = open.occurrences(from, from.plusYears(count.toLong() + 1))
        return open.copy(endDate = dates[count - 1])
    }

    fun occurrences(from: LocalDate, to: LocalDate): List<LocalDate> {
        if (!active) return emptyList()
        val lo = if (startDate != null && startDate > from) startDate else from
        val hi = if (endDate != null && endDate < to) endDate else to
        return schedule.occurrences(lo, hi)
    }
}
