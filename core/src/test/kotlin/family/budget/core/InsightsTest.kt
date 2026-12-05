package family.budget.core

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InsightsTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val salary = Planned("salary", "Зарплата", 360_000, Schedule(Period.MONTHLY, d("2026-11-25"), DayShift.NEXT_BUSINESS_DAY), Category.INCOME)
    private val plan = listOf(salary)
    private var seq = 0
    private fun buy(date: LocalDate, cents: Long, category: Category, payee: String = "REWE Markt 4711") =
        Transaction("t${seq++}", date, -cents, payee, type = TxType.CARD, category = category, categorySource = CategorySource.RULE_PAYEE, confidence = 1.0, source = TxSource.CSV)

    /**
     * Обычный период семьи: после зарплаты продукты по 30 € в день, с одиннадцатого дня — по 10 €;
     * онлайн-покупка на 20 € каждый пятый день. За 30 дней выходит около 620 €, из них 340 € — за первые десять.
     */
    private fun usualPeriod(start: LocalDate, days: Int, online: Long = 2_000): List<Transaction> = (0 until days).flatMap { i ->
        val date = start.plusDays(i.toLong())
        listOfNotNull(buy(date, if (i < 10) 3_000 else 1_000, Category.GROCERIES), if (i % 5 == 0) buy(date, online, Category.ONLINE, "AMAZON. AB1CD2EF3") else null)
    }

    private val starts = listOf("2026-06-25", "2026-07-25", "2026-08-25", "2026-09-25", "2026-10-25", "2026-11-25").map(::d)
    private val history = starts.zipWithNext().flatMap { (a, b) -> usualPeriod(a, (b.toEpochDay() - a.toEpochDay()).toInt()) } + buy(d("2026-06-20"), 500, Category.GROCERIES)
    private val today = d("2026-12-05") // прошло десять дней периода

    @Test fun usualStartOfPeriodIsNotAnOverspend() {
        val txs = history + usualPeriod(d("2026-11-25"), 10)
        val insight = assertNotNull(Insights.daily(plan, txs, today))
        assertEquals(10, insight.day)
        assertEquals(5, insight.periods)
        assertFalse(insight.closed)
        // К десятому дню обычно уходит 340 € из ~620 за период — больше половины. Это норма, а не перерасход.
        assertEquals(34_000, insight.total.spentCents)
        assertEquals(34_000, insight.total.typicalCents)
        assertEquals(PaceLevel.USUAL, insight.total.level)
        assertEquals("Траты идут как обычно", insight.headline)
        // Ожидаемый итог — «потрачено плюс обычный остаток», а не темп первых дней, умноженный на месяц (1 020 €).
        assertTrue(insight.total.projectedCents in 61_000..65_500, "${insight.total.projectedCents}")
        assertEquals(3_000, insight.yesterdayCents)

        // Тот же расчёт в лимитах: продукты 300 € за десять дней при лимите 550 € — не «траты идут быстрее лимита».
        val period = Budget.period(plan, today)
        val limits = mapOf(Category.GROCERIES to 55_000L)
        val linear = Budget.progress(limits, txs, period, today).single { it.category == Category.GROCERIES }
        val typical = Budget.progress(limits, txs, period, today, expectedRest = Insights.expectedRest(plan, txs, today)).single { it.category == Category.GROCERIES }
        assertEquals(LimitStatus.WARNING, linear.status)
        assertEquals(LimitStatus.OK, typical.status)
        assertTrue(typical.projectedCents in 50_000..51_500, "${typical.projectedCents}")
    }

    @Test fun categoryAboveEverythingSeenBeforeIsFlagged() {
        // Онлайн-покупки: два раза по 100 € за десять дней вместо обычных 40 €.
        val txs = history + usualPeriod(d("2026-11-25"), 10, online = 10_000)
        val forecast = ForecastEngine.run(today, 60_000, plan, bufferCents = 15_000)
        val insight = assertNotNull(Insights.daily(plan, txs, today, mapOf(Category.GROCERIES to 40_000L), forecast))
        val online = insight.categories.single { it.category == Category.ONLINE }
        assertEquals(20_000, online.pace.spentCents)
        assertEquals(4_000, online.pace.typicalCents)
        assertEquals(PaceLevel.ABOVE, online.pace.level)
        assertEquals(PaceLevel.USUAL, insight.categories.single { it.category == Category.GROCERIES }.pace.level)
        assertEquals(PaceLevel.ABOVE, insight.total.level)

        val texts = insight.findings.map { it.text }
        assertTrue(texts.any { it.startsWith("Онлайн-покупки: 200 € — на 160 € больше обычного") }, texts.toString())
        // Свободно 450 € на 23 дня, а обычно за это время уходит ещё около 290 € — хватает.
        assertTrue(texts.any { "свободных 450 € на это хватает" in it }, texts.toString())
        // Продукты уложатся в обычное, но не в лимит 400 €: об этом тоже сказано.
        assertTrue(texts.any { it.startsWith("Продукты: при обычных тратах к концу периода выйдет около") && "при лимите 400 €" in it }, texts.toString())
        assertEquals(Tone.WARN, insight.findings.first().tone)
        assertEquals("Траты на 47 % выше обычного", insight.headline)

        // Денег меньше, чем обычно уходит до зарплаты, — это главный вывод.
        val tight = ForecastEngine.run(today, 35_000, plan, bufferCents = 15_000)
        val worried = assertNotNull(Insights.daily(plan, txs, today, forecast = tight))
        assertTrue(worried.headline.startsWith("До зарплаты может не хватить"), worried.headline)
        assertTrue(worried.findings.any { it.tone == Tone.WARN && "не хватит около" in it.text })

        // Утреннее уведомление: заголовок — главный вывод, совет ИИ — после наблюдений.
        val alert = Alerts.morning(insight, "- Придержите онлайн-покупки.")
        assertEquals("Траты на 47 % выше обычного", alert.title)
        assertTrue(alert.text.endsWith("Совет ИИ:\n- Придержите онлайн-покупки."))
        assertEquals(3, Alerts.morning(insight).text.lines().size)
    }

    @Test fun largePurchaseIsCountedApart() {
        val txs = history + usualPeriod(d("2026-11-25"), 10) + buy(d("2026-11-30"), 90_000, Category.HOME_CLOTHES, "MEDIA MARKT")
        val insight = assertNotNull(Insights.daily(plan, txs, today))
        assertEquals(15_000, insight.largeCents)
        assertEquals(1, insight.largeCount)
        assertEquals(90_000, insight.largeTotalCents)
        assertEquals(34_000, insight.total.spentCents)
        assertEquals(PaceLevel.USUAL, insight.total.level)
        assertTrue(insight.findings.any { "Крупные покупки" in it.text && "1 на 900 €" in it.text })
    }

    @Test fun paydaySumsUpTheClosedPeriod() {
        // 25 ноября — день зарплаты: новый период пуст, разбор подводит итог прошлого (в нём онлайн-покупки вдвое выше).
        val txs = history.filter { it.date < d("2026-10-25") } + usualPeriod(d("2026-10-25"), 31, online = 9_000)
        val insight = assertNotNull(Insights.daily(plan, txs, d("2026-11-25")))
        assertTrue(insight.closed)
        assertEquals(4, insight.periods)
        assertEquals(31, insight.day)
        assertEquals(d("2026-10-25"), insight.period.start)
        assertTrue(insight.headline.startsWith("Период закрыт"), insight.headline)
        assertTrue(insight.findings.first().text.startsWith("За закончившийся период потрачено"))
        assertEquals(PaceLevel.ABOVE, insight.categories.single { it.category == Category.ONLINE }.pace.level)
    }

    @Test fun tooLittleHistoryGivesNoInsight() {
        assertNull(Insights.daily(plan, history.filter { it.date >= d("2026-09-25") }, today))
        assertNull(Insights.daily(emptyList(), history, today))
        assertNull(Insights.expectedRest(plan, emptyList(), today))
    }

    @Test fun trendAndRefunds() {
        // Кафе: в трёх ранних периодах по 100 €, в двух последних по 200 €. Возврат уменьшает расход категории.
        val cafe = starts.dropLast(1).mapIndexed { i, start -> buy(start.plusDays(12), if (i >= 3) 20_000 else 10_000, Category.LEISURE, "CAFE") }
        val refund = Transaction("r", d("2026-11-28"), 2_000, "AMAZON. AB1CD2EF3", type = TxType.REFUND, category = Category.ONLINE, source = TxSource.CSV)
        // Порог крупной покупки здесь 150 €, поэтому 200 € в кафе делаем двумя чеками.
        val txs = history + cafe.flatMap { listOf(it.copy(id = it.id + "a", amountCents = it.amountCents / 2), it.copy(id = it.id + "b", amountCents = it.amountCents / 2)) } + usualPeriod(d("2026-11-25"), 10) + refund
        val insight = assertNotNull(Insights.daily(plan, txs, today))
        val leisure = insight.categories.single { it.category == Category.LEISURE }
        assertEquals(100, leisure.trendPercent)
        assertTrue(insight.findings.any { it.text.startsWith("Кафе и досуг растёт") })
        assertEquals(2_000, insight.categories.single { it.category == Category.ONLINE }.pace.spentCents)
    }

    @Test fun promptsCarryCurrentNumbersAndNoNames() {
        val txs = history + usualPeriod(d("2026-11-25"), 10, online = 10_000)
        val forecast = ForecastEngine.run(today, 60_000, plan, bufferCents = 15_000)
        val insight = assertNotNull(Insights.daily(plan, txs, today, mapOf(Category.ONLINE to 15_000L), forecast))
        val daily = AiPrompts.daily(insight, forecast)
        assertTrue("прошло 10 дн., осталось 20" in daily, daily)
        assertTrue("Повседневные траты всего: 500; обычно к этому дню 340 (340–340)" in daily, daily)
        assertTrue("- Онлайн-покупки: 200 / 40 (40–40) / 140 / 150 / ровно" in daily, daily)
        assertTrue("Свободно до зарплаты 450 на 23 дн. — это 20 в день." in daily, daily)
        assertTrue("Выводы приложения:\n- С начала периода потрачено 500" in daily, daily)
        assertTrue("3–4 коротких совета на сегодня" in daily)
        // Ни названий магазинов, ни идентификаторов операций.
        assertTrue(listOf("REWE", "AMAZON", "4711").none { it in daily })

        val period = AiPrompts.period(insight, forecast, 360_000, 0)
        assertTrue("Доходы за период по плану: 3600." in period && "5–7 конкретных советов" in period)
        val question = AiPrompts.question(insight, forecast, "  На чём сэкономить 100 евро?  " + "я".repeat(600))
        assertTrue("Вопрос: На чём сэкономить 100 евро?" in question)
        assertTrue(question.count { it == 'я' } < 500)
        // Данные в запросе всегда свежие: на следующий день и после новой покупки запрос другой.
        val next = assertNotNull(Insights.daily(plan, txs + buy(today, 5_000, Category.LEISURE, "CAFE"), today.plusDays(1), forecast = forecast))
        assertTrue("прошло 11 дн." in AiPrompts.daily(next, forecast) && "- Кафе и досуг: 50 /" in AiPrompts.daily(next, forecast))
    }

    @Test fun moneyRound() {
        assertEquals("1 104 €", Money.round(110_408))
        assertEquals("0 €", Money.round(-49))
        assertEquals("−246 €", Money.round(-24_612))
        assertEquals(15, Insights.median(listOf(10, 30, 20, 0)))
    }
}
