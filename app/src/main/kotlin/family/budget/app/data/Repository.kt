package family.budget.app.data

import family.budget.core.AiPrompts
import family.budget.core.AiReport
import family.budget.core.Budget
import family.budget.core.BudgetPeriod
import family.budget.core.Categorizer
import family.budget.core.Category
import family.budget.core.CategorySource
import family.budget.core.CsvParser
import family.budget.core.DailyInsight
import family.budget.core.DayShift
import family.budget.core.Forecast
import family.budget.core.Insights
import family.budget.core.ForecastEngine
import family.budget.core.Ledger
import family.budget.core.LimitProgress
import family.budget.core.Matcher
import family.budget.core.Period
import family.budget.core.Planned
import family.budget.core.RecurringDetector
import family.budget.core.Schedule
import family.budget.core.SmsParser
import family.budget.core.Transaction
import family.budget.core.TxSource
import family.budget.core.TxType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/** Сообщение банка: текст, время получения и отправитель. */
/** Какой запрос собрать для модели: совет на сегодня, разбор периода или свой вопрос. */
enum class PromptKind { DAILY, PERIOD, QUESTION }

data class BankSms(val body: String, val timeMillis: Long, val sender: String? = null)

data class SmsSummary(val messages: Int, val added: Int, val merged: Int, val skipped: Int, val newTransactions: List<Transaction> = emptyList())

/** Получатель без уверенной категории: [key] — ключ для запоминания, наружу уходят только [name] и [city]. */
data class UnknownPayee(val key: String, val name: String, val city: String)

data class ImportSummary(val added: Int, val merged: Int, val skipped: Int, val suggestions: Int)

/** Единственный владелец состояния: все изменения идут через него и сразу сохраняются на диск. */
class Repository(
    private val file: File,
    today: LocalDate = LocalDate.now(),
    /** Предустановки для первого запуска: применяются, пока в приложении ещё ничего не заведено. */
    private val preset: () -> AppState? = { null },
) {
    /** Идентификатор этого телефона: им помечается, кто в семье читает SMS банка. */
    var device: String? = null

    private val _state = MutableStateFlow(load(today))
    val state: StateFlow<AppState> = _state.asStateFlow()

    private fun load(today: LocalDate): AppState {
        if (file.exists()) {
            val saved = runCatching { Json.state(JSONObject(file.readText())) }.getOrNull()
            if (saved != null && !saved.isEmpty) return settle(saved)
            // Повреждённый файл не удаляем молча: оставляем копию рядом, чтобы данные можно было спасти.
            if (saved == null) runCatching { file.copyTo(File(file.parentFile, file.name + ".broken"), overwrite = true) }
        }
        return runCatching(preset).getOrNull()?.let(::settle) ?: AppState(planned = listOf(defaultBenefit(today)))
    }

    /**
     * Доопределить по истории то, чего в сохранённых данных ещё нет: какие платежи семья делает сама
     * после зарплаты. Уже решённое (в том числе вручную в редакторе платежа) не трогаем.
     */
    private fun settle(s: AppState): AppState {
        val main = Budget.mainIncome(s.planned)
        val planned = s.planned.map { p -> if (p.afterIncome != null) p else p.copy(afterIncome = Ledger.paidAfterIncome(p, main, s.transactions)) }
        val transactions = Ledger.unmergeOldPending(s.transactions)
        return if (planned == s.planned && transactions == s.transactions) s else s.copy(planned = planned, transactions = transactions)
    }

    @Synchronized
    fun update(transform: (AppState) -> AppState) {
        val next = transform(_state.value)
        if (next == _state.value) return
        _state.value = next
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(Json.state(next).toString())
        if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() }
    }

    fun forecast(state: AppState, today: LocalDate): Forecast = ForecastEngine.run(
        today = today,
        balanceCents = state.balanceCents,
        planned = state.planned,
        settled = Ledger.settledKeys(state.transactions) + state.manualSettled,
        bufferCents = state.bufferCents,
        partPaid = Ledger.partPaid(state.transactions),
        usualDailyCents = Budget.habit(state.transactions, today)?.dailyCents ?: 0,
    )

    fun setBalance(cents: Long, today: LocalDate, nowMillis: Long = System.currentTimeMillis()) =
        update { it.copy(balanceCents = cents, balanceDate = today, balanceMillis = nowMillis) }
    fun period(state: AppState, today: LocalDate): BudgetPeriod = Budget.period(state.planned, today)

    /**
     * Положение дел по лимитам. Лимиты сами подстраиваются под деньги: если до зарплаты свободно меньше,
     * чем осталось по лимитам, остатки категорий пропорционально уменьшаются.
     */
    fun progress(state: AppState, today: LocalDate): List<LimitProgress> {
        val period = period(state, today)
        val planned = Budget.plannedByCategory(state.planned, period)
        val progress = Budget.progress(
            state.limits, state.transactions, period, today, planned,
            Budget.habit(state.transactions, today)?.largeCents ?: Long.MAX_VALUE,
            Insights.expectedRest(state.planned, state.transactions, today),
        )
        return Budget.fit(progress, spendable(state, today, progress)).sortedWith(compareByDescending<LimitProgress> { it.status }.thenByDescending { it.spentCents })
    }

    /**
     * Сколько можно потратить до зарплаты сверх регулярных списаний. Если остаток известен — по прогнозу счёта
     * (то же число, что на главном экране); если нет — доход периода минус регулярные списания и уже потраченное.
     */
    fun spendable(state: AppState, today: LocalDate, progress: List<LimitProgress>? = null): Long {
        if (state.balanceDate != null) return forecast(state, today).allowanceUntilIncomeCents
        val period = period(state, today)
        val income = Budget.plannedIncome(state.planned, period)
        if (income <= 0) return Long.MAX_VALUE / 4
        val spent = (progress ?: Budget.progress(state.limits, state.transactions, period, today)).sumOf { it.irregularCents }
        return (income - Budget.plannedByCategory(state.planned, period).values.sum() - spent).coerceAtLeast(0)
    }

    /** Лимит категории на бюджетный период; 0 убирает лимит. */
    fun setLimit(category: Category, cents: Long) = update {
        it.copy(limits = if (cents > 0) it.limits + (category to cents) else it.limits - category)
    }

    /** Заполнить недостающие лимиты по регулярным платежам и истории трат. Заданные вручную не трогаем. */
    fun fillLimits(today: LocalDate) = update { s ->
        val suggested = Budget.suggestLimits(s.planned, s.transactions, period(s, today))
        s.copy(limits = suggested + s.limits)
    }

    /**
     * Пользователь поправил категорию: запоминаем её для получателя и применяем к остальным его операциям,
     * кроме тех, что уже поправлены вручную или привязаны к регулярному платежу.
     */
    fun setCategory(txId: String, category: Category) = update { s ->
        val target = s.transactions.firstOrNull { it.id == txId } ?: return@update s
        val key = Categorizer.payeeKey(target.payee)
        val learned = if (key.isEmpty()) s.learned else s.learned + (key to category)
        val categorizer = Categorizer(learned)
        s.copy(
            learned = learned,
            transactions = s.transactions.map { tx ->
                when {
                    tx.id == txId -> tx.copy(category = category, categorySource = CategorySource.USER, confidence = 1.0)
                    key.isNotEmpty() && Matcher.samePayee(tx.payee, target.payee) -> categorizer.apply(tx)
                    else -> tx
                }
            },
        )
    }

    /**
     * Кого отдать ИИ на определение категории: магазины и организации из оплат картой и списаний по договору.
     * Переводы (там бывают имена людей) и операции без типа сюда не попадают.
     */
    fun unknownPayees(limit: Int = 40): List<UnknownPayee> = state.value.transactions.asSequence()
        .filter { it.isExpense && it.needsReview && (it.type == TxType.CARD || it.type == TxType.DIRECT_DEBIT) }
        .map { UnknownPayee(Categorizer.payeeKey(it.payee), it.payee.substringBefore('/').trim(), it.city) }
        .filter { it.key.isNotEmpty() }
        .distinctBy { it.key }
        .take(limit)
        .toList()

    /**
     * Ответ ИИ: ключ получателя -> категория и уверенность. Уверенные ответы запоминаются для будущих операций;
     * неуверенные остаются подсказкой, и операция по-прежнему ждёт проверки. Возвращает число изменённых операций.
     */
    fun applyAi(answers: Map<String, Pair<Category, Double>>): Int {
        var changed = 0
        update { s ->
            val confident = answers.filterValues { it.second >= Categorizer.REVIEW_THRESHOLD }.mapValues { it.value.first }
            val learned = confident + s.learned
            val categorizer = Categorizer(learned)
            val transactions = s.transactions.map { tx ->
                if (!tx.needsReview || tx.categorySource == CategorySource.USER || tx.categorySource == CategorySource.PLANNED) return@map tx
                val answer = answers[Categorizer.payeeKey(tx.payee)]
                val next = if (answer != null) tx.copy(category = answer.first, categorySource = CategorySource.AI, confidence = answer.second) else categorizer.apply(tx)
                if (next != tx) changed++
                next
            }
            s.copy(learned = learned, transactions = transactions)
        }
        return changed
    }

    fun setAiReport(text: String, today: LocalDate) = update { it.copy(aiReport = text, aiReportDate = today) }
    fun setAiDaily(text: String, today: LocalDate) = update { it.copy(aiDaily = text, aiDailyDate = today) }
    fun setAiDailyOff(off: Boolean) = update { it.copy(aiDailyOff = off) }

    /** Утренний разбор динамики трат; null — истории меньше трёх полных периодов. */
    fun insight(state: AppState, today: LocalDate): DailyInsight? {
        val fixed = Budget.plannedByCategory(state.planned, period(state, today))
        return Insights.daily(state.planned, state.transactions, today, state.limits, if (state.balanceDate != null) forecast(state, today) else null, fixed)
    }

    /**
     * Готовый запрос для любой модели — всегда из данных на эту минуту. [question] задан — запрос со своим
     * вопросом. null — истории пока мало, и сравнивать траты не с чем.
     */
    fun prompt(kind: PromptKind, state: AppState, today: LocalDate, question: String = ""): String? {
        val forecast = if (state.balanceDate != null) forecast(state, today) else null
        val period = period(state, today)
        val insight = insight(state, today)
        if (insight == null) {
            // Без истории остаётся прежний разбор периода — по лимитам и прогнозу.
            if (kind != PromptKind.PERIOD) return null
            return AiReport.buildPrompt(period, forecast(state, today), progress(state, today), Budget.plannedByCategory(state.planned, period), Budget.plannedIncome(state.planned, period))
        }
        return when (kind) {
            PromptKind.DAILY -> AiPrompts.daily(insight, forecast)
            PromptKind.PERIOD -> AiPrompts.period(insight, forecast, Budget.plannedIncome(state.planned, period), Budget.plannedByCategory(state.planned, period).values.sum())
            PromptKind.QUESTION -> AiPrompts.question(insight, forecast, question)
        }
    }

    fun setBuffer(cents: Long) = update { it.copy(bufferCents = cents.coerceAtLeast(0)) }
    fun markSettled(key: String) = update { it.copy(manualSettled = it.manualSettled + key) }

    fun savePlanned(p: Planned) = update { s ->
        val planned = if (s.planned.any { it.id == p.id }) s.planned.map { if (it.id == p.id) p else it } else s.planned + p
        // После привязки прошлых операций видно, платят ли этот платёж сами после зарплаты.
        settle(s.copy(planned = planned, transactions = Ledger.relink(s.transactions, planned, Categorizer(s.learned))))
    }

    fun deletePlanned(id: String) = update { s ->
        val planned = s.planned.filterNot { it.id == id }
        s.copy(planned = planned, transactions = Ledger.relink(s.transactions, planned, Categorizer(s.learned)))
    }

    /**
     * Ручная привязка: операции [txIds] — это оплата платежа [plannedId] на дату [date]. Платёж закрывается целиком,
     * какой бы ни была сумма; прогноз перестаёт его ждать. С [partial] это только часть оплаты: в плане и прогнозе
     * остаётся остаток, который потом закрывают другие операции.
     */
    fun linkToPlanned(txIds: Set<String>, plannedId: String, date: LocalDate, partial: Boolean = false) = update { s ->
        val planned = s.planned.firstOrNull { it.id == plannedId } ?: return@update s
        s.copy(transactions = Ledger.attach(s.transactions, txIds, planned, date, partial))
    }

    /** Снять привязку операций к платежу плана: платёж возвращается в прогноз, если его больше ничто не закрывает. */
    fun unlink(txIds: Set<String>) = update { s ->
        s.copy(transactions = Ledger.detach(s.transactions, txIds, Categorizer(s.learned)))
    }

    fun acceptSuggestion(p: Planned) {
        update { it.copy(suggestions = it.suggestions.filterNot { s -> s.id == p.id }) }
        savePlanned(p)
    }

    fun dismissSuggestion(id: String) = update {
        it.copy(suggestions = it.suggestions.filterNot { s -> s.id == id }, dismissedSuggestions = it.dismissedSuggestions + id)
    }

    /** Импорт выписки Sparkasse (текст уже прочитан в ISO-8859-1). Бросает исключение, если файл не похож на выписку. */
    fun importCsv(text: String): ImportSummary {
        val incoming = CsvParser.parse(text)
        require(incoming.isNotEmpty()) { "В файле не найдено ни одной операции" }
        var summary = ImportSummary(0, 0, 0, 0)
        update { s ->
            val result = Ledger.add(s.transactions, incoming, s.planned, Categorizer(s.learned))
            val history = result.transactions.filter { it.source == TxSource.CSV }
            val found = RecurringDetector.detect(history)
                .filter { !it.ended }
                .map { it.planned }
                .filter { p -> p.id !in s.dismissedSuggestions && s.planned.none { known -> sameItem(known, p) } }
            summary = ImportSummary(result.added, result.merged, result.skipped, found.size)
            settle(s.copy(transactions = result.transactions, suggestions = found))
        }
        return summary
    }

    /**
     * SMS банка: операции попадают в журнал (повторное чтение тех же сообщений ничего не меняет),
     * остаток берётся из самого свежего сообщения, если оно новее ручного ввода.
     */
    fun importSms(messages: List<BankSms>, zone: ZoneId = ZoneId.systemDefault()): SmsSummary {
        val bank = messages.filter { SmsParser.looksLikeBankSms(it.sender, it.body) }.sortedBy { it.timeMillis }
        if (bank.isEmpty()) return SmsSummary(0, 0, 0, 0)
        fun day(sms: BankSms): LocalDate = Instant.ofEpochMilli(sms.timeMillis).atZone(zone).toLocalDate()
        var summary = SmsSummary(bank.size, 0, 0, 0)
        update { s ->
            // Дни, уже покрытые выпиской, сверять по остаткам не нужно: там перечислено всё.
            val covered = s.transactions.filter { it.source == TxSource.CSV && !it.pending }.maxOfOrNull { it.date }
            val incoming = SmsParser.chain(bank.map { it.body to day(it) }, restAfter = covered)
            val known = s.transactions.flatMapTo(HashSet()) { listOfNotNull(it.id, it.altId) }
            val result = Ledger.add(s.transactions, incoming, s.planned, Categorizer(s.learned))
            val incomingIds = incoming.mapTo(HashSet()) { it.id }
            val fresh = result.transactions.filter { it.id in incomingIds && it.id !in known }
            summary = SmsSummary(bank.size, result.added, result.merged, result.skipped, fresh)

            val balanceMillis = if (s.balanceMillis > 0) s.balanceMillis else s.balanceDate?.atStartOfDay(zone)?.toInstant()?.toEpochMilli() ?: 0
            val latest = bank.lastOrNull { sms -> sms.timeMillis >= balanceMillis && SmsParser.parse(sms.body).lastOrNull()?.balanceAfterCents != null }
            val withBalance = if (latest == null) s else s.copy(
                balanceCents = SmsParser.parse(latest.body).last().balanceAfterCents!!,
                balanceDate = day(latest),
                balanceMillis = latest.timeMillis,
            )
            withBalance.copy(
                transactions = result.transactions,
                lastSmsMillis = maxOf(s.lastSmsMillis, bank.last().timeMillis),
                smsDevice = if (s.smsDevice == null || result.added + result.merged > 0) device ?: s.smsDevice else s.smsDevice,
            )
        }
        return summary
    }

    /** Найденный платёж уже есть в плане: тот же получатель и близкая сумма. */
    private fun sameItem(known: Planned, found: Planned): Boolean =
        known.isIncome == found.isIncome && Matcher.samePayee(known.matchPayee, found.matchPayee) &&
            (known.variableAmount || found.variableAmount || abs(known.amountCents - found.amountCents) <= abs(found.amountCents) / 10)

    companion object {
        const val BENEFIT_ID = "benefit"

        /** Пособие заведено заранее: сумму, день и дату первой выплаты можно поправить на вкладке «Платежи». */
        fun defaultBenefit(today: LocalDate) = Planned(
            id = BENEFIT_ID,
            name = "Пособие",
            amountCents = 50_000,
            schedule = Schedule(Period.MONTHLY, today.withDayOfMonth(1).plusMonths(1).minusDays(1), DayShift.NEXT_BUSINESS_DAY),
            category = Category.INCOME,
            // Сумма постоянная: иначе под пособие подошёл бы и Kindergeld от той же Bundesagentur.
            matchPayee = "Bundesagentur fuer Arbeit",
            // До первой выплаты прогноз пособие не ждёт.
            startDate = today,
        )
    }
}
