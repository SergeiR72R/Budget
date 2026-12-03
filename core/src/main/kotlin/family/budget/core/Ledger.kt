package family.budget.core

import java.time.LocalDate

data class ImportResult(
    val transactions: List<Transaction>,
    val added: Int,
    val merged: Int,
    val skipped: Int,
)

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
        val replacesPending = incoming.any { it.source == TxSource.CSV }
        val list = existing.filterNot { replacesPending && it.pending && it.source == TxSource.CSV }.toMutableList()
        val ids = list.flatMapTo(HashSet()) { listOfNotNull(it.id, it.altId) }
        val settled = list.mapNotNullTo(HashSet()) { it.settledKey }
        var added = 0
        var merged = 0
        var skipped = 0
        for (raw in incoming.sortedBy { it.date }) {
            if (raw.id in ids) { skipped++; continue }
            val tx = fromHistory(categorizer.apply(raw), list)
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
        return ImportResult(list.sortedByDescending { it.date }, added, merged, skipped)
    }

    /** Заново привязать операции к плану — после того как пользователь добавил или изменил регулярный платёж. */
    fun relink(transactions: List<Transaction>, planned: List<Planned>, categorizer: Categorizer = Categorizer()): List<Transaction> {
        val known = planned.mapTo(HashSet()) { it.id }
        val settled = HashSet<String>()
        return transactions.sortedBy { it.date }.map { tx ->
            // Привязка к удалённому платежу снимается, категория определяется заново.
            val clean = if (tx.plannedId != null && tx.plannedId !in known) {
                categorizer.apply(tx.copy(plannedId = null, plannedDate = null, categorySource = if (tx.categorySource == CategorySource.PLANNED) CategorySource.NONE else tx.categorySource))
            } else tx
            link(clean, planned, settled).also { linked -> linked.settledKey?.let { settled += it } }
        }.sortedByDescending { it.date }
    }

    fun settledKeys(transactions: List<Transaction>): Set<String> = transactions.mapNotNullTo(HashSet()) { it.settledKey }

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
     * платёж считается закрытым целиком, даже если заплачено частями или не ровно столько.
     */
    fun attach(transactions: List<Transaction>, ids: Set<String>, planned: Planned, date: LocalDate): List<Transaction> =
        transactions.map { tx ->
            if (tx.id !in ids) tx
            else tx.copy(plannedId = planned.id, plannedDate = date, category = planned.category, categorySource = CategorySource.PLANNED, confidence = 1.0, noAutoLink = false)
        }

    /** Снять привязку к платежу плана; категория определяется заново по обычным правилам, сама операция больше не привязывается. */
    fun detach(transactions: List<Transaction>, ids: Set<String>, categorizer: Categorizer = Categorizer()): List<Transaction> =
        transactions.map { tx ->
            if (tx.id !in ids || tx.plannedId == null) tx
            else categorizer.apply(tx.copy(plannedId = null, plannedDate = null, categorySource = CategorySource.NONE, noAutoLink = true))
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
