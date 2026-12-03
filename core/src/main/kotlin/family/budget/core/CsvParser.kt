package family.budget.core

import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Выписка Sparkasse в формате CSV-CAMT (разделитель «;», значения в кавычках, даты dd.MM.yy).
 * Файл в кодировке ISO-8859-1 — читать нужно через charset("ISO-8859-1").
 */
object CsvParser {
    private val DATE = DateTimeFormatter.ofPattern("dd.MM.yy")
    private val PURCHASE_TS = Regex("""(\d{4})-(\d{2})-(\d{2})T\d{2}:\d{2}""")

    fun parse(text: String): List<Transaction> {
        val rows = splitRows(text)
        if (rows.isEmpty()) return emptyList()
        val header = rows.first().map { it.trim().lowercase() }
        fun col(vararg names: String) = names.firstNotNullOfOrNull { n -> header.indexOf(n).takeIf { it >= 0 } }
        val cDate = col("buchungstag") ?: error("Это не выписка Sparkasse: нет столбца Buchungstag")
        val cAmount = col("betrag") ?: error("Это не выписка Sparkasse: нет столбца Betrag")
        val cType = col("buchungstext")
        val cPurpose = col("verwendungszweck")
        val cPayee = col("beguenstigter/zahlungspflichtiger", "begünstigter/zahlungspflichtiger")
        val cInfo = col("info")
        val cRef = col("kundenreferenz (end-to-end)")

        val seen = HashMap<String, Int>()
        return rows.drop(1).mapNotNull { r ->
            val amount = r.getOrNull(cAmount)?.let { Money.parseGerman(it) } ?: return@mapNotNull null
            val date = runCatching { LocalDate.parse(r[cDate].trim(), DATE) }.getOrNull() ?: return@mapNotNull null
            val bookingText = cType?.let { r.getOrNull(it) }.orEmpty().trim()
            val purpose = cPurpose?.let { r.getOrNull(it) }.orEmpty().trim()
            val rawPayee = cPayee?.let { r.getOrNull(it) }.orEmpty().trim()
            val type = typeOf(bookingText, amount)
            // У карточных операций банк пишет «МАГАЗИН/улица/город/страна».
            val parts = rawPayee.split('/')
            val isCard = type == TxType.CARD || type == TxType.CASH_WITHDRAWAL || type == TxType.REFUND
            val payee = (if (isCard) parts.first() else rawPayee).replace(Regex("""\s+"""), " ").trim()
            val city = if (isCard) parts.getOrNull(2).orEmpty().trim() else ""
            val purchase = PURCHASE_TS.find(purpose)?.let {
                runCatching { LocalDate.of(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()) }.getOrNull()
            }
            // Стабильный идентификатор: повторный импорт той же выписки не создаёт дубликатов.
            val base = listOf(date, amount, payee, cRef?.let { r.getOrNull(it) }.orEmpty(), purpose.take(40)).joinToString("|")
            val n = seen.merge(base, 1, Int::plus)!!
            Transaction(
                id = "csv-" + Integer.toHexString(base.hashCode()) + "-" + n,
                date = date,
                amountCents = amount,
                payee = payee,
                purpose = purpose,
                city = city,
                type = type,
                source = TxSource.CSV,
                purchaseDate = purchase,
                pending = cInfo?.let { r.getOrNull(it) }.orEmpty().contains("vorgemerkt", ignoreCase = true),
            )
        }
    }

    fun typeOf(bookingText: String, amountCents: Long): TxType {
        val t = bookingText.uppercase()
        return when {
            "LOHN" in t || "GEHALT" in t || "RENTE" in t -> TxType.SALARY
            "WIEDERGUTSCHRIFT" in t || "RUECKUEBERWEISUNG" in t || "RÜCKÜBERWEISUNG" in t -> TxType.REFUND
            "ENTGELT" in t && "AUSZAHL" !in t -> TxType.BANK_FEE
            "BARGELDEINZAHLUNG" in t -> TxType.CASH_DEPOSIT
            "BARGELDAUSZAHLUNG" in t || t.startsWith("AUSZAHL") -> TxType.CASH_WITHDRAWAL
            "LASTSCHRIFT" in t && "ELV" !in t -> TxType.DIRECT_DEBIT
            "KARTE" in t || "ELV" in t || "SONSTIGER EINZUG" in t -> TxType.CARD
            amountCents > 0 -> TxType.INCOMING_TRANSFER
            "UEBERWEISUNG" in t || "ÜBERWEISUNG" in t || "UEBERTRAG" in t || "DAUERAUFTRAG" in t -> TxType.TRANSFER
            else -> TxType.UNKNOWN
        }
    }

    /** Минимальный CSV-разборщик: «;» как разделитель, двойные кавычки, "" внутри кавычек. */
    internal fun splitRows(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        val s = text.removePrefix("﻿")
        while (i < s.length) {
            val ch = s[i]
            when {
                quoted && ch == '"' && i + 1 < s.length && s[i + 1] == '"' -> { cell.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                !quoted && ch == ';' -> { row.add(cell.toString()); cell.setLength(0) }
                !quoted && (ch == '\n' || ch == '\r') -> {
                    if (ch == '\r' && i + 1 < s.length && s[i + 1] == '\n') i++
                    row.add(cell.toString()); cell.setLength(0)
                    if (row.size > 1 || row[0].isNotBlank()) rows.add(row)
                    row = ArrayList()
                }
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString()); rows.add(row) }
        return rows
    }
}
