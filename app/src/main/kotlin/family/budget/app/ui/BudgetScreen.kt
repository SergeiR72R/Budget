package family.budget.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import family.budget.app.data.AppState
import family.budget.core.Budget
import family.budget.core.BudgetPeriod
import family.budget.core.Category
import family.budget.core.DailyInsight
import family.budget.core.Pace
import family.budget.core.PaceLevel
import family.budget.core.Ledger
import family.budget.core.LimitProgress
import family.budget.core.LimitStatus
import family.budget.core.Money
import family.budget.core.Transaction
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private val Amber = Color(0xFFB26A00)

/** Что открыто поверх списка лимитов. */
private enum class Sheet { NONE, CATEGORY, ALL, REVIEW }

/**
 * Лимиты по категориям за период «от зарплаты до зарплаты». Пересчитываются при каждой новой операции,
 * поэтому всегда показывают текущее положение дел.
 */
@Composable
fun BudgetScreen(
    state: AppState,
    period: BudgetPeriod,
    progress: List<LimitProgress>,
    today: LocalDate,
    padding: PaddingValues,
    onSetLimit: (Category, Long) -> Unit,
    onFillLimits: () -> Unit,
    onSetCategory: (String, Category) -> Unit,
    /** Сколько можно потратить до зарплаты сверх регулярных списаний; null — показывать нечего. */
    spendableCents: Long? = null,
    onOpenJournal: () -> Unit = {},
    /** Сравнение с обычными тратами к этому дню; null — истории пока мало. */
    insight: DailyInsight? = null,
    onOpenDynamics: () -> Unit = {},
) {
    var sheet by rememberSaveable { mutableStateOf(Sheet.NONE) }
    var category by rememberSaveable { mutableStateOf(Category.OTHER) }
    var editLimit by rememberSaveable { mutableStateOf(false) }
    var pickFor by rememberSaveable { mutableStateOf<String?>(null) }

    val inPeriod = state.transactions.filter { it.date in period }
    val review = inPeriod.filter { it.isExpense && it.needsReview }
    val planned = Budget.plannedByCategory(state.planned, period)

    pickFor?.let { id ->
        val tx = state.transactions.firstOrNull { it.id == id }
        if (tx != null) {
            CategoryChooser(tx, padding, onDismiss = { pickFor = null }) { onSetCategory(id, it); pickFor = null }
            return
        }
    }
    if (editLimit) {
        AmountEditor(
            "Лимит: ${category.title}", state.limits[category], padding,
            hint = planned[category]?.let { "Из них регулярные списания: ${Money.format(it)}. 0 — убрать лимит." } ?: "На период от зарплаты до зарплаты. 0 — убрать лимит.",
            onDismiss = { editLimit = false },
        ) { onSetLimit(category, it); editLimit = false }
        return
    }
    if (sheet != Sheet.NONE) {
        BackHandler { sheet = Sheet.NONE }
        val (title, list) = when (sheet) {
            Sheet.CATEGORY -> category.title to inPeriod.filter { (it.category ?: if (it.isExpense) Category.OTHER else Category.INCOME) == category }
            Sheet.REVIEW -> "Без категории" to review
            else -> "Операции периода" to inPeriod
        }
        Operations(
            title, list, today, padding,
            limitLine = if (sheet == Sheet.CATEGORY) state.limits[category]?.let { "Лимит ${Money.format(it)}" } ?: "Лимит не задан" else null,
            onEditLimit = { editLimit = true },
            onBack = { sheet = Sheet.NONE },
            onPick = { pickFor = it.id },
        )
        return
    }

    val withLimit = progress.filter { it.limitCents > 0 }
    val withoutLimit = progress.filter { it.limitCents == 0L && it.spentCents > 0 }
    // Кнопка заполнения нужна, только пока по истории и регулярным платежам есть что добавить.
    val canFill = Budget.suggestLimits(state.planned, state.transactions, period).keys.any { it !in state.limits }
    // Регулярные списания, которые в этом периоде ещё впереди: эта часть лимита уже «занята».
    val ahead = if (today < period.endExclusive) {
        Budget.plannedByCategory(state.planned, BudgetPeriod(today, period.endExclusive), Ledger.settledKeys(state.transactions) + state.manualSettled)
    } else emptyMap()
    val daysLeft = ChronoUnit.DAYS.between(today, period.endExclusive).coerceAtLeast(0)

    LazyColumn(Modifier.padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Бюджет", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp))
            Text(
                "${period.start.format(dayMonth)} – ${period.endExclusive.minusDays(1).format(dayMonth)} · до зарплаты $daysLeft дн.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline,
            )
        }
        item {
            val spent = progress.sumOf { it.spentCents }
            val limit = withLimit.sumOf { it.limitCents }
            val income = Budget.plannedIncome(state.planned, period)
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    AmountRow("Потрачено за период", spent, bold = true)
                    if (income > 0) AmountRow("Доходы за период", income)
                    if (spendableCents != null) AmountRow("Можно потратить до зарплаты", spendableCents, bold = true)
                    val freeLeft = withLimit.sumOf { it.freeLeftCents }
                    val note = when {
                        limit == 0L -> null
                        withLimit.any { it.reduced } -> "Лимиты подстроены под эту сумму: остатки по категориям уменьшены, чтобы не уйти в минус. Когда денег станет больше, лимиты вернутся к заданным."
                        spendableCents != null && spendableCents > freeLeft -> "Лимиты в эту сумму укладываются, сверх них останется ${Money.format(spendableCents - freeLeft)}."
                        else -> null
                    }
                    if (note != null) Text(note, color = MaterialTheme.colorScheme.outline, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (review.isNotEmpty()) {
            item {
                Card(Modifier.fillMaxWidth().clickable { sheet = Sheet.REVIEW }) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Без категории: ${review.size}", style = MaterialTheme.typography.titleSmall)
                        Text("Нажмите, чтобы разобрать — приложение запомнит получателя.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (progress.isEmpty()) {
            item { Text("Пока нет ни трат, ни лимитов. Импортируйте выписку или подключите SMS — категории появятся сами.", color = MaterialTheme.colorScheme.outline) }
        }
        if (canFill) {
            item { Button(onClick = onFillLimits) { Text("Заполнить лимиты по истории") } }
        }
        val usual = insight?.takeIf { !it.closed }?.categories.orEmpty().associateBy { it.category }
        if (insight != null) {
            item {
                Card(Modifier.fillMaxWidth().clickable(onClick = onOpenDynamics)) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Динамика трат: ${insight.headline.replaceFirstChar { it.lowercase() }}", style = MaterialTheme.typography.titleSmall)
                        Text("Нажмите, чтобы сравнить этот период с обычным — в целом и по категориям.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        items(withLimit, key = { it.category.name }) { p -> LimitRow(p, ahead[p.category] ?: 0, usual[p.category]?.pace) { category = p.category; sheet = Sheet.CATEGORY } }
        if (withoutLimit.isNotEmpty()) {
            item { Text("Без лимита", style = MaterialTheme.typography.titleMedium) }
            items(withoutLimit, key = { "free-" + it.category.name }) { p -> LimitRow(p, 0, usual[p.category]?.pace) { category = p.category; sheet = Sheet.CATEGORY } }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { sheet = Sheet.ALL }) { Text("Операции периода") }
                OutlinedButton(onClick = onOpenJournal) { Text("Весь журнал") }
            }
        }
        item { AiReportCard(state, Modifier.padding(bottom = 16.dp)) }
    }
}

@Composable
private fun LimitRow(p: LimitProgress, aheadCents: Long, usual: Pace?, onClick: () -> Unit) {
    val hasLimit = p.limitCents > 0
    val color = when {
        !hasLimit -> MaterialTheme.colorScheme.outline
        p.status == LimitStatus.OVER -> MaterialTheme.colorScheme.error
        p.status == LimitStatus.WARNING -> Amber
        else -> MaterialTheme.colorScheme.primary
    }
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${p.category.emoji}  ${p.category.title}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(if (hasLimit) "${Money.format(p.spentCents)} из ${Money.format(p.limitCents)}" else Money.format(p.spentCents), style = MaterialTheme.typography.bodyLarge)
        }
        if (hasLimit) {
            LinearProgressIndicator(
                progress = { (p.spentCents.toFloat() / p.limitCents).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                color = color,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                drawStopIndicator = {},
            )
            val note = when {
                p.status == LimitStatus.OVER -> "Перерасход ${Money.format(-p.remainingCents)}"
                // Свободные деньги кончились: лимит сжался до уже потраченного.
                p.reduced && p.remainingCents <= 0 -> "Свободных денег до зарплаты нет — траты лучше отложить"
                !p.reduced && p.status == LimitStatus.WARNING && p.projectedCents > p.limitCents -> "Осталось ${Money.format(p.remainingCents)} · по прогнозу выйдет ${Money.format(p.projectedCents)}"
                aheadCents > 0 -> "Осталось ${Money.format(p.remainingCents)} · впереди регулярные списания ${Money.format(aheadCents)}"
                else -> "Осталось ${Money.format(p.remainingCents)} · ${Money.format(p.perDayLeftCents)} в день"
                // Лимит, заданный в настройках, больше того, что сейчас позволяют деньги: показываем оба, чтобы было видно, откуда цифра.
            } + if (p.reduced) " · ваш лимит ${Money.format(p.plannedLimitCents)} временно урезан" else ""
            Text(note, style = MaterialTheme.typography.bodySmall, color = color)
        } else {
            Text("Лимит не задан — нажмите, чтобы задать", style = MaterialTheme.typography.bodySmall, color = color)
        }
        // Свободные траты категории против обычных к этому дню периода — без платежей плана и крупных покупок.
        if (usual != null && (usual.spentCents > 0 || usual.typicalCents > 0)) {
            val word = when (usual.level) { PaceLevel.ABOVE -> " — выше обычного"; PaceLevel.BELOW -> " — ниже обычного"; PaceLevel.USUAL -> "" }
            Text(
                "Свободные траты ${Money.round(usual.spentCents)} · обычно к этому дню ${Money.round(usual.typicalCents)}$word",
                style = MaterialTheme.typography.bodySmall,
                color = if (usual.level == PaceLevel.ABOVE) Amber else MaterialTheme.colorScheme.outline,
            )
        }
    }
}

@Composable
private fun Operations(
    title: String,
    list: List<Transaction>,
    today: LocalDate,
    padding: PaddingValues,
    limitLine: String?,
    onEditLimit: () -> Unit,
    onBack: () -> Unit,
    onPick: (Transaction) -> Unit,
) {
    LazyColumn(Modifier.padding(padding).padding(horizontal = 16.dp)) {
        item {
            Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp))
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onBack) { Text("Назад") }
                if (limitLine != null) Button(onClick = onEditLimit) { Text("$limitLine · изменить") }
            }
            Text(
                if (list.isEmpty()) "Операций за период нет." else "Нажмите на операцию, чтобы поменять категорию.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
            )
        }
        items(list, key = { it.id }) { tx ->
            Row(Modifier.fillMaxWidth().clickable { onPick(tx) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CategoryBadge(tx.category)
                Column(Modifier.weight(1f)) {
                    Text(tx.payee.substringBefore('/').ifBlank { "Без названия" }, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                    val label = tx.category?.title ?: "категория не определена"
                    Text(
                        "${tx.date.relative(today)} · $label",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (tx.isExpense && tx.needsReview) Amber else MaterialTheme.colorScheme.outline,
                    )
                }
                Text(Money.format(tx.amountCents, withSign = true), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            }
            HorizontalDivider()
        }
    }
}

@Composable
internal fun CategoryChooser(tx: Transaction, padding: PaddingValues, onDismiss: () -> Unit, onPick: (Category) -> Unit) {
    BackHandler(onBack = onDismiss)
    val options = Category.entries.filter { it.isSpending } + Category.TRANSFER
    LazyColumn(Modifier.padding(padding).padding(horizontal = 16.dp)) {
        item {
            Text("Категория", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp))
            Text("${tx.payee.substringBefore('/')} · ${Money.format(tx.amountCents, withSign = true)}", style = MaterialTheme.typography.bodyLarge)
            Text("Выбор запомнится для этого получателя.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            OutlinedButton(onClick = onDismiss, modifier = Modifier.padding(vertical = 8.dp)) { Text("Отмена") }
        }
        items(options, key = { it.name }) { option ->
            val current = option == tx.category
            Text(
                option.emoji + "  " + (if (option == Category.TRANSFER) "Перевод — не считать расходом" else option.title) + if (current) "  ✓" else "",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.fillMaxWidth().clickable { onPick(option) }.padding(vertical = 14.dp),
            )
            HorizontalDivider()
        }
    }
}
