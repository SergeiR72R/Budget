package family.budget.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** Сопоставление фактических операций с планом и склейка SMS с выпиской. */
object Matcher {
    const val DATE_WINDOW_DAYS = 6L

    data class PlannedMatch(val planned: Planned, val nominalDate: LocalDate) {
        val key: String get() = ForecastEngine.key(planned.id, nominalDate)
    }

    /** Названия совпадают, если одно — начало другого (SMS обрезает до 9 символов) либо совпадают ключи. */
    fun samePayee(a: String, b: String): Boolean {
        val ka = Categorizer.payeeKey(a)
        val kb = Categorizer.payeeKey(b)
        if (ka.isEmpty() || kb.isEmpty()) return false
        if (ka == kb) return true
        val ra = a.uppercase().filter { it.isLetterOrDigit() }
        val rb = b.uppercase().filter { it.isLetterOrDigit() }
        val n = minOf(ra.length, rb.length)
        return n >= 5 && ra.take(n) == rb.take(n)
    }

    /**
     * Какому плановому платежу соответствует операция. Сумма: ±3 % (минимум 50 центов) для постоянных,
     * от −60 % до +150 % для плавающих. Поступление от того же плательщика узнаём при отклонении до 25 %:
     * зарплата меняется из-за премий и больничных, и неузнанная зарплата ожидалась бы в прогнозе второй раз.
     * Платёж, который делают вручную с зарплаты, узнаём при отклонении до 10 %: сумму перевода иногда меняют.
     * Дата: ближайшее несостоявшееся повторение в окне ±6 дней.
     */
    fun matchPlanned(tx: Transaction, planned: List<Planned>, settled: Set<String> = emptySet()): PlannedMatch? {
        val date = tx.purchaseDate ?: tx.date
        return planned.asSequence()
            // У разового платежа название в банке заранее неизвестно — его узнаём по точной сумме и дате.
            .filter { it.active && (it.amountCents > 0) == (tx.amountCents > 0) && (samePayee(tx.payee, it.matchPayee) || (it.isOneTime && !it.variableAmount)) }
            .filter { p ->
                val expected = abs(p.amountCents)
                val actual = abs(tx.amountCents)
                if (p.variableAmount) actual * 10 in expected * 4..expected * 25
                else abs(actual - expected) <= maxOf(expected * (if (!samePayee(tx.payee, p.matchPayee)) 3 else if (p.isIncome) 25 else if (p.afterIncome == true) 10 else 3) / 100, 50)
            }
            .flatMap { p ->
                // Сдвиг на банковский день здесь не нужен: ищем по номинальным датам с запасом.
                p.copy(schedule = p.schedule.copy(shift = DayShift.NONE))
                    .occurrences(date.minusDays(DATE_WINDOW_DAYS), date.plusDays(DATE_WINDOW_DAYS))
                    .map { PlannedMatch(p, it) }
            }
            .filter { it.key !in settled }
            // Совпадение по названию надёжнее совпадения только по сумме.
            .minWithOrNull(compareBy<PlannedMatch> { !samePayee(tx.payee, it.planned.matchPayee) }.thenBy { abs(ChronoUnit.DAYS.between(it.nominalDate, date)) })
    }

    /**
     * Платежи плана, к которым можно привязать операцию вручную: повторения регулярных платежей за [days] дней
     * до и после [around] и все разовые платежи в пределах года (их часто оплачивают частями задолго до срока).
     * Ближайшие — первыми. Даты номинальные, как в [matchPlanned].
     */
    fun openOccurrences(planned: List<Planned>, income: Boolean, around: LocalDate, days: Long = 40): List<PlannedMatch> =
        planned.asSequence()
            .filter { it.active && it.isIncome == income }
            .flatMap { p ->
                val window = if (p.isOneTime) 366 else days
                p.copy(schedule = p.schedule.copy(shift = DayShift.NONE))
                    .occurrences(around.minusDays(window), around.plusDays(window))
                    .map { PlannedMatch(p, it) }
            }
            .sortedBy { abs(ChronoUnit.DAYS.between(it.nominalDate, around)) }
            .toList()

    /**
     * Та же операция из другого источника: SMS пришла сразу, строка выписки — через несколько дней.
     * Название в SMS может быть платёжным процессором («PAYONE Gm.»), поэтому при точном совпадении
     * суммы и близкой дате название не обязано совпадать — достаточно, чтобы кандидат был единственным
     * или единственным ближайшим по дате.
     * Строка, уже склеенная с операцией из другого источника, второй раз не склеивается: иначе две покупки
     * на одну сумму в одном магазине (подписка, повторный заказ) превратились бы в одну.
     */
    fun findDuplicate(incoming: Transaction, existing: List<Transaction>): Transaction? {
        val candidates = existing.filter { e ->
            e.source != incoming.source && e.altId == null && e.amountCents == incoming.amountCents &&
                abs(ChronoUnit.DAYS.between(e.date, incoming.date)) <= 5
        }
        fun distance(e: Transaction) = abs(ChronoUnit.DAYS.between(e.date, incoming.date))
        // Из нескольких подходящих берём ближайшую по дате: в один день на ту же сумму — почти наверняка она.
        return candidates.filter { samePayee(it.payee, incoming.payee) }.minByOrNull(::distance)
            ?: candidates.singleOrNull()
            ?: candidates.groupBy(::distance).minByOrNull { it.key }?.value?.singleOrNull()
    }

    /**
     * Склейка: от выписки берём полное название, назначение и тип; от SMS — остаток. Правку пользователя не трогаем.
     * Предварительная строка выписки стоит на дне покупки, а SMS приходит, когда банк провёл списание: операция
     * встаёт на день списания, а день покупки сохраняется отдельно.
     */
    fun merge(a: Transaction, b: Transaction): Transaction {
        val csv = if (a.source == TxSource.CSV) a else b
        val other = if (csv === a) b else a
        val userEdited = listOf(a, b).firstOrNull { it.categorySource == CategorySource.USER }
        val booked = csv.pending && other.date > csv.date
        return csv.copy(
            id = other.id,
            altId = csv.id,
            date = if (booked) other.date else csv.date,
            // У склеенной предварительной строки день покупки записан всегда — по нему видно, что склейка новая.
            purchaseDate = csv.purchaseDate ?: if (csv.pending) csv.date else null,
            balanceAfterCents = other.balanceAfterCents ?: csv.balanceAfterCents,
            category = userEdited?.category ?: csv.category ?: other.category,
            categorySource = userEdited?.categorySource ?: if (csv.category != null) csv.categorySource else other.categorySource,
            confidence = userEdited?.confidence ?: if (csv.category != null) csv.confidence else other.confidence,
            plannedId = csv.plannedId ?: other.plannedId,
            plannedDate = if (csv.plannedId != null) csv.plannedDate else other.plannedDate,
            noAutoLink = a.noAutoLink || b.noAutoLink,
            partial = if (csv.plannedId != null) csv.partial else other.partial,
        )
    }
}
