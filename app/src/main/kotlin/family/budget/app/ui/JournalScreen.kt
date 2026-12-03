package family.budget.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import family.budget.core.Money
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

/** Журнал: все поступления и списания с категорией и описанием платежа, по месяцам, с поиском и фильтрами. */
@Composable
fun JournalScreen(state: AppState, today: LocalDate, padding: PaddingValues, onBack: () -> Unit, onSetCategory: (String, Category) -> Unit) {
    var filter by rememberSaveable { mutableStateOf(JournalFilter.ALL) }
    var category by rememberSaveable { mutableStateOf<Category?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }

    val open = openId?.let { id -> state.transactions.firstOrNull { it.id == id } }
    if (open != null && picking) {
        CategoryChooser(open, padding, onDismiss = { picking = false }) { onSetCategory(open.id, it); picking = false }
        return
    }
    if (open != null) {
        OperationDetails(open, state, padding, onBack = { openId = null }, onChangeCategory = { picking = true })
        return
    }
    BackHandler(onBack = onBack)

    val list = remember(state.transactions, filter, category, query) { journal(state.transactions, filter, category, query) }
    val months = remember(list) { list.groupBy { YearMonth.from(it.date) }.toList() }
    val muted = MaterialTheme.colorScheme.outline

    LazyColumn(Modifier.padding(padding).padding(horizontal = 16.dp)) {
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
                Row(Modifier.fillMaxWidth().clickable { openId = tx.id }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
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
}

/** Всё, что известно об одной операции. */
@Composable
private fun OperationDetails(tx: Transaction, state: AppState, padding: PaddingValues, onBack: () -> Unit, onChangeCategory: () -> Unit) {
    BackHandler(onBack = onBack)
    val muted = MaterialTheme.colorScheme.outline
    Column(Modifier.padding(padding).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(if (tx.isExpense) "Списание" else "Поступление", style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(top = 16.dp))
        Text(
            Money.format(tx.amountCents, withSign = true), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold,
            color = if (tx.isExpense) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
        )
        Text(tx.payee.substringBefore('/').ifBlank { "Без названия" }, style = MaterialTheme.typography.titleLarge)
        if (tx.pending) Text("Предварительная операция: банк её ещё не провёл.", style = MaterialTheme.typography.bodySmall, color = Amber)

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
                        CategorySource.PLANNED -> "по регулярному платежу"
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

        Field("Описание платежа", tx.purpose.ifBlank { "Банк не передал описание" + if (tx.source == TxSource.SMS) " — оно появится после импорта выписки" else "" })
        Field("Дата", tx.date.format(fullDate))
        tx.purchaseDate?.takeIf { it != tx.date }?.let { Field("Дата покупки", it.format(fullDate)) }
        Field("Тип операции", tx.type.title)
        Field(if (tx.isExpense) "Получатель" else "Отправитель", tx.payee.ifBlank { "—" })
        if (tx.city.isNotBlank()) Field("Город", tx.city)
        state.planned.firstOrNull { it.id == tx.plannedId }?.let { Field("Регулярный платёж", it.name) }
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

@Composable
private fun Field(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
    HorizontalDivider()
}
