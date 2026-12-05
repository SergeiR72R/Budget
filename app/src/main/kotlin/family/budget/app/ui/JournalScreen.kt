package family.budget.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import family.budget.app.data.AppState
import family.budget.core.Category
import family.budget.core.CategorySource
import family.budget.core.Ledger
import family.budget.core.Matcher
import family.budget.core.Money
import family.budget.core.PaymentState
import family.budget.core.Planned
import family.budget.core.SmsParser
import family.budget.core.restAfter
import family.budget.core.Transaction
import family.budget.core.TxSource
import java.time.LocalDate
import java.time.YearMonth

private val Amber = Color(0xFFB26A00)

enum class JournalFilter(val title: String) { ALL("Все"), EXPENSES("Списания"), INCOME("Поступления"), REVIEW("Без категории") }

/** Что попадает в журнал при заданных фильтрах. Поиск идёт по названию, описанию платежа, городу, категории и сумме. */
fun journal(transactions: List<Transaction>, filter: JournalFilter, category: Category?, query: String): List<Transaction> {
    val words = query.trim().lowercase().split(Regex("""\s+""")).filter { it.isNotEmpty() }
    return transactions.filter { tx ->
        val kind = when (filter) {
            JournalFilter.ALL -> true
            JournalFilter.EXPENSES -> tx.isExpense
            JournalFilter.INCOME -> !tx.isExpense
            JournalFilter.REVIEW -> tx.isExpense && tx.needsReview
        }
        kind && (category == null || shownCategory(tx) == category) && (words.isEmpty() || haystack(tx).let { text -> words.all { it in text } })
    }
}

/** Операция без категории считается расходом «Прочее» или доходом — так же, как в бюджете. */
private fun shownCategory(tx: Transaction): Category = tx.category ?: if (tx.isExpense) Category.OTHER else Category.INCOME

private fun haystack(tx: Transaction): String =
    listOf(tx.payee, tx.purpose, tx.city, tx.category?.title.orEmpty(), tx.type.title, Money.format(tx.amountCents), "%.2f".format(tx.amountCents / 100.0))
        .joinToString(" ").lowercase()

/** У оплат картой банк пишет в назначении только служебную метку времени — вместо неё показываем тип операции. */
private val TIMESTAMP = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}[:.]\d{2}.*""")

fun description(tx: Transaction): String = tx.purpose.trim().takeIf { it.isNotEmpty() && !TIMESTAMP.matches(it) } ?: tx.type.title

/** «1 операция», «2 операции», «5 операций». */
fun operations(n: Int): String = "$n " + when {
    n % 100 in 11..14 -> "операций"
    n % 10 == 1 -> "операция"
    n % 10 in 2..4 -> "операции"
    else -> "операций"
}

/**
 * Журнал: все поступления и списания с категорией и описанием платежа, по месяцам, с поиском и фильтрами.
 * Здесь же операции привязываются к запланированному платежу: одна — из карточки, несколько — через выбор галочками.
 */
@Composable
fun JournalScreen(
    state: AppState, today: LocalDate, padding: PaddingValues, onBack: () -> Unit, onSetCategory: (String, Category) -> Unit,
    onLink: (Set<String>, String, LocalDate, Boolean) -> Unit = { _, _, _, _ -> }, onUnlink: (Set<String>) -> Unit = {},
) {
    var filter by rememberSaveable { mutableStateOf(JournalFilter.ALL) }
    var category by rememberSaveable { mutableStateOf<Category?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    // Выбор нескольких операций, чтобы закрыть ими один запланированный платёж.
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var linking by rememberSaveable { mutableStateOf(false) }

    val open = openId?.let { id -> state.transactions.firstOrNull { it.id == id } }
    val chosen = if (open != null) listOf(open) else state.transactions.filter { it.id in selected }
    if (linking && chosen.isNotEmpty()) {
        PaymentPicker(chosen, state, padding, onDismiss = { linking = false }) { match, partial ->
            onLink(chosen.mapTo(HashSet()) { it.id }, match.planned.id, match.nominalDate, partial)
            linking = false
            selecting = false
            selected = emptyList()
        }
        return
    }
    if (open != null && picking) {
        CategoryChooser(open, padding, onDismiss = { picking = false }) { onSetCategory(open.id, it); picking = false }
        return
    }
    if (open != null) {
        OperationDetails(
            open, state, padding, onBack = { openId = null }, onChangeCategory = { picking = true },
            onLink = { linking = true }, onUnlink = { onUnlink(setOf(open.id)) },
            onClose = { owner, date -> onLink(setOf(open.id), owner.id, date, false) },
        )
        return
    }
    BackHandler { if (selecting) { selecting = false; selected = emptyList() } else onBack() }

    val list = remember(state.transactions, filter, category, query) { journal(state.transactions, filter, category, query) }
    val months = remember(list) { list.groupBy { YearMonth.from(it.date) }.toList() }
    val plannedNames = remember(state.planned) { state.planned.associate { it.id to it.name } }
    val muted = MaterialTheme.colorScheme.outline

    Column(Modifier.padding(padding)) {
    LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
        item {
            Text("Операции", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp))
            Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                JournalFilter.entries.forEach { f ->
                    FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f.title) })
                }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                label = { Text("Поиск: магазин, описание, сумма") }, modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onBack) { Text("Назад") }
                Picker("Категория", category, listOf<Category?>(null) + Category.entries, { it?.title ?: "все" }, Modifier.weight(1f)) { category = it }
            }
            if (selecting) {
                Text(
                    "Отметьте операции, которыми оплачен запланированный платёж, и нажмите «Привязать к платежу» внизу.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp),
                )
            } else {
                OutlinedButton(onClick = { selecting = true }, modifier = Modifier.padding(bottom = 8.dp)) { Text("Привязать операции к платежу") }
            }
            val spent = list.filter { it.isExpense }.sumOf { it.amountCents }
            val received = list.filter { !it.isExpense }.sumOf { it.amountCents }
            Text(
                if (list.isEmpty()) "Ничего не найдено." else "Операций: ${list.size} · списания ${Money.format(spent)} · поступления ${Money.format(received, withSign = true)}",
                style = MaterialTheme.typography.bodySmall, color = muted,
            )
        }
        months.forEach { (month, operations) ->
            item(key = "month-$month") {
                Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                    Text(month.atDay(1).format(monthYear).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
                    Text(Money.format(operations.sumOf { it.amountCents }, withSign = true), style = MaterialTheme.typography.bodyMedium, color = muted)
                }
                HorizontalDivider()
            }
            items(operations, key = { it.id }) { tx ->
                val toggle = { selected = if (tx.id in selected) selected - tx.id else selected + tx.id }
                Row(
                    Modifier.fillMaxWidth()
                        .combinedClickable(
                            onClick = { if (selecting) toggle() else openId = tx.id },
                            // Долгое нажатие сразу начинает выбор с этой операции.
                            onLongClick = { if (!selecting) { selecting = true; selected = listOf(tx.id) } },
                        )
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (selecting) Checkbox(checked = tx.id in selected, onCheckedChange = { toggle() })
                    CategoryBadge(tx.category)
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(tx.payee.substringBefore('/').ifBlank { "Без названия" }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${tx.date.relative(today)} · ${tx.category?.title ?: "категория не определена"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (tx.isExpense && tx.needsReview) Amber else muted,
                        )
                        // Описание платежа: назначение из выписки; у операций только из SMS его нет — показываем тип.
                        Text(
                            description(tx),
                            style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        plannedNames[tx.plannedId]?.let { name ->
                            Text(
                                (if (tx.partial) "Часть оплаты платежа «" else if (tx.isExpense) "Оплата платежа «" else "Поступление по плану «") + name + "»",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Text(
                        Money.format(tx.amountCents, withSign = true),
                        style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                        color = if (tx.isExpense) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    )
                }
                HorizontalDivider()
            }
        }
        item { Text("", Modifier.padding(bottom = 16.dp)) }
    }
    if (selecting) {
        Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    if (chosen.isEmpty()) "Ничего не выбрано" else "Выбрано: ${operations(chosen.size)} на ${Money.format(chosen.sumOf { it.amountCents }, withSign = true)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { linking = true }, enabled = chosen.isNotEmpty()) { Text("Привязать к платежу") }
                    OutlinedButton(onClick = { selecting = false; selected = emptyList() }) { Text("Отмена") }
                }
            }
        }
    }
    }
}

/**
 * Выбор платежа плана, который оплачивают операции [chosen], и способа: закрыть платёж целиком (сумма не сверяется)
 * или засчитать как часть оплаты — тогда остаток продолжает ждать в плане. Уже закрытые платежи тоже показаны.
 */
@Composable
private fun PaymentPicker(chosen: List<Transaction>, state: AppState, padding: PaddingValues, onDismiss: () -> Unit, onPick: (Matcher.PlannedMatch, Boolean) -> Unit) {
    val muted = MaterialTheme.colorScheme.outline
    val total = chosen.sumOf { it.amountCents }
    val ids = chosen.mapTo(HashSet()) { it.id }
    val options = remember(state.planned, chosen) { Matcher.openOccurrences(state.planned, income = total > 0, around = chosen.maxOf { it.date }) }
    // Как каждый платёж уже оплачен другими операциями.
    val others = remember(state.transactions, ids) { state.transactions.filter { it.id !in ids } }
    fun paymentOf(match: Matcher.PlannedMatch) = Ledger.payment(others, match.planned, match.nominalDate, state.manualSettled)
    val (once, regular) = options.partition { it.planned.isOneTime }

    var pickedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val picked = options.firstOrNull { it.key == pickedKey }
    if (picked != null) {
        PaymentMode(chosen, picked, paymentOf(picked), padding, onBack = { pickedKey = null }) { partial -> onPick(picked, partial) }
        return
    }
    BackHandler(onBack = onDismiss)

    LazyColumn(Modifier.padding(padding).padding(horizontal = 16.dp)) {
        item {
            Text("К какому платежу привязать?", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp))
            Text(
                "${operations(chosen.size).replaceFirstChar { it.uppercase() }} на ${Money.format(total, withSign = true)}: " +
                    chosen.joinToString { it.payee.substringBefore('/').ifBlank { "без названия" } },
                style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp), maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
            Text(
                "Выберите платёж — дальше можно закрыть его полностью или засчитать ${if (chosen.size > 1) "операции" else "операцию"} как часть оплаты.",
                style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(top = 4.dp),
            )
            OutlinedButton(onClick = onDismiss, modifier = Modifier.padding(vertical = 8.dp)) { Text("Отмена") }
            if (options.isEmpty()) {
                Text(
                    "В плане нет подходящих платежей. Добавьте разовый платёж на вкладке «Платежи» и вернитесь сюда.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        listOf("Разовые платежи" to once, "Регулярные платежи — ближайшие даты" to regular).forEach { (title, matches) ->
            if (matches.isEmpty()) return@forEach
            item(key = title) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                HorizontalDivider()
            }
            items(matches, key = { it.key }) { match ->
                val p = match.planned
                val pay = paymentOf(match)
                Row(Modifier.fillMaxWidth().combinedClickable(onClick = { pickedKey = match.key }).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CategoryBadge(p.category)
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(match.nominalDate.format(fullDate) + if (p.isOneTime) " · один раз" else " · ${p.schedule.period.title}", style = MaterialTheme.typography.bodySmall, color = muted)
                        if (pay.linked.isNotEmpty()) {
                            Text(
                                if (pay.closed) "уже закрыт: ${operations(pay.linked.size)} на ${Money.format(pay.paidCents, withSign = true)}"
                                else "внесено ${Money.format(pay.paidCents, withSign = true)}, осталось ${Money.format(pay.restCents, withSign = true)}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Text((if (p.variableAmount) "≈ " else "") + Money.format(p.amountCents, withSign = true), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                }
                HorizontalDivider()
            }
        }
        item { Text("", Modifier.padding(bottom = 16.dp)) }
    }
}

/**
 * Второй шаг привязки: закрыть платёж [match] операциями [chosen] целиком или засчитать их как часть оплаты.
 * [before] — как платёж уже оплачен другими операциями.
 */
@Composable
private fun PaymentMode(
    chosen: List<Transaction>, match: Matcher.PlannedMatch, before: PaymentState, padding: PaddingValues,
    onBack: () -> Unit, onChoose: (partial: Boolean) -> Unit,
) {
    BackHandler(onBack = onBack)
    val muted = MaterialTheme.colorScheme.outline
    val p = match.planned
    val total = chosen.sumOf { it.amountCents }
    // Что останется в плане, если засчитать выбранное как часть оплаты.
    val rest = if (before.closed) 0 else p.restAfter(before.paidCents + total)
    Column(Modifier.padding(padding).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(p.name, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp))
        Text("${match.nominalDate.format(fullDate)} · по плану ${Money.format(p.amountCents, withSign = true)}", style = MaterialTheme.typography.bodyLarge)
        if (before.linked.isNotEmpty()) {
            Text(
                (if (before.closed) "Уже закрыт: " else "Уже внесено: ") + "${Money.format(before.paidCents, withSign = true)} (${operations(before.linked.size)})",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text("Выбрано: ${operations(chosen.size)} на ${Money.format(total, withSign = true)}", style = MaterialTheme.typography.bodyMedium)

        Card(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = { onChoose(false) }) { Text("Закрыть платёж полностью") }
                Text(
                    "Больше по нему платить не нужно, даже если сумма отличается от плана. " +
                        "Прогноз перестанет ${if (p.isIncome) "его ждать" else "откладывать на него деньги"}.",
                    style = MaterialTheme.typography.bodySmall, color = muted,
                )
            }
        }
        if (rest != 0L) {
            Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(onClick = { onChoose(true) }) { Text("Это часть оплаты") }
                    Text("В плане останется ${Money.format(rest, withSign = true)}", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Прогноз продолжит ${if (p.isIncome) "ждать остаток" else "держать деньги на остаток"} до ${match.nominalDate.format(fullDate)}. " +
                            "Позже его можно закрыть другими операциями.",
                        style = MaterialTheme.typography.bodySmall, color = muted,
                    )
                }
            }
        } else if (!before.closed) {
            Text("Вместе с уже внесённым это покрывает план целиком.", style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(top = 8.dp))
        }
        OutlinedButton(onClick = onBack, modifier = Modifier.padding(vertical = 12.dp)) { Text("Назад") }
    }
}

/** Всё, что известно об одной операции. */
@Composable
private fun OperationDetails(
    tx: Transaction, state: AppState, padding: PaddingValues, onBack: () -> Unit, onChangeCategory: () -> Unit,
    onLink: () -> Unit, onUnlink: () -> Unit, onClose: (Planned, LocalDate) -> Unit,
) {
    BackHandler(onBack = onBack)
    val muted = MaterialTheme.colorScheme.outline
    Column(Modifier.padding(padding).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(if (tx.isExpense) "Списание" else "Поступление", style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(top = 16.dp))
        Text(
            Money.format(tx.amountCents, withSign = true), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold,
            color = if (tx.isExpense) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
        )
        Text(tx.payee.substringBefore('/').ifBlank { "Без названия" }, style = MaterialTheme.typography.titleLarge)
        if (tx.pending && tx.altId == null) Text("Предварительная операция: банк её ещё не провёл.", style = MaterialTheme.typography.bodySmall, color = Amber)
        if (SmsParser.isRest(tx)) {
            Text(
                "Банк перечислил в SMS не все операции («...»). Это разница между остатками в двух сообщениях подряд — сумма того, что в них не названо. После загрузки выписки строка заменится настоящими операциями.",
                style = MaterialTheme.typography.bodySmall, color = muted,
            )
        }

        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            CategoryBadge(tx.category)
            Column {
                Text(tx.category?.title ?: "Категория не определена", style = MaterialTheme.typography.bodyLarge)
                Text(
                    when (tx.categorySource) {
                        CategorySource.USER -> "выбрана вручную"
                        CategorySource.LEARNED -> "по запомненному получателю"
                        CategorySource.RULE_PAYEE, CategorySource.RULE_PURPOSE -> "определена по названию или описанию"
                        CategorySource.TYPE -> "определена по типу операции"
                        CategorySource.PLANNED -> "по запланированному платежу"
                        CategorySource.AI -> "определил ИИ" + if (tx.needsReview) " — не уверен, проверьте" else ""
                        CategorySource.NONE -> "выберите, и приложение запомнит получателя"
                    },
                    style = MaterialTheme.typography.bodySmall, color = if (tx.isExpense && tx.needsReview) Amber else muted,
                )
            }
        }
        Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onChangeCategory) { Text("Изменить категорию") }
            OutlinedButton(onClick = onBack) { Text("Назад") }
        }
        PlannedLink(tx, state, onLink, onUnlink, onClose)

        Field("Описание платежа", tx.purpose.ifBlank { "Банк не передал описание" + if (tx.source == TxSource.SMS) " — оно появится после импорта выписки" else "" })
        Field("Дата", tx.date.format(fullDate))
        tx.purchaseDate?.takeIf { it != tx.date }?.let { Field("Дата покупки", it.format(fullDate)) }
        Field("Тип операции", tx.type.title)
        Field(if (tx.isExpense) "Получатель" else "Отправитель", tx.payee.ifBlank { "—" })
        if (tx.city.isNotBlank()) Field("Город", tx.city)
        tx.balanceAfterCents?.let { Field("Остаток после операции", Money.format(it)) }
        Field(
            "Откуда данные",
            when {
                tx.altId != null -> "SMS банка и выписка"
                tx.source == TxSource.SMS -> "SMS банка"
                tx.source == TxSource.CSV -> "Выписка"
                else -> "Введено вручную"
            },
        )
        Text("", Modifier.padding(bottom = 16.dp))
    }
}

/** Какой платёж плана закрывает операция — или кнопка, чтобы указать его вручную. */
@Composable
private fun PlannedLink(tx: Transaction, state: AppState, onLink: () -> Unit, onUnlink: () -> Unit, onClose: (Planned, LocalDate) -> Unit) {
    val owner: Planned? = state.planned.firstOrNull { it.id == tx.plannedId }
    val date = tx.plannedDate
    if (owner == null || date == null) {
        OutlinedButton(onClick = onLink, modifier = Modifier.padding(bottom = 8.dp)) { Text("Привязать к запланированному платежу") }
        return
    }
    val pay = Ledger.payment(state.transactions, owner, date, state.manualSettled)
    val plan = Money.format(owner.amountCents, withSign = true)
    Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                if (pay.partlyPaid) "Часть оплаты запланированного платежа" else if (tx.isExpense) "Оплата запланированного платежа" else "Поступление по плану",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
            )
            Text("${owner.name} · ${date.format(fullDate)}", style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    pay.partlyPaid -> "Внесено ${Money.format(pay.paidCents, withSign = true)} из $plan (${operations(pay.linked.size)}). В плане остаётся ${Money.format(pay.restCents, withSign = true)}."
                    pay.linked.size > 1 -> "Платёж закрыт полностью: ${operations(pay.linked.size)} на ${Money.format(pay.paidCents, withSign = true)}, по плану $plan."
                    else -> "Платёж закрыт этой операцией, по плану $plan."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (pay.partlyPaid) {
                Button(onClick = { onClose(owner, date) }, modifier = Modifier.padding(top = 4.dp)) { Text("Остаток не нужен — закрыть платёж") }
            }
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onUnlink) { Text("Отвязать") }
                OutlinedButton(onClick = onLink) { Text("Изменить") }
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
    HorizontalDivider()
}
