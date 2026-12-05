package family.budget.app.data

import family.budget.core.Category
import family.budget.core.Planned
import family.budget.core.Transaction
import java.time.LocalDate

/** Всё, что приложение помнит. Хранится одним файлом на устройстве; на этапе синхронизации переедет в облако. */
data class AppState(
    val planned: List<Planned> = emptyList(),
    val transactions: List<Transaction> = emptyList(),
    /** Плановые платежи, которые пользователь сам отметил как уже прошедшие (ключи ForecastEngine.key). */
    val manualSettled: Set<String> = emptySet(),
    val limits: Map<Category, Long> = emptyMap(),
    /** Выученные получатели: ключ Categorizer.payeeKey -> категория. */
    val learned: Map<String, Category> = emptyMap(),
    val bufferCents: Long = 15_000,
    val balanceCents: Long = 0,
    val balanceDate: LocalDate? = null,
    /** Когда остаток был введён или получен из SMS: более старое сообщение его не перезапишет. */
    val balanceMillis: Long = 0,
    /** Время последнего разобранного SMS банка; 0 — сообщений ещё не было. */
    val lastSmsMillis: Long = 0,
    /** Регулярные платежи, найденные в выписке и ждущие подтверждения. */
    val suggestions: List<Planned> = emptyList(),
    val dismissedSuggestions: Set<String> = emptySet(),
    /** Последний разбор месяца от ИИ и день, когда он получен. */
    val aiReport: String = "",
    val aiReportDate: LocalDate? = null,
    /** Утренний совет ИИ к разбору трат и день, когда он получен. */
    val aiDaily: String = "",
    val aiDailyDate: LocalDate? = null,
    /** Не отправлять утренний разбор в ИИ. По умолчанию отправляется каждое утро. */
    val aiDailyOff: Boolean = false,
    /** Телефон семьи, который читает SMS банка (см. SyncEngine.device); остальным об SMS не напоминаем. */
    val smsDevice: String? = null,
) {
    val isEmpty: Boolean get() = planned.none { it.id != Repository.BENEFIT_ID } && transactions.isEmpty() && balanceDate == null
}
