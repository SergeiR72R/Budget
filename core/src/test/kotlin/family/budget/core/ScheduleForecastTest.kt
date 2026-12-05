package family.budget.core

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScheduleForecastTest {
    private fun d(s: String) = LocalDate.parse(s)

    @Test fun bankDays() {
        assertEquals(d("2026-04-05"), BankDays.easterSunday(2026))
        assertFalse(BankDays.isBusinessDay(d("2026-04-03"))) // Страстная пятница
        assertFalse(BankDays.isBusinessDay(d("2026-04-06"))) // Пасхальный понедельник
        assertFalse(BankDays.isBusinessDay(d("2026-12-25")))
        assertTrue(BankDays.isBusinessDay(d("2026-10-26")))
        assertEquals(d("2026-10-26"), BankDays.shift(d("2026-10-25"), DayShift.NEXT_BUSINESS_DAY)) // 25-е — воскресенье
        assertEquals(d("2026-07-24"), BankDays.shift(d("2026-07-25"), DayShift.PREVIOUS_BUSINESS_DAY))
    }

    @Test fun monthlyClampsToMonthLength() {
        val s = Schedule(Period.MONTHLY, d("2026-01-31"))
        assertEquals(listOf(d("2026-01-31"), d("2026-02-28"), d("2026-03-31"), d("2026-04-30")), s.occurrences(d("2026-01-01"), d("2026-04-30")))
    }

    @Test fun periodsAndDistantRanges() {
        assertEquals(listOf(d("2027-02-13"), d("2027-05-13")), Schedule(Period.QUARTERLY, d("2026-11-13")).occurrences(d("2026-11-14"), d("2027-06-01")))
        assertEquals(listOf(d("2026-12-09"), d("2027-01-06")), Schedule(Period.EVERY_4_WEEKS, d("2026-11-11")).occurrences(d("2026-12-01"), d("2027-01-31")))
        // Далеко от anchor в обе стороны ничего не теряется.
        val monthly = Schedule(Period.MONTHLY, d("2026-06-15"))
        assertEquals(12, monthly.occurrences(d("2046-01-01"), d("2046-12-31")).size)
        assertEquals(12, monthly.occurrences(d("2006-01-01"), d("2006-12-31")).size)
        assertEquals(d("2026-12-15"), monthly.next(d("2026-12-03")))
        assertEquals(d("2026-11-15"), monthly.previous(d("2026-12-03")))
    }

    private val salary = Planned("salary", "Зарплата", 360_000, Schedule(Period.MONTHLY, d("2026-11-25")), Category.INCOME)
    private val child = Planned("kg", "Kindergeld", 25_900, Schedule(Period.MONTHLY, d("2026-11-20")), Category.INCOME)
    private val rent = Planned("rent", "Аренда", -90_000, Schedule(Period.MONTHLY, d("2026-11-28")), Category.HOUSING)
    private val loan = Planned("loan", "Кредит", -25_000, Schedule(Period.MONTHLY, d("2026-12-01")), Category.LOANS)
    private val car = Planned("car", "Автостраховка", -28_000, Schedule(Period.QUARTERLY, d("2026-11-13")), Category.INSURANCE)
    private val plan = listOf(salary, child, rent, loan, car)
    /** Аренда от 28.11 и кредит от 1.12 уже прошли по счёту. */
    private val paid = setOf(ForecastEngine.key("rent", d("2026-11-28")), ForecastEngine.key("loan", d("2026-12-01")))

    @Test fun balanceByDay() {
        val f = ForecastEngine.run(d("2026-12-02"), 100_000, plan, paid, bufferCents = 15_000, horizonDays = 60)
        fun on(date: String) = f.days.first { it.date == d(date) }.balanceCents
        assertEquals(100_000, on("2026-12-02"))
        assertEquals(100_000, on("2026-12-20")) // 20.12 — воскресенье, Kindergeld придёт в понедельник
        assertEquals(125_900, on("2026-12-21"))
        // 25–26.12 — праздники, 27.12 — воскресенье: осторожный прогноз ждёт зарплату только 28-го.
        assertEquals(125_900, on("2026-12-27"))
        assertEquals(125_900 + 360_000 - 90_000, on("2026-12-28"))
        assertEquals(d("2026-12-28"), f.nextMainIncome)
        assertNull(f.firstNegative)
    }

    @Test fun allowanceNeverBreaksBuffer() {
        val f = ForecastEngine.run(d("2026-12-02"), 100_000, plan, paid, bufferCents = 15_000)
        assertTrue(f.dailyAllowanceCents > 0)
        assertEquals(0, f.shortfallCents)
        // Если тратить ровно дневной лимит, остаток в окне расчёта не опускается ниже подушки.
        val spending = ForecastEngine.run(d("2026-12-02"), 100_000, plan, paid, bufferCents = 15_000, usualDailyCents = f.dailyAllowanceCents)
        assertTrue(spending.days.take(ForecastEngine.ALLOWANCE_WINDOW_DAYS.toInt()).all { it.usualBalanceCents >= 15_000 })
        assertNull(spending.days.take(ForecastEngine.ALLOWANCE_WINDOW_DAYS.toInt()).firstOrNull { it.usualBalanceCents < 15_000 })
        // Линия «только план» от привычных трат не зависит.
        assertEquals(f.days.map { it.balanceCents }, spending.days.map { it.balanceCents })
        assertEquals(f.freeNowCents, spending.freeNowCents)
        // Лишний цент в день уже пробивает подушку.
        val over = ForecastEngine.run(d("2026-12-02"), 100_000, plan, paid, bufferCents = 15_000, usualDailyCents = f.dailyAllowanceCents + 100)
        assertTrue(over.days.take(ForecastEngine.ALLOWANCE_WINDOW_DAYS.toInt()).any { it.usualBalanceCents < 15_000 })
        assertNotNull(over.firstUsualBelowBuffer)
        assertNull(f.firstUsualBelowBuffer)
    }

    @Test fun shortfallBeforeQuarterlyCharge() {
        // 10 февраля на счёте 300 €: 13-го спишется страховка 280 €, до Kindergeld ещё неделя.
        val f = ForecastEngine.run(d("2027-02-10"), 30_000, plan, bufferCents = 15_000)
        assertEquals(0, f.dailyAllowanceCents)
        assertEquals(15_000 - (30_000 - 28_000), f.shortfallCents)
        assertEquals(d("2027-02-13"), assertNotNull(f.firstBelowBuffer).date)
        assertEquals("car", f.lowest.events.single().planned.id)
    }

    @Test fun settledAndOverdue() {
        val today = d("2026-12-02")
        assertEquals(100_000, ForecastEngine.run(today, 100_000, plan, paid).days.first().balanceCents)
        // Кредит от 1 декабря ещё не пришёл в выписке — считаем, что спишется сегодня.
        val loanPending = ForecastEngine.run(today, 100_000, plan, setOf(ForecastEngine.key("rent", d("2026-11-28"))))
        assertEquals(100_000 - 25_000, loanPending.days.first().balanceCents)
        assertTrue(loanPending.days.first().events.single().overdue)
        // Опоздавшая зарплата не пропадает из прогноза: ждём её на следующий банковский день.
        val lateSalary = ForecastEngine.run(d("2026-11-27"), 10_000, listOf(salary))
        assertEquals(10_000, lateSalary.days[0].balanceCents)
        assertEquals(d("2026-11-30"), lateSalary.days.first { it.balanceCents == 370_000L }.date) // 28–29.11 — выходные
        // Через неделю молчания считаем, что операция отменена.
        assertEquals(10_000, ForecastEngine.run(d("2026-12-03"), 10_000, listOf(salary)).days[0].balanceCents)
    }

    @Test fun moneyForRegularChargesIsReserved() {
        // 10 декабря, на счёте 2 000 €. До зарплаты 28.12: аренда 28-го уходит уже после поступления, кредит — 1 января.
        val power = Planned("power", "Электричество", -7_000, Schedule(Period.MONTHLY, d("2026-12-15")), Category.HOUSING)
        val school = Planned("school", "Кружки", -22_000, Schedule(Period.MONTHLY, d("2026-12-18")), Category.CHILD)
        val f = ForecastEngine.run(d("2026-12-10"), 200_000, plan + power + school, paid, bufferCents = 15_000)
        assertEquals(29_000, f.reservedUntilIncomeCents)
        // Kindergeld приходит 21-го, после обоих списаний, поэтому в свободные деньги не засчитывается.
        assertEquals(200_000 - 29_000 - 15_000, f.freeNowCents)
        // А к зарплате свободного будет больше — на само пособие: остаток + поступления − платежи − подушка.
        assertTrue(f.incomeUntilIncomeCents > 0)
        assertEquals(200_000 + f.incomeUntilIncomeCents - 29_000 - 15_000, f.leftUntilIncomeCents)
        assertEquals(f.untilIncome.last().balanceCents - 15_000, f.leftUntilIncomeCents)
        assertTrue(f.allowanceUntilIncomeCents <= f.leftUntilIncomeCents)
        // Потратив всё свободное сегодня, семья всё равно оплатит оба списания и сохранит подушку.
        val after = ForecastEngine.run(d("2026-12-10"), 200_000 - f.freeNowCents, plan + power + school, paid, bufferCents = 15_000)
        assertEquals(15_000, after.days.takeWhile { it.date < d("2026-12-21") }.minOf { it.balanceCents })
        assertEquals(0, after.freeNowCents)
        // Денег меньше, чем нужно на списания: свободных нет, прогноз показывает нехватку.
        val tight = ForecastEngine.run(d("2026-12-10"), 30_000, plan + power + school, paid, bufferCents = 15_000)
        assertEquals(0, tight.freeNowCents)
        assertEquals(14_000, tight.shortfallCents)
    }

    @Test fun installmentsEndByThemselves() {
        // Долг по кредитной карте: ещё три платежа по 275 € в конце месяца, начиная с декабря.
        val card = Planned("card", "Кредитная карта", -27_500, Schedule(Period.MONTHLY, d("2026-11-30")), Category.LOANS)
            .endingAfter(3, from = d("2026-12-02"))
        assertEquals(d("2027-02-28"), card.endDate)
        assertEquals(listOf(d("2026-12-30"), d("2027-01-30"), d("2027-02-28")), card.occurrences(d("2026-12-02"), d("2027-12-31")))
        assertEquals(3, card.remaining(d("2026-12-02")))
        assertEquals(1, card.remaining(d("2027-02-01")))
        assertEquals(0, card.remaining(d("2027-03-01")))
        assertNull(rent.remaining(d("2026-12-02")))
        // В прогнозе платёж пропадает после третьего списания.
        val f = ForecastEngine.run(d("2026-12-02"), 500_000, listOf(card), setOf(ForecastEngine.key("card", d("2026-11-30"))), horizonDays = 150)
        assertEquals(500_000 - 3 * 27_500, f.days.last().balanceCents)
    }

    @Test fun startDateDelaysBenefit() {
        val benefit = Planned("alg", "Пособие", 48_000, Schedule(Period.MONTHLY, d("2026-12-30")), Category.INCOME, startDate = d("2027-03-01"))
        assertEquals(listOf(d("2027-03-30"), d("2027-04-30")), benefit.occurrences(d("2026-12-01"), d("2027-05-01")))
        assertTrue(benefit.copy(active = false).occurrences(d("2026-12-01"), d("2027-05-01")).isEmpty())
    }
}
