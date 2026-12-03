package family.budget.core

import java.time.LocalDate

data class SmsEntry(
    val payee: String,
    /** Банк обрезал название (в SMS оно заканчивается точкой). */
    val payeeTruncated: Boolean,
    val amountCents: Long,
    val balanceAfterCents: Long?,
    val accountSuffix: String?,
)

/**
 * Разбор SMS «Umsatzwecker» от Sparkasse:
 *
 *     Umsatzwecker:
 *     DM DROGER.: -7,95 EUR
 *     Neuer Saldo zu Konto *1234: 1.234,56 EUR
 *     Ihre Sparkasse
 *
 * В одном сообщении может быть несколько операций; остаток относится к последней.
 */
object SmsParser {
    private val AMOUNT = """-?\d{1,3}(?:\.\d{3})*(?:,\d{2})|-?\d+(?:,\d{2})"""
    private val ENTRY = Regex("""(?m)^\s*(.+?):\s*($AMOUNT)\s*EUR""")
    private val SALDO = Regex("""Neuer\s+Saldo\s+zu\s+Konto\s*\*?(\w+):\s*($AMOUNT)\s*EUR""")

    fun looksLikeBankSms(sender: String?, body: String): Boolean =
        body.contains("Umsatzwecker", ignoreCase = true) ||
            (sender?.contains("Sparkasse", ignoreCase = true) == true && SALDO.containsMatchIn(normalize(body)))

    fun parse(body: String): List<SmsEntry> {
        val text = normalize(body)
        val saldo = SALDO.find(text)
        val head = (if (saldo != null) text.substring(0, saldo.range.first) else text)
            .replace(Regex("""(?i)Umsatzwecker:\s*"""), "\n")
        val entries = ENTRY.findAll(head).mapNotNull { m ->
            val amount = Money.parseGerman(m.groupValues[2]) ?: return@mapNotNull null
            val raw = m.groupValues[1].trim()
            SmsEntry(
                payee = raw.removeSuffix(".").trim(),
                payeeTruncated = raw.endsWith("."),
                amountCents = amount,
                balanceAfterCents = null,
                accountSuffix = saldo?.groupValues?.get(1),
            )
        }.toList()
        if (entries.isEmpty()) return emptyList()
        val balance = saldo?.let { Money.parseGerman(it.groupValues[2]) }
        return entries.dropLast(1) + entries.last().copy(balanceAfterCents = balance)
    }

    fun toTransactions(body: String, receivedOn: LocalDate, idPrefix: String): List<Transaction> =
        parse(body).mapIndexed { i, e ->
            Transaction(
                id = "$idPrefix-$i",
                date = receivedOn,
                amountCents = e.amountCents,
                payee = e.payee,
                type = if (e.amountCents > 0) TxType.INCOMING_TRANSFER else TxType.UNKNOWN,
                source = TxSource.SMS,
                balanceAfterCents = e.balanceAfterCents,
            )
        }

    /** Мессенджеры переносят длинные строки: «1.234,56\nEUR» должно читаться как одна сумма. */
    private fun normalize(body: String): String =
        body.replace("\r", "").replace("\u00a0", " ").replace(Regex("""(\d)\s*\n\s*EUR"""), "$1 EUR")
}
