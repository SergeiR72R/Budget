package family.budget.app.sync

import family.budget.app.data.AppState
import family.budget.core.Categorizer
import family.budget.core.Ledger
import family.budget.core.Matcher
import family.budget.core.Transaction

/**
 * Слияние изменений с двух телефонов. [base] — состояние, которое оба телефона видели последним,
 * [local] — этот телефон, [remote] — облако. Правило одно: что изменено здесь — берём отсюда,
 * остальное — из облака. Поэтому правка лимита на одном телефоне и новые SMS на другом не мешают друг другу.
 */
object Merge {
    fun merge(base: AppState, local: AppState, remote: AppState): AppState {
        if (local == base || local == remote) return remote
        if (remote == base) return local

        val planned = keyed(base.planned, local.planned, remote.planned) { it.id }
        val learned = map(base.learned, local.learned, remote.learned)
        val dismissed = set(base.dismissedSuggestions, local.dismissedSuggestions, remote.dismissedSuggestions)
        val transactions = Ledger.relink(transactions(base, local, remote), planned, Categorizer(learned))
        // Остаток — из того источника, где он свежее.
        val balance = if (local.balanceMillis != remote.balanceMillis) {
            if (local.balanceMillis > remote.balanceMillis) local else remote
        } else if (Triple(local.balanceCents, local.balanceDate, local.balanceMillis) != Triple(base.balanceCents, base.balanceDate, base.balanceMillis)) local else remote
        val report = when {
            local.aiReportDate == remote.aiReportDate -> if (local.aiReport != base.aiReport) local else remote
            remote.aiReportDate == null -> local
            local.aiReportDate == null -> remote
            else -> if (local.aiReportDate.isAfter(remote.aiReportDate)) local else remote
        }
        val daily = when {
            local.aiDailyDate == remote.aiDailyDate -> if (local.aiDaily != base.aiDaily) local else remote
            remote.aiDailyDate == null -> local
            local.aiDailyDate == null -> remote
            else -> if (local.aiDailyDate.isAfter(remote.aiDailyDate)) local else remote
        }
        return AppState(
            planned = planned,
            transactions = transactions,
            manualSettled = set(base.manualSettled, local.manualSettled, remote.manualSettled),
            limits = map(base.limits, local.limits, remote.limits),
            learned = learned,
            bufferCents = scalar(base.bufferCents, local.bufferCents, remote.bufferCents),
            balanceCents = balance.balanceCents,
            balanceDate = balance.balanceDate,
            balanceMillis = balance.balanceMillis,
            lastSmsMillis = maxOf(local.lastSmsMillis, remote.lastSmsMillis),
            suggestions = keyed(base.suggestions, local.suggestions, remote.suggestions) { it.id }.filterNot { it.id in dismissed },
            dismissedSuggestions = dismissed,
            aiReport = report.aiReport,
            aiReportDate = report.aiReportDate,
            aiDaily = daily.aiDaily,
            aiDailyDate = daily.aiDailyDate,
            aiDailyOff = scalar(base.aiDailyOff, local.aiDailyOff, remote.aiDailyOff),
            smsDevice = scalar(base.smsDevice, local.smsDevice, remote.smsDevice),
        )
    }

    /**
     * Операции сливаются по идентификатору. Отдельно ловим случай, когда одна и та же операция пришла
     * на телефоны из разных источников (здесь SMS, там строка выписки): её склеиваем, а не дублируем.
     */
    private fun transactions(base: AppState, local: AppState, remote: AppState): List<Transaction> {
        val merged = keyed(base.transactions, local.transactions, remote.transactions) { it.id }
        val baseIds = base.transactions.mapTo(HashSet()) { it.id }
        val remoteIds = remote.transactions.mapTo(HashSet()) { it.id }
        val added = local.transactions.filter { it.id !in baseIds && it.id !in remoteIds }
        if (added.isEmpty()) return merged.sortedByDescending { it.date }

        val remoteAlt = remote.transactions.mapNotNullTo(HashSet()) { it.altId }
        val localAlt = added.mapNotNullTo(HashSet()) { it.altId }
        val addedIds = added.mapTo(HashSet()) { it.id }
        // Чужие операции, которые этот телефон ещё не видел: среди них ищем двойников наших новых.
        val theirs = remote.transactions.filter { it.id !in baseIds && it.id !in localAlt }.toMutableList()
        val out = merged.filterNot { it.id in addedIds || it.id in localAlt }.associateByTo(LinkedHashMap()) { it.id }
        for (mine in added) {
            if (mine.id in remoteAlt) continue
            val twin = Matcher.findDuplicate(mine, theirs)
            if (twin == null) {
                out[mine.id] = mine
            } else {
                theirs.remove(twin)
                out.remove(twin.id)
                Matcher.merge(twin, mine).let { out[it.id] = it }
            }
        }
        return out.values.sortedByDescending { it.date }
    }

    private fun <T> scalar(base: T, local: T, remote: T): T = if (local != base) local else remote

    private fun <T> keyed(base: List<T>, local: List<T>, remote: List<T>, key: (T) -> String): List<T> =
        map(base.associateBy(key), local.associateBy(key), remote.associateBy(key)).values.toList()

    private fun <K, V> map(base: Map<K, V>, local: Map<K, V>, remote: Map<K, V>): Map<K, V> {
        val out = LinkedHashMap(remote)
        for (k in base.keys + local.keys) {
            val mine = local[k]
            if (mine == base[k]) continue
            if (mine == null) out.remove(k) else out[k] = mine
        }
        return out
    }

    private fun <T> set(base: Set<T>, local: Set<T>, remote: Set<T>): Set<T> = remote - (base - local) + (local - base)
}
