package family.budget.core

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CategorizerTest {
    private val day = LocalDate.of(2026, 11, 10)
    private fun tx(payee: String, amount: Long = -1000, purpose: String = "", type: TxType = TxType.CARD) =
        Transaction("t", day, amount, payee, purpose, type = type)

    @Test fun knownMerchants() {
        val c = Categorizer()
        val expected = mapOf(
            "ALDI SE U. CO. KG" to Category.GROCERIES,
            "REWE SAGT DANKE 4711" to Category.GROCERIES,
            "DM Drogerie" to Category.DRUGSTORE,
            "DM DROGER" to Category.DRUGSTORE,          // так название выглядит в SMS
            "ROSSMANN 1234 BERLIN" to Category.DRUGSTORE,
            "ARAL TANKSTELLE BERLIN" to Category.CAR,
            "STADT PARKHAUS GMBH" to Category.CAR,
            "DB Vertrieb GmbH" to Category.TRANSPORT,
            "AMAZON. AB1CD2EF3" to Category.ONLINE,
            "Abrechnung Amazon Visa-Kreditkarte" to Category.LOANS,
            "GOOGLE.YOUTUBE" to Category.SUBSCRIPTIONS,
            "MICROSOFT" to Category.SUBSCRIPTIONS,
            "Vodafone GmbH CallYa" to Category.TELECOM,
            "ALDI TALK" to Category.TELECOM,
            "DEVK Allgemeine Versicherungs-AG" to Category.INSURANCE,
            "VATTENFALL EUROPE SALES" to Category.HOUSING,
            "0023 C+A BERLIN" to Category.HOME_CLOTHES,
            "KFC 123" to Category.LEISURE,
            "AIRBNB HMAB12CD34" to Category.TRAVEL,
        )
        for ((payee, category) in expected) assertEquals(category, c.categorize(tx(payee)).category, payee)
    }

    @Test fun purposeDecidesForPrivatePayees() {
        val c = Categorizer()
        fun debit(purpose: String) = c.categorize(tx("Max Mustermann", purpose = purpose, type = TxType.TRANSFER))
        assertEquals(Category.HOUSING, debit("12.2026 Miete").category)
        assertEquals(Category.CHILD, debit("Kursgebühr für 12.26").category)
        assertEquals(Category.LOANS, c.categorize(tx("Musterbank AG", purpose = "Darlehensrate 123", type = TxType.DIRECT_DEBIT)).category)
        assertEquals(CategorySource.RULE_PURPOSE, debit("12.2026 Miete").source)
        val unknown = debit("Danke")
        assertNull(unknown.category)
        assertTrue(tx("Max Mustermann").copy(category = unknown.category, confidence = unknown.confidence).needsReview)
    }

    @Test fun typeWinsForCashFeesAndSalary() {
        val c = Categorizer()
        assertEquals(Category.CASH, c.categorize(tx("GA 1//SPARKASSE", type = TxType.CASH_WITHDRAWAL)).category)
        assertEquals(Category.FEES, c.categorize(tx("", type = TxType.BANK_FEE)).category)
        assertEquals(Category.INCOME, c.categorize(tx("Muster GmbH", 350_000, type = TxType.SALARY)).category)
    }

    @Test fun learnedPayeesBeatRulesAndMatchSmsPrefix() {
        val c = Categorizer(learned = mapOf(Categorizer.payeeKey("Erika Muster Blumen") to Category.HOME_CLOTHES, "AMAZON" to Category.SUBSCRIPTIONS))
        assertEquals(Category.HOME_CLOTHES, c.categorize(tx("ERIKA MUS")).category) // 9 символов из SMS
        assertEquals(CategorySource.LEARNED, c.categorize(tx("ERIKA MUS")).source)
        assertEquals(Category.SUBSCRIPTIONS, c.categorize(tx("Amazon.de")).category)
    }

    @Test fun payeeKeysCollapseVariants() {
        assertEquals("AMAZON", Categorizer.payeeKey("AMAZON. AB1CD2EF3"))
        assertEquals("REWE MARKT", Categorizer.payeeKey("REWE Markt 4711/Hauptstr. 1/Mannheim/DE"))
        assertEquals("DAKI GBR", Categorizer.payeeKey("PayPal..Daki GbR"))
        assertEquals(Categorizer.payeeKey("Fitness Studio I GmbH"), Categorizer.payeeKey("FITNESS STUDIO I GMBH"))
    }

    @Test fun userChoiceIsNeverOverwritten() {
        val edited = tx("ALDI").copy(category = Category.LEISURE, categorySource = CategorySource.USER, confidence = 1.0)
        assertEquals(Category.LEISURE, Categorizer().apply(edited).category)
        assertEquals(Category.GROCERIES, Categorizer().apply(tx("ALDI")).category)
    }

    @Test fun aiPromptAndAnswer() {
        val prompt = AiCategorizer.buildPrompt(listOf("Cafe Muster" to "Berlin", "XYZ SARL" to "Paris"))
        assertTrue("0. Cafe Muster | Berlin" in prompt && "GROCERIES" in prompt)
        val answer = """Вот результат: {"items":[{"i":0,"cat":"LEISURE","conf":0.9},{"i":1,"cat":"OTHER","conf":0.4},{"i":7,"cat":"CAR","conf":1},{"i":1,"cat":"INCOME","conf":1}]}"""
        val parsed = AiCategorizer.parseAnswer(answer, count = 2)
        assertEquals(listOf(0 to Category.LEISURE, 1 to Category.OTHER), parsed.map { it.index to it.category })
        assertEquals(0.4, parsed[1].confidence)
    }
}
