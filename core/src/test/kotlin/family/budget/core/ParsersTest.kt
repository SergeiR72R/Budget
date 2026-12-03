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
}
