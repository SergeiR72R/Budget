package family.budget.core

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ParsersTest {
    @Test fun germanAmounts() {
        assertEquals(123456, Money.parseGerman("1.234,56"))
        assertEquals(-795, Money.parseGerman("-7,95"))
        assertEquals(285000, Money.parseGerman("2.850,00 EUR"))
        assertEquals(-398000, Money.parseGerman("-3980"))
        assertNull(Money.parseGerman("12.5.3"))
        assertEquals("1\u00a0234,56\u00a0€", Money.format(123456))
        assertEquals("−7,95\u00a0€", Money.format(-795))
    }

    @Test fun smsExpense() {
        val e = SmsParser.parse("Umsatzwecker:\nDM DROGER.: -7,95 EUR\nNeuer Saldo zu Konto *1234: 1.234,56 EUR\nIhre Sparkasse").single()
        assertEquals("DM DROGER", e.payee)
        assertTrue(e.payeeTruncated)
        assertEquals(-795, e.amountCents)
        assertEquals(123456, e.balanceAfterCents)
        assertEquals("1234", e.accountSuffix)
    }

    @Test fun smsIncomeWithWrappedCurrencyAndDottedName() {
        val income = SmsParser.parse("Umsatzwecker:\nARBEITGEB.: 2.850,00 EUR\nNeuer Saldo zu Konto *1234: 3.120,45\nEUR\nIhre Sparkasse").single()
        assertEquals(285000, income.amountCents)
        assertEquals(312045, income.balanceAfterCents)
        val amazon = SmsParser.parse("Umsatzwecker: Amazon.de.: -19,99 EUR Neuer Saldo zu Konto *1234: 1.100,45 EUR Ihre Sparkasse").single()
        assertEquals("Amazon.de", amazon.payee)
        assertEquals(-1999, amazon.amountCents)
    }

    @Test fun smsWithSeveralEntriesPutsBalanceOnTheLast() {
        val list = SmsParser.parse("Umsatzwecker:\nREWE SAGT.: -12,00 EUR\nALDI SE U.: -30,50 EUR\nNeuer Saldo zu Konto *1234: 100,00 EUR")
        assertEquals(listOf(-1200L, -3050L), list.map { it.amountCents })
        assertEquals(listOf(null, 10000L), list.map { it.balanceAfterCents })
    }

    @Test fun otherSmsAreIgnored() {
        assertTrue(SmsParser.parse("Ihr Paket kommt heute zwischen 12:00 und 14:00").isEmpty())
        assertFalse(SmsParser.looksLikeBankSms("DHL", "Ihr Paket: 12,00 EUR Nachnahme"))
        assertTrue(SmsParser.looksLikeBankSms("Sparkasse", "Umsatzwecker:\nX.: -1,00 EUR"))
    }

    private val csv = """
        "Auftragskonto";"Buchungstag";"Valutadatum";"Buchungstext";"Verwendungszweck";"Glaeubiger ID";"Mandatsreferenz";"Kundenreferenz (End-to-End)";"Sammlerreferenz";"Lastschrift Ursprungsbetrag";"Auslagenersatz Ruecklastschrift";"Beguenstigter/Zahlungspflichtiger";"Kontonummer/IBAN";"BIC (SWIFT-Code)";"Betrag";"Waehrung";"Info"
        "DE00123";"02.12.26";"";"SONSTIGER EINZUG";"2026-12-01T21:09 Debitk. 0 2030-01 Zahl.System";"";"";"REF1";"";"";"";"Amazon.de              LUXEMBOURG     LU";"0";"0";"-19,99";"EUR";"Umsatz vorgemerkt"
        "DE00123";"01.12.26";"01.12.26";"FOLGELASTSCHRIFT";"Darlehensrate 123456";"DE1";"M1";"";"";"";"";"Musterbank AG";"DE99";"BIC";"-250,00";"EUR";"Umsatz gebucht"
        "DE00123";"25.11.26";"25.11.26";"LOHN  GEHALT";"Lohn/Gehalt 11.2026";"";"";"";"";"";"";"Muster GmbH";"DE98";"BIC";"2.850,00";"EUR";"Umsatz gebucht"
        "DE00123";"24.11.26";"24.11.26";"KARTENZAHLUNG";"2026-11-21T10:07 Debitk.0 2030-01 Text mit ; Semikolon und ''Zitat''";"";"";"REF2";"";"";"";"REWE Markt 4711/Hauptstr. 1/Mannheim/DE";"DE97";"BIC";"-37,20";"EUR";"Umsatz gebucht"
        "DE00123";"23.11.26";"23.11.26";"BARGELDAUSZAHLUNG";"2026-11-21T10:49 Debitk.1";"";"";"";"";"";"";"GA 1//SPARKASSE/DE";"DE96";"BIC";"-150,00";"EUR";"Umsatz gebucht"
    """.trimIndent().replace("''", "\"\"") // удвоенные кавычки внутри значения

    @Test fun csvStatement() {
        val txs = CsvParser.parse(csv)
        assertEquals(5, txs.size)
        val (amazon, loan, salary, rewe, cash) = txs
        assertTrue(amazon.pending)
        assertEquals(TxType.CARD, amazon.type)
        assertEquals(LocalDate.of(2026, 12, 1), amazon.purchaseDate)
        assertEquals(TxType.DIRECT_DEBIT, loan.type)
        assertEquals(-25000, loan.amountCents)
        assertEquals(TxType.SALARY, salary.type)
        assertEquals(285000, salary.amountCents)
        assertEquals("REWE Markt 4711", rewe.payee)
        assertEquals("Mannheim", rewe.city)
        assertTrue(rewe.purpose.endsWith("Semikolon und \"Zitat\""))
        assertEquals(LocalDate.of(2026, 11, 24), rewe.date)
        assertEquals(TxType.CASH_WITHDRAWAL, cash.type)
        // Повторный импорт даёт те же идентификаторы.
        assertEquals(txs.map { it.id }, CsvParser.parse(csv).map { it.id })
        assertEquals(5, txs.map { it.id }.distinct().size)
    }

    @Test fun smsBalancesRevealOperationsHiddenBehindDots() {
        fun day(s: String) = LocalDate.parse(s)
        val first = "Umsatzwecker:\nEasyPark .: -3,99 EUR\nGOOGLE.CL.: -4,84 EUR\n...\nNeuer Saldo zu Konto *1234: 1.712,19 EUR\nIhre Sparkasse"
        val second = "Umsatzwecker:\nSBW-Betre.: -24,64 EUR\nNeuer Saldo zu Konto *1234: 1.687,55 EUR\nIhre Sparkasse"
        val third = "Umsatzwecker:\nAMAZON. U.: -7,99 EUR\nAMAZON. X.: -7,22 EUR\n...\nNeuer Saldo zu Konto *1234: 1.553,19 EUR\nIhre Sparkasse"
        val messages = listOf(first to day("2026-12-03"), second to day("2026-12-04"), third to day("2026-12-04"))
        val txs = SmsParser.chain(messages)
        // У первого сообщения нет предыдущего остатка — сверять не с чем. Второе сходится до цента.
        // В третьем остаток упал на 134,36, а названо 15,21: остальные 119,15 — отдельной строкой.
        assertEquals(listOf(-399L, -484, -2_464, -799, -722, -11_915), txs.map { it.amountCents })
        val rest = txs.last()
        assertTrue(SmsParser.isRest(rest))
        assertEquals(SmsParser.REST_PAYEE, rest.payee)
        assertEquals(Category.OTHER, rest.category)
        assertFalse(rest.needsReview)
        assertEquals(1, txs.count(SmsParser::isRest))
        // Повторное чтение тех же сообщений даёт те же идентификаторы; дубликат в списке не создаёт ложной разницы.
        assertEquals(txs, SmsParser.chain(messages + (third to day("2026-12-04"))))
        // Дни, покрытые выпиской, не сверяются.
        assertTrue(SmsParser.chain(messages, restAfter = day("2026-12-04")).none(SmsParser::isRest))

        // В журнале строка остаётся как есть, а после выписки за этот день исчезает: там уже настоящие операции.
        val ledger = Ledger.add(emptyList(), txs, emptyList()).transactions
        assertEquals(Category.OTHER, ledger.single(SmsParser::isRest).category)
        val statement = listOf(
            Transaction("c1", day("2026-12-04"), -9_397, "WWW.AMAZON.DE", type = TxType.CARD, source = TxSource.CSV),
            Transaction("c2", day("2026-12-04"), -2_518, "ALDI SE U. CO. KG", type = TxType.CARD, source = TxSource.CSV),
        )
        val after = Ledger.add(ledger, statement, emptyList()).transactions
        assertTrue(after.none(SmsParser::isRest))
        assertEquals(7, after.size)
        // Поступление, не названное в SMS, — тоже разница остатков, но со знаком плюс.
        val income = SmsParser.chain(listOf(second to day("2026-12-04"), "Umsatzwecker:\nREWE SAGT.: -10,00 EUR\n...\nNeuer Saldo zu Konto *1234: 1.977,55 EUR" to day("2026-12-05")))
        assertEquals(30_000, income.last().amountCents)
        assertEquals(Category.INCOME, income.last().category)
    }
}
