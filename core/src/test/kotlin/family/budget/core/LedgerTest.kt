package family.budget.core

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LedgerTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val youtube = Planned("yt", "YouTube", -799, Schedule(Period.MONTHLY, d("2026-11-13")), Category.SUBSCRIPTIONS, matchPayee = "GOOGLE.YOUTUBE")
    private val rent = Planned("rent", "Аренда", -90_000, Schedule(Period.MONTHLY, d("2026-11-28")), Category.HOUSING, matchPayee = "Max Vermieter")
    private val plan = listOf(youtube, rent)

    private fun sms(id: String, date: String, amount: Long, payee: String, balance: Long? = null) =
        Transaction(id, d(date), amount, payee, source = TxSource.SMS, balanceAfterCents = balance)
    private fun csv(id: String, date: String, amount: Long, payee: String, type: TxType = TxType.CARD, purpose: String = "", pending: Boolean = false) =
        Transaction(id, d(date), amount, payee, purpose, type = type, source = TxSource.CSV, pending = pending)

    @Test fun smsThenStatement() {
        // Сначала приходят SMS.
        val afterSms = Ledger.add(emptyList(), listOf(
            sms("s1", "2026-12-14", -799, "GOOGLE.YO", balance = 120_000),
            sms("s2", "2026-12-15", -2_350, "REWE SAGT"),
            sms("s3", "2026-12-16", -650, "PAYONE Gm"),
        ), plan)
        assertEquals(3, afterSms.added)
        val yt = afterSms.transactions.first { it.id == "s1" }
        assertEquals("yt@2026-12-13", yt.settledKey)
        assertEquals(Category.SUBSCRIPTIONS, yt.category)
        assertEquals(CategorySource.PLANNED, yt.categorySource)
        assertEquals(Category.GROCERIES, afterSms.transactions.first { it.id == "s2" }.category)
        assertNull(afterSms.transactions.first { it.id == "s3" }.category)

        // Через неделю импортируется выписка: те же операции с полными названиями плюс новая.
        val statement = listOf(
            csv("c1", "2026-12-15", -799, "GOOGLE.YOUTUBE"),
            csv("c2", "2026-12-16", -2_350, "REWE Markt 4711"),
            csv("c3", "2026-12-17", -650, "MARKT APOTHEKE"),
            csv("c4", "2026-12-18", -90_000, "Max Vermieter", TxType.TRANSFER, purpose = "01.2027 Miete"),
        )
        val afterCsv = Ledger.add(afterSms.transactions, statement, plan)
        assertEquals(3, afterCsv.merged)
        assertEquals(1, afterCsv.added)
        assertEquals(4, afterCsv.transactions.size)
        val pharmacy = afterCsv.transactions.first { it.id == "s3" }
        assertEquals("MARKT APOTHEKE", pharmacy.payee)
        assertEquals(Category.DRUGSTORE, pharmacy.category)
        val merged = afterCsv.transactions.first { it.id == "s1" }
        assertEquals(120_000, merged.balanceAfterCents)
        assertEquals("yt@2026-12-13", merged.settledKey) // привязка к плану пережила склейку
        // Аренда за 10 дней до срока — вне окна сопоставления, остаётся обычной операцией.
        assertNull(afterCsv.transactions.first { it.id == "c4" }.plannedId)
        assertEquals(Category.HOUSING, afterCsv.transactions.first { it.id == "c4" }.category)

        // Повторный импорт той же выписки ничего не меняет.
        val again = Ledger.add(afterCsv.transactions, statement, plan)
        assertEquals(0, again.added + again.merged)
        assertEquals(afterCsv.transactions, again.transactions)
        assertEquals(setOf("yt@2026-12-13"), Ledger.settledKeys(again.transactions))
    }

    @Test fun pendingLinesAreReplacedByNextStatement() {
        val first = Ledger.add(emptyList(), listOf(csv("p1", "2026-12-02", -1_999, "", pending = true), csv("b1", "2026-12-01", -500, "ALDI")), plan)
        assertEquals(2, first.transactions.size)
        val second = Ledger.add(first.transactions, listOf(csv("b2", "2026-12-03", -1_999, "Amazon.de"), csv("b1", "2026-12-01", -500, "ALDI")), plan)
        assertEquals(listOf("b2", "b1"), second.transactions.map { it.id })
        assertEquals(1, second.skipped)
    }

    @Test fun twoPurchasesOfTheSameAmountStayTwo() {
        // Выписка от 1 декабря: покупка в Amazon за 7,99 от 30 ноября ещё предварительная.
        val statement = Ledger.add(emptyList(), listOf(csv("p1", "2026-11-30", -799, "AMAZON LUXEMBOURG LU", pending = true)), plan).transactions
        // 4 декабря банк провёл её и прислал SMS — это та же покупка: одна операция в день списания.
        val booked = Ledger.add(statement, listOf(sms("sms-a-0", "2026-12-04", -799, "AMAZON. U"), sms("sms-a-1", "2026-12-04", -722, "AMAZON. X")), plan)
        assertEquals(1, booked.merged)
        assertEquals(2, booked.transactions.size)
        val amazon = booked.transactions.first { it.amountCents == -799L }
        assertEquals(d("2026-12-04"), amazon.date)
        assertEquals(d("2026-11-30"), amazon.purchaseDate)
        // Ещё одна покупка на 7,99 через день — отдельная операция, а не та же самая.
        val again = Ledger.add(booked.transactions, listOf(sms("sms-b-0", "2026-12-05", -799, "AMAZON. U")), plan)
        assertEquals(1, again.added)
        assertEquals(3, again.transactions.size)
        assertEquals(2, again.transactions.count { it.amountCents == -799L })

        // Следующая выписка: обе покупки проведены. Подтверждённая SMS строка не теряется и не задваивается.
        val next = Ledger.add(again.transactions, listOf(
            csv("b1", "2026-12-04", -799, "AMAZON. NK1U36HA4"),
            csv("b2", "2026-12-04", -722, "AMAZON. YT4KS2WC5"),
            csv("b3", "2026-12-07", -799, "AMAZON. ZZ9KQ1"),
        ), plan)
        assertEquals(3, next.merged)
        assertEquals(0, next.added)
        assertEquals(3, next.transactions.size)
        assertTrue(next.transactions.none { it.pending })
        assertEquals(setOf("sms-a-0", "sms-a-1", "sms-b-0"), next.transactions.mapTo(HashSet()) { it.id })
    }

    @Test fun oldMergeOfPendingLineIsUndoneAndRedone() {
        // Так склеивала версия 0.19: SMS от 4 декабря осталась на 30 ноября, без дня покупки.
        val old = csv("p1", "2026-11-30", -799, "AMAZON LUXEMBOURG LU", pending = true)
            .copy(id = "sms-a-0", altId = "p1", balanceAfterCents = 155_319, category = Category.ONLINE, categorySource = CategorySource.USER)
        val fixed = Ledger.unmergeOldPending(listOf(old)).single()
        assertEquals("p1", fixed.id)
        assertNull(fixed.altId)
        assertEquals(Category.ONLINE, fixed.category)
        // При открытии приложение дочитывает SMS — и склеивает уже правильно.
        val again = Ledger.add(listOf(fixed), listOf(sms("sms-a-0", "2026-12-04", -799, "AMAZON. U"), sms("sms-a-1", "2026-12-04", -722, "AMAZON. X")), plan).transactions
        assertEquals(2, again.size)
        val amazon = again.first { it.id == "sms-a-0" }
        assertEquals(d("2026-12-04"), amazon.date)
        assertEquals(Category.ONLINE, amazon.category)
        // Новая склейка второй раз не расклеивается; склейка в тот же день — тоже.
        assertEquals(again, Ledger.unmergeOldPending(again))
        val sameDay = Ledger.add(listOf(csv("p2", "2026-12-04", -500, "ALDI", pending = true)), listOf(sms("sms-c-0", "2026-12-04", -500, "ALDI SE U")), plan).transactions
        assertEquals(sameDay, Ledger.unmergeOldPending(sameDay))
    }

    @Test fun relinkAfterPlanChanges() {
        val txs = Ledger.add(emptyList(), listOf(
            csv("c1", "2026-11-27", -90_000, "Max Vermieter", TxType.TRANSFER),
            csv("c2", "2026-12-14", -799, "GOOGLE.YOUTUBE"),
        ), planned = emptyList()).transactions
        assertTrue(txs.all { it.plannedId == null })
        // Пользователь подтвердил найденные регулярные платежи — прошлые операции привязываются к ним.
        val linked = Ledger.relink(txs, plan)
        assertEquals(setOf("rent@2026-11-28", "yt@2026-12-13"), Ledger.settledKeys(linked))
        assertEquals(Category.HOUSING, linked.first { it.id == "c1" }.category)
        // Платёж удалён — привязка снимается, категория возвращается к определённой по базе.
        val unlinked = Ledger.relink(linked, listOf(rent))
        val yt = unlinked.first { it.id == "c2" }
        assertNull(yt.plannedId)
        assertEquals(Category.SUBSCRIPTIONS, yt.category)
        assertEquals(CategorySource.RULE_PAYEE, yt.categorySource)
    }

    @Test fun keyboardAmounts() {
        assertEquals(27_500, Money.parseInput("275"))
        assertEquals(27_550, Money.parseInput("275,5"))
        assertEquals(27_550, Money.parseInput("275.50"))
        assertEquals(125_000, Money.parseInput("1 250"))
        assertNull(Money.parseInput("abc"))
    }

    @Test fun shortSmsNameTakesCategoryFromStatementHistory() {
        val history = Ledger.add(emptyList(), listOf(csv("c1", "2026-11-05", -6_900, "Stadtwerke Musterstadt GmbH", TxType.DIRECT_DEBIT, purpose = "Abschlag Strom")), emptyList())
        assertEquals(Category.HOUSING, history.transactions.single().category)
        // «Stadtwerk» правилам не знаком, но такой получатель уже был в выписке.
        val result = Ledger.add(history.transactions, listOf(sms("s1", "2026-12-20", -7_100, "Stadtwerk")), emptyList())
        val tx = result.transactions.first { it.id == "s1" }
        assertEquals(Category.HOUSING, tx.category)
        assertEquals(CategorySource.LEARNED, tx.categorySource)
        assertTrue(!tx.needsReview)
    }
}
