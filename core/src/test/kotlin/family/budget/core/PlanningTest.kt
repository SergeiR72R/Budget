package family.budget.core

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlanningTest {
    private fun d(s: String) = LocalDate.parse(s)
    private var seq = 0
    private fun tx(date: String, amount: Long, payee: String, type: TxType = TxType.CARD, source: TxSource = TxSource.CSV) =
        Transaction("t${seq++}", d(date), amount, payee, type = type, source = source)

    private val history = buildList {
        // Аренда переводом, дата плавает.
        listOf("06-29", "07-27", "08-25", "09-28", "10-30", "11-27").forEach { add(tx("2026-$it", -90_000, "Max Vermieter", TxType.TRANSFER)) }
        // Две подписки у одного получателя.
        listOf("07-13", "08-13", "09-14", "10-13", "11-13").forEach { add(tx("2026-$it", -799, "GOOGLE.YOUTUBE")) }
        listOf("07-22", "08-24", "09-22", "10-22", "11-23").forEach { add(tx("2026-$it", -1099, "GOOGLE.GOOGLE ONE")) }
        // Счёт за связь: сумма плавает.
        listOf("08-04" to -6500L, "09-03" to -3900L, "10-05" to -5100L, "11-04" to -5600L).forEach { (date, a) -> add(tx("2026-$date", a, "Telekom Deutschland GmbH", TxType.DIRECT_DEBIT)) }
        // Квартальная страховка.
        listOf("05-14", "08-14", "11-13").forEach { add(tx("2026-$it", -30_000, "DEVK Allgemeine Versicherungs-AG", TxType.DIRECT_DEBIT)) }
        // Отменённая подписка.
        listOf("06-09", "07-09", "08-10", "09-09").forEach { add(tx("2026-$it", -4200, "COURSERA.ORG")) }
        // Зарплата.
        listOf("06-25", "07-24", "08-25", "09-25", "10-26", "11-25").forEachIndexed { i, date -> add(tx("2026-$date", 360_000L + i * 700, "Muster GmbH", TxType.SALARY)) }
        // Шум: продукты и парковка — часто и нерегулярно.
        for (m in 6..11) for (day in listOf(2, 5, 6, 9, 13, 14, 19, 21, 26, 27)) {
            add(tx("2026-%02d-%02d".format(m, day), -(1500L + (m * 31 + day * 17) * 7919L % 9000), "ALDI SE U. CO. KG"))
            if (day % 2 == 0) add(tx("2026-%02d-%02d".format(m, day), -600, "PARKHAUS GMBH"))
        }
    }

    @Test fun detectsRecurringAndIgnoresNoise() {
        val found = RecurringDetector.detect(history, asOf = d("2026-12-02")).associateBy { it.planned.name }
        assertEquals(setOf("Max Vermieter", "GOOGLE.YOUTUBE", "GOOGLE.GOOGLE ONE", "Telekom Deutschland GmbH", "DEVK Allgemeine Versicherungs-AG", "COURSERA.ORG", "Muster GmbH"), found.keys)

        val rent = found.getValue("Max Vermieter").planned
        assertEquals(-90_000, rent.amountCents)
        assertEquals(Period.MONTHLY, rent.schedule.period)
        assertEquals(Category.OTHER, rent.category) // по одному имени жильё не узнать — уточнит назначение платежа или пользователь

        assertEquals(Category.SUBSCRIPTIONS, found.getValue("GOOGLE.YOUTUBE").planned.category)
        val telekom = found.getValue("Telekom Deutschland GmbH").planned
        assertTrue(telekom.variableAmount)
        assertEquals(Category.TELECOM, telekom.category)

        val insurance = found.getValue("DEVK Allgemeine Versicherungs-AG").planned
        assertEquals(Period.QUARTERLY, insurance.schedule.period)
        assertEquals(d("2027-02-13"), insurance.schedule.next(d("2026-12-02")))

        assertTrue(found.getValue("COURSERA.ORG").ended)
        assertFalse(found.getValue("COURSERA.ORG").planned.active)

        val salary = found.getValue("Muster GmbH").planned
        assertTrue(salary.isIncome)
        assertEquals(d("2026-12-28"), salary.occurrences(d("2026-12-02"), d("2026-12-31")).single()) // 25–27.12 банк не работает
    }

    private val youtube = Planned("yt", "YouTube", -799, Schedule(Period.MONTHLY, d("2026-11-13")), Category.SUBSCRIPTIONS, matchPayee = "GOOGLE.YOUTUBE")
    private val telekom = Planned("tk", "Telekom", -5000, Schedule(Period.MONTHLY, d("2026-11-04")), Category.TELECOM, matchPayee = "Telekom Deutschland GmbH", variableAmount = true)

    @Test fun matchesSmsToPlan() {
        val plan = listOf(youtube, telekom)
        // SMS: название обрезано, дата на пару дней позже.
        val m = assertNotNull(Matcher.matchPlanned(tx("2026-12-15", -799, "GOOGLE.YO", source = TxSource.SMS), plan))
        assertEquals("yt@2026-12-13", m.key)
        // Уже отмеченное повторение второй раз не занимается.
        assertNull(Matcher.matchPlanned(tx("2026-12-15", -799, "GOOGLE.YO"), plan, settled = setOf(m.key)))
        // Другая сумма у того же получателя — не эта подписка.
        assertNull(Matcher.matchPlanned(tx("2026-12-15", -1099, "GOOGLE.YO"), plan))
        // Плавающий счёт: 65 € вместо ожидаемых 50 € всё равно тот же платёж.
        assertEquals("tk@2026-12-04", Matcher.matchPlanned(tx("2026-12-03", -6500, "Telekom D"), plan)?.key)
        // Слишком далеко по дате.
        assertNull(Matcher.matchPlanned(tx("2026-12-24", -799, "GOOGLE.YO"), plan))
    }

    @Test fun mergesSmsWithStatementLine() {
        val sms = tx("2026-11-25", -650, "PAYONE Gm", TxType.UNKNOWN, TxSource.SMS).copy(balanceAfterCents = 45_000)
        val other = tx("2026-11-25", -1250, "DM DROGER", TxType.UNKNOWN, TxSource.SMS)
        val line = tx("2026-11-27", -650, "MARKT APOTHEKE").copy(purpose = "2026-11-24T16:02", category = Category.DRUGSTORE, confidence = 0.92)
        val dup = assertNotNull(Matcher.findDuplicate(line, listOf(other, sms)))
        assertEquals(sms.id, dup.id)
        val merged = Matcher.merge(dup, line)
        assertEquals(sms.id, merged.id)
        assertEquals("MARKT APOTHEKE", merged.payee)
        assertEquals(45_000, merged.balanceAfterCents)
        assertEquals(Category.DRUGSTORE, merged.category)
        // Две одинаковые суммы без совпадения названий — не угадываем.
        val twin = sms.copy(id = "twin", payee = "SUMUP")
        assertNull(Matcher.findDuplicate(line, listOf(sms, twin)))
        // Правка пользователя переживает склейку.
        val edited = sms.copy(category = Category.CHILD, categorySource = CategorySource.USER, confidence = 1.0)
        assertEquals(Category.CHILD, Matcher.merge(edited, line).category)
    }

    @Test fun budgetPeriodAndLimits() {
        val payday = Schedule(Period.MONTHLY, d("2026-11-25"), DayShift.NEXT_BUSINESS_DAY)
        val period = BudgetPeriod.around(d("2026-12-10"), payday)
        assertEquals(BudgetPeriod(d("2026-11-25"), d("2026-12-25")), period)
        assertEquals(30, period.totalDays)
        assertEquals(d("2026-12-25"), BudgetPeriod.around(d("2026-12-25"), payday).start)

        val txs = listOf(
            tx("2026-11-27", -90_000, "Vermieter").copy(category = Category.HOUSING, plannedId = "rent"),
            tx("2026-11-28", -30_000, "ALDI").copy(category = Category.GROCERIES),
            tx("2026-12-05", -34_000, "REWE").copy(category = Category.GROCERIES),
            tx("2026-12-06", -9_000, "AMAZON").copy(category = Category.ONLINE),
            tx("2026-12-08", 4_000, "AMAZON", TxType.REFUND).copy(category = Category.ONLINE),
            tx("2026-12-09", -2_000, "Неизвестно"),
            tx("2026-12-01", 25_900, "Familienkasse").copy(category = Category.INCOME),
            tx("2026-11-20", -99_999, "ALDI").copy(category = Category.GROCERIES), // прошлый период
        )
        val limits = mapOf(Category.HOUSING to 100_000L, Category.GROCERIES to 80_000L, Category.ONLINE to 25_000L, Category.LEISURE to 10_000L)
        val p = Budget.progress(limits, txs, period, today = d("2026-12-09")).associateBy { it.category }

        assertEquals(64_000, p.getValue(Category.GROCERIES).spentCents)
        assertEquals(16_000, p.getValue(Category.GROCERIES).remainingCents)
        assertEquals(LimitStatus.WARNING, p.getValue(Category.GROCERIES).status) // 80 % лимита за половину периода
        assertEquals(16, p.getValue(Category.GROCERIES).daysLeft)
        assertEquals(1_000, p.getValue(Category.GROCERIES).perDayLeftCents)

        assertEquals(5_000, p.getValue(Category.ONLINE).spentCents) // возврат уменьшил расход
        assertEquals(LimitStatus.OK, p.getValue(Category.ONLINE).status)

        val housing = p.getValue(Category.HOUSING)
        assertEquals(90_000, housing.projectedCents) // регулярный платёж не экстраполируется
        assertEquals(LimitStatus.OK, housing.status) // 90 % лимита, но это плановая аренда — не предупреждаем

        assertEquals(2_000, p.getValue(Category.OTHER).spentCents) // без категории -> «Прочее»
        assertEquals(LimitStatus.OVER, p.getValue(Category.OTHER).status)
        assertEquals(0, p.getValue(Category.LEISURE).spentCents)
        assertFalse(Category.INCOME in p)
    }
}

class AlertsTest {
    private val today = LocalDate.of(2026, 12, 3)
    private fun d(s: String) = LocalDate.parse(s)
    private val salary = Planned("salary", "Зарплата", 300_000, Schedule(Period.MONTHLY, d("2026-12-23")), Category.INCOME)
    private val rent = Planned("rent", "Аренда", -90_000, Schedule(Period.MONTHLY, d("2026-12-04")), Category.HOUSING)
    private val gym = Planned("gym", "Спортзал", -2_500, Schedule(Period.MONTHLY, d("2026-12-04")), Category.LEISURE)
    private fun forecast(balance: Long) = ForecastEngine.run(today, balance, listOf(salary, rent, gym))
    private fun spent(cents: Long) = Transaction("t", today, -cents, "REWE SAGT", source = TxSource.SMS)

    @Test fun statusAfterPurchaseIsQuiet() {
        val alerts = Alerts.afterOperations(forecast(200_000), forecast(197_000), listOf(spent(3_000)))
        assertEquals(1, alerts.size)
        assertEquals(Alerts.STATUS_ID, alerts[0].id)
        assertTrue(alerts[0].title.startsWith("Можно тратить"))
        assertTrue("REWE SAGT" in alerts[0].text)
        assertTrue(!alerts[0].urgent)
    }

    @Test fun purchaseThatEatsTheRentMoneyIsLoud() {
        val alerts = Alerts.afterOperations(forecast(120_000), forecast(100_000), listOf(spent(20_000)))
        assertEquals(listOf(Alerts.STATUS_ID, Alerts.SHORTFALL_ID), alerts.map { it.id })
        assertTrue(alerts[1].urgent)
        // Нехватка была и раньше — повторно не шумим.
        assertEquals(1, Alerts.afterOperations(forecast(100_000), forecast(99_000), listOf(spent(1_000))).size)
    }

    @Test fun bigChargesAreAnnouncedOnce() {
        val first = Alerts.daily(forecast(200_000))
        // Мелкое списание в тот же день не упоминается.
        assertEquals(listOf("rent@2026-12-04"), first.map { it.id })
        assertTrue(first[0].title.startsWith("Завтра спишется"))
        assertTrue(Alerts.daily(forecast(200_000), announced = setOf("rent@2026-12-04")).isEmpty())
    }
}

class LimitsTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val today = d("2026-12-03")
    private val salary = Planned("salary", "Зарплата", 200_000, Schedule(Period.MONTHLY, d("2026-11-25")), Category.INCOME)
    private val rent = Planned("rent", "Аренда", -90_000, Schedule(Period.MONTHLY, d("2026-11-28")), Category.HOUSING)
    private val card = Planned("card", "Рассрочка", -27_500, Schedule(Period.MONTHLY, d("2026-11-30")), Category.LOANS)
    private val period = Budget.period(listOf(salary, rent, card), today)
    private fun spend(id: String, date: String, cents: Long, category: Category, plannedId: String? = null) =
        Transaction(id, d(date), -cents, "X", category = category, confidence = 1.0, source = TxSource.CSV, plannedId = plannedId)

    @Test fun periodRunsFromSalaryToSalary() {
        assertEquals(BudgetPeriod(d("2026-11-25"), d("2026-12-25")), period)
        assertEquals(mapOf(Category.HOUSING to 90_000L, Category.LOANS to 27_500L), Budget.plannedByCategory(listOf(salary, rent, card), period))
    }

    @Test fun suggestedLimitsFitIntoIncome() {
        val history = listOf(
            spend("a", "2026-09-10", 70_000, Category.GROCERIES), spend("b", "2026-10-10", 80_000, Category.GROCERIES),
            spend("c", "2026-11-10", 75_000, Category.GROCERIES), spend("d", "2026-10-15", 60_000, Category.ONLINE),
            // Уже привязанные к регулярным платежам операции в «гибкую» часть не попадают.
            spend("e", "2026-10-28", 90_000, Category.HOUSING, plannedId = "rent"),
        )
        val limits = Budget.suggestLimits(listOf(salary, rent, card), history, period)
        // Обязательное остаётся как есть: аренда и рассрочка.
        assertEquals(90_000, limits[Category.HOUSING])
        assertEquals(27_500, limits[Category.LOANS])
        // Средние траты (750 € и 200 €) не помещаются в остаток дохода 825 € и урезаются пропорционально.
        assertEquals(65_000, limits[Category.GROCERIES])
        assertEquals(17_000, limits[Category.ONLINE])
        assertTrue(limits.values.sum() <= 200_000)

        // При достаточном доходе лимиты равны средним тратам, округлённым вверх до 10 €.
        val rich = Budget.suggestLimits(listOf(salary.copy(amountCents = 500_000), rent, card), history, period)
        assertEquals(75_000, rich[Category.GROCERIES])
        assertEquals(20_000, rich[Category.ONLINE])
    }

    @Test fun limitAlertsFireOnceOnCrossing() {
        val limits = mapOf(Category.GROCERIES to 50_000L)
        fun progress(vararg spent: Long) = Budget.progress(limits, spent.mapIndexed { i, c -> spend("t$i", "2026-11-26", c, Category.GROCERIES) }, period, d("2026-11-27"))
        assertTrue(Alerts.limits(progress(10_000), progress(10_000, 5_000), period).isEmpty())
        val warn = Alerts.limits(progress(30_000), progress(30_000, 12_000), period)
        assertEquals("Продукты: израсходовано 84 % лимита", warn.single().title)
        // Порог уже пройден — повторно не предупреждаем, пока лимит не превышен.
        assertTrue(Alerts.limits(progress(42_000), progress(42_000, 3_000), period).isEmpty())
        val over = Alerts.limits(progress(45_000), progress(45_000, 9_000), period)
        assertEquals("Продукты: лимит превышен", over.single().title)
        // Категории без лимита не шумят.
        assertTrue(Alerts.limits(emptyList(), Budget.progress(emptyMap(), listOf(spend("z", "2026-11-26", 99_000, Category.ONLINE)), period, today), period).isEmpty())
    }
}

class FixedLimitsTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val period = BudgetPeriod(d("2026-11-25"), d("2026-12-25"))
    private fun spend(id: String, date: String, cents: Long, category: Category, plannedId: String? = null) =
        Transaction(id, d(date), -cents, "X", category = category, confidence = 1.0, source = TxSource.CSV, plannedId = plannedId)

    @Test fun rentPaidOnDayOneIsNotAWarning() {
        val limits = mapOf(Category.HOUSING to 103_000L)
        val fixed = mapOf(Category.HOUSING to 96_900L)
        val rent = spend("r", "2026-11-27", 90_000, Category.HOUSING, plannedId = "rent")
        // 87 % лимита — но это аренда, которая и должна была списаться.
        val calm = Budget.progress(limits, listOf(rent), period, d("2026-12-03"), fixed).single()
        assertEquals(LimitStatus.OK, calm.status)
        assertEquals(6_100, calm.flexibleLimitCents)
        // Нерегулярные траты съели свободную часть лимита — вот это уже повод предупредить.
        val tight = Budget.progress(limits, listOf(rent, spend("x", "2026-11-28", 5_500, Category.HOUSING)), period, d("2026-12-03"), fixed).single()
        assertEquals(LimitStatus.WARNING, tight.status)
        val over = Budget.progress(limits, listOf(rent, spend("x", "2026-11-28", 14_000, Category.HOUSING)), period, d("2026-12-03"), fixed).single()
        assertEquals(LimitStatus.OVER, over.status)
    }
}

class FitLimitsTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val period = BudgetPeriod(d("2026-11-25"), d("2026-12-25"))
    private val today = d("2026-12-03")
    private fun spend(id: String, cents: Long, category: Category, plannedId: String? = null) =
        Transaction(id, d("2026-12-01"), -cents, id, category = category, confidence = 1.0, plannedId = plannedId)

    private val limits = mapOf(Category.HOUSING to 100_000L, Category.GROCERIES to 60_000L, Category.LEISURE to 20_000L, Category.ONLINE to 10_000L)
    private val txs = listOf(
        spend("rent", 90_000, Category.HOUSING, plannedId = "rent"),
        spend("food", 20_000, Category.GROCERIES),
        spend("cafe", 5_000, Category.LEISURE),
        spend("shop", 14_000, Category.ONLINE),
    )
    private val progress = Budget.progress(limits, txs, period, today, fixed = mapOf(Category.HOUSING to 90_000L))

    @Test fun limitsStayWhenThereIsEnoughMoney() {
        // Осталось по лимитам: жильё 100, продукты 400, досуг 150 — всего 650 €.
        assertEquals(progress, Budget.fit(progress, 65_000))
        assertEquals(progress, Budget.fit(progress, 300_000))
    }

    @Test fun remainingPartsShrinkInTheSameProportion() {
        // Свободно только 325 € — ровно половина от того, что собирались потратить.
        val fitted = Budget.fit(progress, 32_500).associateBy { it.category }
        assertEquals(40_000, fitted.getValue(Category.GROCERIES).limitCents)
        assertEquals(20_000, fitted.getValue(Category.GROCERIES).remainingCents)
        assertEquals(12_500, fitted.getValue(Category.LEISURE).limitCents)
        // Регулярная часть не трогается: аренда остаётся в лимите целиком.
        assertEquals(95_000, fitted.getValue(Category.HOUSING).limitCents)
        // Перерасход остаётся перерасходом — лимит не подтягивается к потраченному.
        assertEquals(10_000, fitted.getValue(Category.ONLINE).limitCents)
        assertEquals(LimitStatus.OVER, fitted.getValue(Category.ONLINE).status)
        // Сумма «осталось» не превышает свободных денег, а заданные лимиты помнятся.
        assertEquals(32_500, fitted.values.sumOf { it.remainingCents.coerceAtLeast(0) })
        assertEquals(60_000, fitted.getValue(Category.GROCERIES).plannedLimitCents)
        assertTrue(fitted.getValue(Category.GROCERIES).reduced)
        assertTrue(!fitted.getValue(Category.ONLINE).reduced)
    }

    @Test fun nothingIsLeftWhenThereIsNoFreeMoney() {
        val fitted = Budget.fit(progress, -5_000).associateBy { it.category }
        assertEquals(20_000, fitted.getValue(Category.GROCERIES).limitCents)
        assertEquals(0, fitted.getValue(Category.GROCERIES).remainingCents)
        assertEquals(90_000, fitted.getValue(Category.HOUSING).limitCents)
    }

    @Test fun earlyBigPurchaseIsNotAnAlarm() {
        // Одна заправка на 40 € из 280 €: по темпу вышло бы больше лимита, но потрачено ещё мало.
        val car = Budget.progress(mapOf(Category.CAR to 28_000L), listOf(spend("fuel", 10_000, Category.CAR)), period, today).single()
        assertTrue(car.projectedCents > car.limitCents)
        assertEquals(LimitStatus.OK, car.status)
        val half = Budget.progress(mapOf(Category.CAR to 28_000L), listOf(spend("fuel", 15_000, Category.CAR)), period, today).single()
        assertEquals(LimitStatus.WARNING, half.status)
    }
}

class OneTimePaymentTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val today = d("2026-12-03")
    private val salary = Planned("salary", "Зарплата", 300_000, Schedule(Period.MONTHLY, d("2026-11-25")), Category.INCOME, matchPayee = "Muster GmbH")
    private val rent = Planned("rent", "Аренда", -100_000, Schedule(Period.MONTHLY, d("2026-11-28")), Category.HOUSING, matchPayee = "Max Vermieter")
    private fun once(id: String, cents: Long, date: String, category: Category = Category.TRAVEL) =
        Planned(id, "Жильё в отпуске", cents, Schedule(Period.ONCE, d(date)), category)

    @Test fun happensExactlyOnce() {
        val trip = once("trip", -60_000, "2026-12-20")
        assertEquals(listOf(d("2026-12-20")), trip.occurrences(d("2026-01-01"), d("2028-01-01")))
        assertEquals(emptyList(), trip.occurrences(d("2026-12-21"), d("2028-01-01")))
        assertTrue(trip.isOneTime)
        // Поступление сдвигается на банковский день, как и регулярные.
        val refund = Planned("refund", "Возврат налога", 50_000, Schedule(Period.ONCE, d("2026-12-26"), DayShift.NEXT_BUSINESS_DAY), Category.INCOME)
        assertEquals(listOf(d("2026-12-28")), refund.occurrences(today, d("2027-03-01")))
    }

    @Test fun moneyForItIsReservedBeforePayday() {
        val base = ForecastEngine.run(today, 200_000, listOf(salary, rent))
        val trip = ForecastEngine.run(today, 200_000, listOf(salary, rent, once("trip", -60_000, "2026-12-20")))
        assertEquals(base.reservedUntilIncomeCents + 60_000, trip.reservedUntilIncomeCents)
        assertEquals(base.freeNowCents - 60_000, trip.freeNowCents)
        assertTrue(trip.dailyAllowanceCents < base.dailyAllowanceCents)
        assertTrue(trip.days.first { it.date == d("2026-12-20") }.events.any { it.planned.id == "trip" })
    }

    @Test fun farAwayPaymentLowersTheDailyAllowanceAlready() {
        // Дорогой отпуск через два месяца: без него дневной лимит считался бы только по ближайшим пяти неделям.
        val base = ForecastEngine.run(today, 200_000, listOf(salary, rent))
        val trip = ForecastEngine.run(today, 200_000, listOf(salary, rent, once("trip", -450_000, "2027-02-10")))
        assertTrue(trip.dailyAllowanceCents < base.dailyAllowanceCents)
        // Если копить не с чего, приложение говорит об этом сразу, а не в феврале.
        val impossible = ForecastEngine.run(today, 200_000, listOf(salary, rent, once("trip", -900_000, "2027-02-10")))
        assertEquals(0, impossible.dailyAllowanceCents)
        assertTrue(impossible.shortfallCents > 0)
    }

    @Test fun bigOneTimeIncomeDoesNotBecomeThePayday() {
        val bonus = Planned("bonus", "Премия", 900_000, Schedule(Period.ONCE, d("2026-12-15")), Category.INCOME)
        assertEquals("salary", Budget.mainIncome(listOf(salary, bonus))?.id)
        assertEquals(BudgetPeriod(d("2026-11-25"), d("2026-12-25")), Budget.period(listOf(salary, bonus), today))
        assertEquals(d("2026-12-28"), ForecastEngine.run(today, 200_000, listOf(salary, bonus, rent)).nextMainIncome)
    }

    @Test fun bankOperationWithTheSameAmountSettlesIt() {
        val trip = once("trip", -60_000, "2026-12-20")
        val paid = Transaction("t1", d("2026-12-19"), -60_000, "FEWO VERMIETUNG NORDSEE", source = TxSource.SMS)
        val match = Matcher.matchPlanned(paid, listOf(rent, trip))
        assertEquals("trip", match?.planned?.id)
        // Другая сумма или далёкая дата — не он.
        assertEquals(null, Matcher.matchPlanned(paid.copy(amountCents = -45_000), listOf(rent, trip)))
        assertEquals(null, Matcher.matchPlanned(paid.copy(date = d("2026-12-05")), listOf(rent, trip)))
        // Регулярный платёж с тем же получателем важнее совпадения по сумме.
        val sameAmount = once("gift", -100_000, "2026-11-28", Category.OTHER)
        val rentPaid = Transaction("t2", d("2026-11-28"), -100_000, "Max Vermieter", source = TxSource.CSV)
        assertEquals("rent", Matcher.matchPlanned(rentPaid, listOf(sameAmount, rent))?.planned?.id)
        // После оплаты платёж исчезает из прогноза и больше не резервируется.
        val linked = Ledger.add(emptyList(), listOf(paid), listOf(salary, rent, trip)).transactions
        assertEquals("trip@2026-12-20", linked.single().settledKey)
        val after = ForecastEngine.run(d("2026-12-19"), 140_000, listOf(salary, rent, trip), settled = Ledger.settledKeys(linked))
        assertTrue(after.days.none { day -> day.events.any { it.planned.id == "trip" } })
    }
}

class ManualLinkTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val salary = Planned("salary", "Зарплата", 300_000, Schedule(Period.MONTHLY, d("2026-11-25"), DayShift.NEXT_BUSINESS_DAY), Category.INCOME, matchPayee = "Muster GmbH")
    private val rent = Planned("rent", "Аренда", -100_000, Schedule(Period.MONTHLY, d("2026-11-28")), Category.HOUSING, matchPayee = "Max Vermieter")
    private val trip = Planned("trip", "Жильё в отпуске", -52_000, Schedule(Period.ONCE, d("2026-12-20")), Category.TRAVEL)

    @Test fun salaryMovedByHolidayIsNotExpectedTwice() {
        // 25 декабря — праздник, зарплата приходит 28-го. После её прихода прогноз не должен ждать её снова.
        val paid = Transaction("s1", d("2026-12-28"), 300_000, "Muster GmbH", type = TxType.SALARY, source = TxSource.CSV)
        val linked = Ledger.add(emptyList(), listOf(paid), listOf(salary, rent)).transactions
        assertEquals("salary", linked.single().plannedId)
        val forecast = ForecastEngine.run(d("2026-12-29"), 350_000, listOf(salary, rent), settled = Ledger.settledKeys(linked))
        assertTrue(forecast.days.take(10).none { day -> day.events.any { it.planned.id == "salary" } })
        assertEquals(d("2027-01-25"), forecast.nextMainIncome)
    }

    @Test fun twoPartialPaymentsCloseOnePlannedPayment() {
        val a = Transaction("a", d("2026-12-18"), -20_000, "FEWO NORD", source = TxSource.SMS)
        val b = Transaction("b", d("2026-12-19"), -30_000, "PAYONE GM", source = TxSource.SMS)
        val journal = Ledger.add(emptyList(), listOf(a, b), listOf(salary, rent, trip)).transactions
        // Ни одна из сумм не совпадает с планом — сами не привязались.
        assertTrue(journal.all { it.plannedId == null })
        val before = ForecastEngine.run(d("2026-12-19"), 200_000, listOf(salary, rent, trip), settled = Ledger.settledKeys(journal))
        assertTrue(before.days.any { day -> day.events.any { it.planned.id == "trip" } })

        val open = Matcher.openOccurrences(listOf(salary, rent, trip), income = false, around = d("2026-12-19"))
        assertEquals("trip" to d("2026-12-20"), open.first().let { it.planned.id to it.nominalDate })
        assertTrue(open.none { it.planned.isIncome })

        val linked = Ledger.attach(journal, setOf("a", "b"), trip, d("2026-12-20"))
        assertEquals(listOf("trip@2026-12-20", "trip@2026-12-20"), linked.map { it.settledKey })
        assertTrue(linked.all { it.category == Category.TRAVEL && it.categorySource == CategorySource.PLANNED })
        val after = ForecastEngine.run(d("2026-12-19"), 200_000, listOf(salary, rent, trip), settled = Ledger.settledKeys(linked))
        assertTrue(after.days.none { day -> day.events.any { it.planned.id == "trip" } })
        assertEquals(before.reservedUntilIncomeCents - 52_000, after.reservedUntilIncomeCents)

        // Привязка переживает правку плана и приход выписки с теми же операциями.
        assertEquals(linked, Ledger.relink(linked, listOf(salary, rent, trip.copy(amountCents = -55_000))))
        val csv = Transaction("csv-a", d("2026-12-19"), -20_000, "Ferienwohnung Nordsee GmbH", purpose = "Buchung 123", type = TxType.CARD, source = TxSource.CSV)
        val merged = Ledger.add(linked, listOf(csv), listOf(salary, rent, trip)).transactions.first { it.id == "a" }
        assertEquals("trip@2026-12-20", merged.settledKey)
        assertEquals(Category.TRAVEL, merged.category)
        assertEquals("Buchung 123", merged.purpose)

        // Отвязка возвращает платёж в прогноз.
        val detached = Ledger.detach(linked, setOf("a", "b"))
        assertTrue(detached.all { it.plannedId == null && it.settledKey == null })
        // …и план больше не забирает операцию сам, даже если сумма и получатель подходят.
        val exact = Ledger.attach(listOf(a.copy(amountCents = -52_000)), setOf("a"), trip, d("2026-12-20"))
        val free = Ledger.detach(exact, setOf("a"))
        assertEquals(null, Ledger.relink(free, listOf(salary, rent, trip)).single().plannedId)
        assertEquals("trip", Ledger.relink(listOf(a.copy(amountCents = -52_000)), listOf(salary, rent, trip)).single().plannedId)

        // Частичная оплата: 200 € внесено — в прогнозе остаётся 320 €, платёж не закрыт.
        val part = Ledger.attach(journal, setOf("a"), trip, d("2026-12-20"), partial = true)
        assertEquals(null, part.first { it.id == "a" }.settledKey)
        assertEquals("trip@2026-12-20", part.first { it.id == "a" }.linkKey)
        val state = Ledger.payment(part, trip, d("2026-12-20"))
        assertEquals(listOf(false, true, -20_000L, -32_000L), listOf(state.closed, state.partlyPaid, state.paidCents, state.restCents))
        val partly = ForecastEngine.run(d("2026-12-19"), 200_000, listOf(salary, rent, trip), settled = Ledger.settledKeys(part), partPaid = Ledger.partPaid(part))
        val rest = partly.days.flatMap { it.events }.single { it.planned.id == "trip" }
        assertEquals(-32_000L to -20_000L, rest.planned.amountCents to rest.paidCents)
        assertEquals(before.reservedUntilIncomeCents - 20_000, partly.reservedUntilIncomeCents)
        // Вторая операция закрывает платёж целиком, хотя вместе выходит на 20 € меньше плана.
        val closed = Ledger.attach(part, setOf("b"), trip, d("2026-12-20"))
        assertTrue(Ledger.payment(closed, trip, d("2026-12-20")).let { it.closed && it.restCents == 0L && it.paidCents == -50_000L })
        assertEquals(after.reservedUntilIncomeCents, ForecastEngine.run(d("2026-12-19"), 200_000, listOf(salary, rent, trip), settled = Ledger.settledKeys(closed), partPaid = Ledger.partPaid(closed)).reservedUntilIncomeCents)
        // Две части, которые в сумме покрывают план, закрывают платёж и без явной отметки.
        val both = Ledger.attach(part, setOf("b"), trip.copy(amountCents = -50_000), d("2026-12-20"), partial = true)
        assertTrue(Ledger.payment(both, trip.copy(amountCents = -50_000), d("2026-12-20")).closed)
        assertTrue(ForecastEngine.run(d("2026-12-19"), 200_000, listOf(trip.copy(amountCents = -50_000)), partPaid = Ledger.partPaid(both)).days.none { it.events.isNotEmpty() })

        // Разовый платёж предлагается и задолго до срока: частями его платят заранее.
        val early = Matcher.openOccurrences(listOf(salary, rent, trip), income = false, around = d("2026-08-01"))
        assertTrue(early.any { it.planned.id == "trip" })
    }
}

class HabitTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val today = d("2026-12-03")
    private fun buy(day: Int, cents: Long, category: Category = Category.GROCERIES, plannedId: String? = null) =
        Transaction("t$day-$cents", today.minusDays(day.toLong()), -cents, "REWE", category = category, source = TxSource.CSV, plannedId = plannedId)

    @Test fun usualSpendingIgnoresPlanTransfersAndRareBigPurchases() {
        // 60 дней по 30 € в день, одна покупка на 2 000 €, аренда по плану и перевод на свой счёт.
        val daily = (1..60).map { buy(it, 3_000) }
        val txs = daily + buy(10, 200_000, Category.TRAVEL) + buy(5, 90_000, Category.HOUSING, plannedId = "rent") + buy(7, 50_000, Category.TRANSFER) +
            Transaction("in", today.minusDays(3), 300_000, "Muster GmbH", category = Category.INCOME)
        val habit = assertNotNull(Budget.habit(txs, today))
        assertEquals(60, habit.days)
        // Крупная покупка в темп не входит вовсе: ровно 30 € в день, а не 63.
        assertEquals(15_000, habit.largeCents)
        assertEquals(3_000, habit.dailyCents)
        assertEquals(1 to 200_000L, habit.largeCount to habit.largeTotalCents)
        // Порог растёт вместе с обычным размером покупок: при закупках по 80 € крупная — от 400 €.
        assertEquals(40_000, Budget.largePurchaseCents(List(20) { 8_000L } + 39_000L))
        assertEquals(15_000, Budget.largePurchaseCents(emptyList()))
        // Мало истории — оценки нет.
        assertNull(Budget.habit(daily.take(13), today))
        assertNull(Budget.habit(emptyList(), today))
        // Старше 90 дней не считается.
        assertEquals(90, assertNotNull(Budget.habit((1..200).map { buy(it, 3_000) }, today)).days)
    }

    @Test fun rareBigPurchaseIsSpentButNotProjected() {
        // Период 25.11–24.12, сегодня 10-й день. Продукты: 9 дней по 20 € и разовая покупка на 600 €.
        val period = BudgetPeriod(d("2026-11-25"), d("2026-12-25"))
        val day = d("2026-12-04")
        val usual = (0..8L).map { Transaction("g$it", period.start.plusDays(it), -2_000, "REWE", category = Category.GROCERIES, confidence = 1.0) }
        val big = Transaction("big", d("2026-12-01"), -60_000, "METRO", category = Category.GROCERIES, confidence = 1.0)
        val limits = mapOf(Category.GROCERIES to 150_000L)
        val naive = Budget.progress(limits, usual + big, period, day).single()
        val smart = Budget.progress(limits, usual + big, period, day, largeCents = 15_000).single()
        // Потрачено одинаково — покупка состоялась и в лимит засчитана…
        assertEquals(78_000, smart.spentCents)
        assertEquals(naive.spentCents, smart.spentCents)
        // …но на остаток периода продлевается только обычный темп: 600 + 180 × 30 / 10, а не 780 × 3.
        assertEquals(78_000L * 30 / 10, naive.projectedCents)
        assertEquals(60_000 + 18_000L * 30 / 10, smart.projectedCents)

        // В предложенный лимит крупная покупка прошлого месяца тоже не попадает.
        val history = (1..30L).map { Transaction("h$it", period.start.minusDays(it), -2_000, "REWE", category = Category.GROCERIES, confidence = 1.0) } +
            Transaction("tv", period.start.minusDays(9), -90_000, "SATURN", category = Category.GROCERIES, confidence = 1.0)
        assertEquals(mapOf(Category.GROCERIES to 60_000L), Budget.suggestLimits(emptyList(), history, period, incomeCents = 0))
    }

    @Test fun salaryWithDifferentAmountIsStillRecognised() {
        val salary = Planned("salary", "Зарплата", 355_900, Schedule(Period.MONTHLY, d("2026-10-25"), DayShift.NEXT_BUSINESS_DAY), Category.INCOME, matchPayee = "Muster GmbH")
        val benefit = Planned("benefit", "Пособие", 50_000, Schedule(Period.MONTHLY, d("2026-10-30"), DayShift.NEXT_BUSINESS_DAY), Category.INCOME, matchPayee = "Bundesagentur fuer Arbeit")
        // Зарплата на 5 % меньше обычной (больничный) — та же зарплата, второй раз её прогноз не ждёт.
        val paid = Transaction("s", d("2026-10-26"), 338_600, "Muster GmbH", type = TxType.SALARY, source = TxSource.CSV)
        val linked = Ledger.add(emptyList(), listOf(paid), listOf(salary, benefit)).transactions.single()
        assertEquals("salary@2026-10-25", linked.settledKey)
        // Мелкая доплата от работодателя и Kindergeld от той же Bundesagentur — не зарплата и не пособие.
        val extra = Transaction("e", d("2026-10-27"), 25_600, "Muster GmbH", source = TxSource.CSV)
        val child = Transaction("k", d("2026-10-30"), 25_900, "Bundesagentur fuer Arbeit - Familienkasse", source = TxSource.CSV)
        assertTrue(Ledger.add(emptyList(), listOf(extra, child), listOf(salary, benefit)).transactions.all { it.plannedId == null })
    }
}

class AfterIncomeTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val salary = Planned("salary", "Зарплата", 360_000, Schedule(Period.MONTHLY, d("2026-11-25"), DayShift.NEXT_BUSINESS_DAY), Category.INCOME, matchPayee = "Muster GmbH")
    private val rent = Planned("rent", "Аренда", -90_000, Schedule(Period.MONTHLY, d("2026-11-27")), Category.HOUSING, matchPayee = "Max Vermieter")

    @Test fun rentPaidByHandAlwaysStandsOnPayday() {
        // Декабрь 2026: 25–26 праздники, 27-е — воскресенье. Зарплату прогноз ждёт 28-го, аренда по плану 27-го.
        val today = d("2026-12-03")
        val november = setOf("rent@2026-11-27")
        val naive = ForecastEngine.run(today, 100_000, listOf(salary, rent), settled = november, bufferCents = 15_000)
        assertEquals(d("2026-12-27"), naive.days.first { day -> day.events.any { it.planned.id == "rent" } }.date)
        assertEquals(d("2026-12-27"), naive.firstBelowBuffer?.date)

        val mine = rent.copy(afterIncome = true)
        val smart = ForecastEngine.run(today, 100_000, listOf(salary, mine), settled = november, bufferCents = 15_000)
        fun rentDays(f: Forecast) = f.days.filter { day -> day.events.any { it.planned.id == "rent" } }
        // Каждый месяц аренда стоит в день зарплаты: 28 декабря (сдвиг из-за праздников), 25 января, 25 февраля.
        assertEquals(listOf(d("2026-12-28"), d("2027-01-25"), d("2027-02-25")), rentDays(smart).map { it.date })
        assertTrue(rentDays(smart).all { day -> day.events.map { it.planned.id }.toSet() == setOf("rent", "salary") })
        // В день зарплаты счёт вырастает на зарплату минус аренда.
        val payday = smart.days.indexOfFirst { it.date == d("2026-12-28") }
        assertEquals(360_000L - 90_000, smart.days[payday].balanceCents - smart.days[payday - 1].balanceCents)
        // Ложного провала перед зарплатой нет; до зарплаты аренда деньги не занимает, после — учтена.
        assertNull(smart.firstBelowBuffer)
        assertEquals(naive.reservedUntilIncomeCents - 90_000, smart.reservedUntilIncomeCents)
        assertEquals(naive.days.last().balanceCents, smart.days.last().balanceCents)

        // Зарплата уже пришла, аренда ещё не переведена — она ожидается сегодня и занимает деньги.
        val paid = ForecastEngine.run(d("2026-12-24"), 400_000, listOf(salary, mine), settled = november + "salary@2026-12-25")
        assertEquals(d("2026-12-24"), rentDays(paid).first().date)
        // Обязательный платёж не пропадает из прогноза через неделю: 10 января он всё ещё ожидается…
        val late = ForecastEngine.run(d("2027-01-10"), 400_000, listOf(salary, mine), settled = november + "salary@2026-12-25")
        assertEquals(d("2027-01-10"), rentDays(late).first().date)
        assertEquals(2, rentDays(late).count { it.date <= d("2027-01-25") })
        // …а обычное списание без отметки через неделю считается отменённым.
        val dropped = ForecastEngine.run(d("2027-01-10"), 400_000, listOf(salary, rent), settled = november + "salary@2026-12-25")
        assertEquals(d("2027-01-27"), rentDays(dropped).first().date)
        // Оплатили — ушла из прогноза до следующего месяца.
        val done = ForecastEngine.run(d("2027-01-10"), 400_000, listOf(salary, mine), settled = november + "salary@2026-12-25" + "rent@2026-12-27")
        assertEquals(d("2027-01-25"), rentDays(done).first().date)

        // Перевели на 4 % меньше обычного — это всё равно аренда.
        val less = Transaction("r", d("2026-10-30"), -86_300, "Max Vermieter", type = TxType.TRANSFER, source = TxSource.CSV)
        assertEquals("rent@2026-10-27", Ledger.add(emptyList(), listOf(less), listOf(salary, mine)).transactions.single().settledKey)
        assertNull(Ledger.add(emptyList(), listOf(less), listOf(salary, rent)).transactions.single().settledKey)
    }

    @Test fun manualTransferAfterSalaryIsRecognisedFromHistory() {
        fun tx(id: String, date: String, cents: Long, payee: String, type: TxType, plannedId: String) =
            Transaction(id, d(date), cents, payee, type = type, source = TxSource.CSV, plannedId = plannedId, plannedDate = d(date))
        val salaries = listOf("2026-07-24", "2026-08-25", "2026-09-25", "2026-10-26").mapIndexed { i, date -> tx("s$i", date, 360_000, "Muster GmbH", TxType.SALARY, "salary") }
        fun rents(vararg dates: String, type: TxType = TxType.TRANSFER) = dates.mapIndexed { i, date -> tx("r$i", date, -90_000, "Max Vermieter", type, "rent") }
        // Перевод вручную: в день зарплаты или через несколько дней, даты гуляют.
        assertEquals(true, Ledger.paidAfterIncome(rent, salary, salaries + rents("2026-07-27", "2026-08-25", "2026-09-28", "2026-10-30")))
        // Постоянное поручение на 27-е (или следующий рабочий день) — банк исполнит его и без зарплаты.
        assertEquals(false, Ledger.paidAfterIncome(rent, salary, salaries + rents("2026-07-27", "2026-08-27", "2026-09-28", "2026-10-27")))
        // Списание по договору и платёж до зарплаты — не «после зарплаты».
        assertEquals(false, Ledger.paidAfterIncome(rent, salary, salaries + rents("2026-07-27", "2026-08-25", "2026-09-28", type = TxType.DIRECT_DEBIT)))
        assertEquals(false, Ledger.paidAfterIncome(rent, salary, salaries + rents("2026-07-20", "2026-08-25", "2026-09-28")))
        // Мало истории — не решаем.
        assertNull(Ledger.paidAfterIncome(rent, salary, salaries + rents("2026-07-27", "2026-08-25")))
        assertNull(Ledger.paidAfterIncome(salary, salary, salaries))
        // Зарплата в истории ещё не найдена — тоже рано.
        assertNull(Ledger.paidAfterIncome(rent, salary, rents("2026-07-27", "2026-08-25", "2026-09-28", "2026-10-30")))
    }
}
