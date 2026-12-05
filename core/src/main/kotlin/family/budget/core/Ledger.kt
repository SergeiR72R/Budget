package family.budget.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit

data class ImportResult(
    val transactions: List<Transaction>,
    val added: Int,
    val merged: Int,
    val skipped: Int,
)

/**
 * Как оплачен один платёж плана по журналу: [linked] — привязанные операции, [paidCents] — их сумма,
 * [restCents] — сколько ещё ждёт прогноз (0, если платёж закрыт).
 */
data class PaymentState(val linked: List<Transaction>, val closed: Boolean, val paidCents: Long, val restCents: Long) {
    val partlyPaid: Boolean get() = !closed && linked.isNotEmpty()
}

/** Остаток платежа после частичных оплат на [paidCents]; 0 — оплачен полностью (или с избытком). */
fun Planned.restAfter(paidCents: Long): Long {
    val rest = amountCents - paidCents
    return if ((rest > 0) == (amountCents > 0) && rest != 0L) rest else 0
}

/**
 * Журнал операций: единая точка, через которую в приложение попадают SMS, строки выписки и ручной ввод.
 * Здесь операция получает категорию, склеивается с дубликатом из другого источника и привязывается к плану.
 */
object Ledger {
    fun add(
        existing: List<Transaction>,
        incoming: List<Transaction>,
        planned: List<Planned>,
        categorizer: Categorizer = Categorizer(),
    ): ImportResult {
        // Предварительные («vorgemerkt») строки прошлой выписки в новой приходят уже проведёнными, с другими
        // датой и названием, поэтому при импорте выписки старые предварительные строки заменяются целиком.
        // Предварительная строка, уже подтверждённая SMS, не пропадает: от неё остаётся операция из SMS,
        // и новая выписка склеивается с ней заново — с категорией, привязкой к плану и днём списания.
        val replacesPending = incoming.any { it.source == TxSource.CSV }
        val list = existing.mapNotNull { tx ->
            when {
                !replacesPending || !tx.pending || tx.source != TxSource.CSV -> tx
                tx.altId != null -> tx.copy(source = if (tx.id.startsWith("sms-")) TxSource.SMS else TxSource.MANUAL, altId = null, pending = false)
                else -> null
            }
        }.toMutableList()
        val ids = list.flatMapTo(HashSet()) { listOfNotNull(it.id, it.altId) }
        val settled = list.mapNotNullTo(HashSet()) { it.settledKey }
        var added = 0
        var merged = 0
        var skipped = 0
        for (raw in incoming.sortedBy { it.date }) {
            if (raw.id in ids) { skipped++; continue }
            val tx = if (SmsParser.isRest(raw)) raw else fromHistory(categorizer.apply(raw), list)
            val duplicate = Matcher.findDuplicate(tx, list)
            val result = if (duplicate != null) {
                merged++
                Matcher.merge(duplicate, tx)
            } else {
                added++
                tx
            }
            val linked = link(result, planned, settled)
            linked.settledKey?.let { settled += it }
            if (duplicate != null) list[list.indexOfFirst { it.id == duplicate.id }] = linked else list += linked
            ids += listOfNotNull(linked.id, linked.altId)
        }
        // Выписка перечисляет все операции: строки «не перечислено в SMS» за покрытые ею дни больше не нужны.
        val covered = incoming.filter { it.source == TxSource.CSV && !it.pending }.maxOfOrNull { it.date }
        if (covered != null) list.removeAll { SmsParser.isRest(it) && it.date <= covered && it.plannedId == null }
        return ImportResult(list.sortedByDescending { it.date }, added, merged, skipped)
    }

    /** Заново привязать операции к плану — после того как пользователь добавил или изменил регулярный платёж. */
    fun relink(transactions: List<Transaction>, planned: List<Planned>, categorizer: Categorizer = Categorizer()): List<Transaction> {
        val known = planned.mapTo(HashSet()) { it.id }
        val settled = HashSet<String>()
        return transactions.sortedBy { it.date }.map { tx ->
            // Привязка к удалённому платежу снимается, категория определяется заново.
            val clean = if (tx.plannedId != null && tx.plannedId !in known) {
                categorizer.apply(tx.copy(plannedId = null, plannedDate = null, partial = false, categorySource = if (tx.categorySource == CategorySource.PLANNED) CategorySource.NONE else tx.categorySource))
            } else tx
            link(clean, planned, settled).also { linked -> linked.settledKey?.let { settled += it } }
        }.sortedByDescending { it.date }
    }

    /**
     * Исправление склеек, сделанных до версии 0.20: SMS о проведённой покупке склеивалась с предварительной
     * строкой выписки и оставалась на дне покупки, а вторая такая же покупка могла пропасть в уже склеенной строке.
     * Такие строки снова становятся строками выписки; SMS приложение дочитает при открытии и склеит заново.
     */
    fun unmergeOldPending(transactions: List<Transaction>): List<Transaction> = transactions.map { tx ->
        if (tx.source == TxSource.CSV && tx.pending && tx.altId != null && tx.purchaseDate == null) {
            tx.copy(id = tx.altId, altId = null, balanceAfterCents = null)
        } else tx
    }

    fun settledKeys(transactions: List<Transaction>): Set<String> = transactions.mapNotNullTo(HashSet()) { it.settledKey }

    /**
     * Платит ли семья этот платёж сама после главного поступления [main] — по истории привязанных операций.
     * Да, если это всегда перевод, сделанный в день зарплаты или в течение недели после неё, и даты не похожи
     * на постоянное поручение (его банк исполняет в один и тот же день месяца независимо от зарплаты).
     * null — истории мало, судить рано.
     */
    fun paidAfterIncome(planned: Planned, main: Planned?, transactions: List<Transaction>): Boolean? {
        if (planned.isIncome || planned.isOneTime || main == null) return null
        val mine = transactions.filter { it.plannedId == planned.id && !it.partial && it.type != TxType.UNKNOWN }
        if (mine.size < 3) return null
        if (mine.any { it.type != TxType.TRANSFER }) return false
        val incomes = transactions.filter { it.plannedId == main.id }.map { it.date }
        // Пока сама зарплата не найдена в истории, сравнивать не с чем.
        if (incomes.size < 3) return null
        if (!mine.all { tx -> incomes.any { ChronoUnit.DAYS.between(it, tx.date) in 0..AFTER_INCOME_DAYS } }) return false
        val standingOrder = (1..31).any { day ->
            mine.all { tx -> tx.date == BankDays.shift(tx.date.withDayOfMonth(minOf(day, tx.date.lengthOfMonth())), DayShift.NEXT_BUSINESS_DAY) }
        }
        return !standingOrder
    }

    /** Сколько дней после поступления платёж ещё считается сделанным «после зарплаты». */
    const val AFTER_INCOME_DAYS = 7L

    /** Сколько уже внесено частями по платежам плана: ключ платежа -> сумма со знаком. */
    fun partPaid(transactions: List<Transaction>): Map<String, Long> =
        transactions.filter { it.partial && it.linkKey != null }.groupBy({ it.linkKey!! }, { it.amountCents }).mapValues { it.value.sum() }

    /**
     * Состояние оплаты платежа [planned] на дату [date]. Закрыт, если есть операция, привязанная целиком,
     * платёж отмечен оплаченным вручную или части в сумме покрыли план.
     */
    fun payment(transactions: List<Transaction>, planned: Planned, date: LocalDate, manualSettled: Set<String> = emptySet()): PaymentState {
        val key = ForecastEngine.key(planned.id, date)
        val linked = transactions.filter { it.linkKey == key }
        val paid = linked.sumOf { it.amountCents }
        val rest = planned.restAfter(paid)
        val closed = key in manualSettled || linked.any { !it.partial } || (linked.isNotEmpty() && rest == 0L)
        return PaymentState(linked, closed, paid, if (closed) 0 else rest)
    }

    /**
     * SMS обрезает название до девяти символов, и правила его не узнают. Если в журнале уже есть операция
     * с тем же началом названия и уверенной категорией (обычно из выписки) — берём категорию оттуда.
     */
    private fun fromHistory(tx: Transaction, known: List<Transaction>): Transaction {
        if (tx.source != TxSource.SMS || !tx.needsReview) return tx
        val like = known.asSequence()
            .filter { it.category != null && !it.needsReview && it.isExpense == tx.isExpense && Matcher.samePayee(it.payee, tx.payee) }
            .maxByOrNull { it.date } ?: return tx
        return tx.copy(category = like.category, categorySource = CategorySource.LEARNED, confidence = 0.85)
    }

    /**
     * Ручная привязка: операции [ids] объявляются оплатой платежа [planned] на дату [date]. Суммы не сверяются —
     * платёж считается закрытым целиком, даже если заплачено частями или не ровно столько. С [partial] операции
     * засчитываются как часть оплаты: платёж остаётся в прогнозе на остаток, пока его не закроют другие операции.
     */
    fun attach(transactions: List<Transaction>, ids: Set<String>, planned: Planned, date: LocalDate, partial: Boolean = false): List<Transaction> =
        transactions.map { tx ->
            if (tx.id !in ids) tx
            else tx.copy(
                plannedId = planned.id, plannedDate = date, partial = partial,
                category = planned.category, categorySource = CategorySource.PLANNED, confidence = 1.0, noAutoLink = false,
            )
        }

    /** Снять привязку к платежу плана; категория определяется заново по обычным правилам, сама операция больше не привязывается. */
    fun detach(transactions: List<Transaction>, ids: Set<String>, categorizer: Categorizer = Categorizer()): List<Transaction> =
        transactions.map { tx ->
            if (tx.id !in ids || tx.plannedId == null) tx
            else categorizer.apply(tx.copy(plannedId = null, plannedDate = null, partial = false, categorySource = CategorySource.NONE, noAutoLink = true))
        }

    private fun link(tx: Transaction, planned: List<Planned>, settled: Set<String>): Transaction {
        if (tx.plannedId != null) {
            // Уже привязана (в том числе вручную): категория остаётся от платежа, даже если строка выписки принесла свою.
            val owner = planned.firstOrNull { it.id == tx.plannedId } ?: return tx
            return if (tx.categorySource == CategorySource.USER || tx.categorySource == CategorySource.PLANNED) tx
            else tx.copy(category = owner.category, categorySource = CategorySource.PLANNED, confidence = 1.0)
        }
        if (tx.noAutoLink) return tx
        val match = Matcher.matchPlanned(tx, planned, settled) ?: return tx
        val byUser = tx.categorySource == CategorySource.USER
        return tx.copy(
            plannedId = match.planned.id,
            plannedDate = match.nominalDate,
            category = if (byUser) tx.category else match.planned.category,
            categorySource = if (byUser) tx.categorySource else CategorySource.PLANNED,
            confidence = if (byUser) tx.confidence else 1.0,
        )
    }
}
