package family.budget.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import family.budget.app.data.AppState
import family.budget.core.Category
import family.budget.core.DayShift
import family.budget.core.Ledger
import family.budget.core.Money
import family.budget.core.Period
import family.budget.core.Planned
import family.budget.core.Schedule
import family.budget.core.PaymentState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

/** Месячный эквивалент платежа — чтобы квартальная страховка честно входила в «в месяц». */
private fun Planned.perMonthCents(): Long = with(schedule.period) {
    when {
        days > 0 -> amountCents * 365 / (days * 12)
        months > 0 -> amountCents / months
        else -> 0 // разовый платёж в «в месяц» не входит
    }
}

private fun newOneTime(today: LocalDate) = Planned(UUID.randomUUID().toString(), "", 0, Schedule(Period.ONCE, today.plusDays(7)), Category.OTHER)

/** Сколько дней разовый платёж ещё виден в списке после своей даты. */
private const val KEEP_ONE_TIME_DAYS = 60L

@Composable
fun RecurringScreen(
    state: AppState,
    today: LocalDate,
    padding: PaddingValues,
    onSave: (Planned) -> Unit,
    onDelete: (String) -> Unit,
    onAccept: (Planned) -> Unit,
    onDismiss: (String) -> Unit,
    /** Открыть сразу форму нового разового платежа (переход с главной или из календаря). */
    createOneTime: Boolean = false,
    onCreateHandled: () -> Unit = {},
) {
    var editing by remember { mutableStateOf<Planned?>(null) }
    LaunchedEffect(createOneTime) {
        if (createOneTime) {
            editing = newOneTime(today)
            onCreateHandled()
        }
    }
    val regular = state.planned.filter { !it.isOneTime }
    val incomes = regular.filter { it.isIncome }.sortedByDescending { it.amountCents }
    val expenses = regular.filter { !it.isIncome }.sortedBy { runCatching { it.schedule.next(today) }.getOrDefault(LocalDate.MAX) }
    // Разовые: сначала предстоящие по дате, затем недавно прошедшие.
    val oneTime = state.planned.filter { it.isOneTime && it.schedule.anchor >= today.minusDays(KEEP_ONE_TIME_DAYS) }
        .sortedWith(compareBy<Planned> { it.schedule.anchor < today }.thenBy { it.schedule.anchor })
    // В итог «в месяц» входят только платежи, которые действуют сейчас: без завершённых рассрочек и будущих пособий.
    val active = state.planned.filter { p -> p.active && p.endDate.let { it == null || it >= today } && p.startDate.let { it == null || it <= today.plusMonths(1) } }

    editing?.let { item ->
        val known = state.planned.any { it.id == item.id }
        PlannedEditor(
            item, isNew = !known, today = today, padding = padding,
            onDismiss = { editing = null },
            // Правка найденного в выписке платежа сразу добавляет его в план.
            onSave = { if (known) onSave(it) else onAccept(it); editing = null },
            onDelete = { onDelete(item.id); editing = null },
        )
        return
    }

    LazyColumn(Modifier.padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            Card(Modifier.padding(top = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val out = -active.filter { !it.isIncome }.sumOf { it.perMonthCents() }
                    val income = active.filter { it.isIncome }.sumOf { it.perMonthCents() }
                    AmountRow("Поступления в месяц", income)
                    AmountRow("Регулярные списания в месяц", out)
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    AmountRow("Остаётся на жизнь", income - out, bold = true)
                }
            }
        }
        item {
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { editing = newOneTime(today) }) { Text("Разовый платёж") }
                OutlinedButton(onClick = { editing = Planned(UUID.randomUUID().toString(), "", 0, Schedule(Period.MONTHLY, today), Category.OTHER) }) { Text("Регулярный") }
            }
        }
        if (oneTime.isNotEmpty()) {
            item { SectionTitle("Разовые платежи") }
            items(oneTime, key = { it.id }) { p ->
                val pay = Ledger.payment(state.transactions, p, p.schedule.anchor, state.manualSettled)
                Row(Modifier.fillMaxWidth().clickable { editing = p }.padding(vertical = 6.dp)) {
                    PlannedSummary(p, today, Modifier.weight(1f), pay = pay)
                }
                HorizontalDivider()
            }
        }
        if (state.suggestions.isNotEmpty()) {
            item { SectionTitle("Найдено в выписке — подтвердите") }
            items(state.suggestions, key = { "s" + it.id }) { p ->
                Card(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        PlannedSummary(p, today)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                            Button(onClick = { onAccept(p) }) { Text("Добавить") }
                            OutlinedButton(onClick = { editing = p }) { Text("Изменить") }
                            TextButton(onClick = { onDismiss(p.id) }) { Text("Не то") }
                        }
                    }
                }
            }
        }
        item { SectionTitle("Поступления") }
        if (incomes.isEmpty()) item { EmptyHint("Добавьте зарплату и пособия — без них прогноз не знает, когда придут деньги.") }
        items(incomes, key = { it.id }) { p -> PlannedRow(p, today, onClick = { editing = p }, onToggle = { onSave(p.copy(active = it)) }) }
        item { SectionTitle("Списания") }
        if (expenses.isEmpty()) item { EmptyHint("Импортируйте выписку в настройках или добавьте платежи вручную.") }
        items(expenses, key = { it.id }) { p -> PlannedRow(p, today, onClick = { editing = p }, onToggle = { onSave(p.copy(active = it)) }) }
        item { Text("", Modifier.padding(bottom = 24.dp)) }
    }
}

@Composable
private fun SectionTitle(text: String) = Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))

@Composable
private fun EmptyHint(text: String) = Text(text, color = MaterialTheme.colorScheme.outline, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun PlannedSummary(p: Planned, today: LocalDate, modifier: Modifier = Modifier, pay: PaymentState? = null) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        CategoryBadge(p.category)
        Column(Modifier.weight(1f)) {
            Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            val next = p.copy(active = true).occurrences(today, today.plusMonths(13)).firstOrNull()
            val date = p.schedule.anchor
            val parts = if (p.isOneTime) listOfNotNull(
                "один раз · ${date.format(fullDate)}",
                // Оплачен частично: остаток продолжает ждать в прогнозе.
                pay?.takeIf { it.partlyPaid }?.let { "внесено ${Money.format(it.paidCents, withSign = true)}, осталось ${Money.format(it.restCents, withSign = true)}" },
                when {
                    // Закрыт операциями из журнала — показываем, сколькими и на какую сумму (она может отличаться от плана).
                    pay?.closed == true && pay.linked.isNotEmpty() -> (if (p.isIncome) "получено: " else "оплачено: ") + operations(pay.linked.size) + " на " + Money.format(pay.paidCents, withSign = true)
                    pay?.closed == true -> if (p.isIncome) "получено" else "оплачено"
                    date < today -> "дата прошла — в банке не найден"
                    date == today -> "сегодня"
                    pay?.partlyPaid == true -> "через ${ChronoUnit.DAYS.between(today, date)} дн. — остаток отложен в прогнозе"
                    else -> "через ${ChronoUnit.DAYS.between(today, date)} дн. — деньги отложены в прогнозе"
                },
            ) else listOfNotNull(
                p.schedule.period.title,
                next?.let { "ближайший ${it.format(dayMonth)}" } ?: "завершён",
                p.remaining(today)?.takeIf { it > 0 }?.let { "осталось платежей: $it" },
            )
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        }
        Text(
            (if (p.variableAmount) "≈ " else "") + Money.format(p.amountCents, withSign = true),
            fontWeight = FontWeight.Medium,
            color = if (p.isIncome) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun PlannedRow(p: Planned, today: LocalDate, onClick: () -> Unit, onToggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        PlannedSummary(p, today, Modifier.weight(1f))
        Switch(checked = p.active, onCheckedChange = onToggle, modifier = Modifier.padding(start = 8.dp))
    }
    HorizontalDivider()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlannedEditor(item: Planned, isNew: Boolean, today: LocalDate, padding: PaddingValues, onDismiss: () -> Unit, onSave: (Planned) -> Unit, onDelete: () -> Unit) {
    var name by remember { mutableStateOf(item.name) }
    var amount by remember { mutableStateOf(if (item.amountCents == 0L) "" else "%.2f".format(Locale.GERMANY, abs(item.amountCents) / 100.0)) }
    var income by remember { mutableStateOf(item.isIncome) }
    var period by remember { mutableStateOf(item.schedule.period) }
    var category by remember { mutableStateOf(item.category) }
    var variable by remember { mutableStateOf(item.variableAmount) }
    var afterIncome by remember { mutableStateOf(item.afterIncome == true) }
    // Ближайшая дата платежа — понятнее пользователю, чем «опорная дата» расписания.
    val initialNext = remember {
        if (item.isOneTime) item.schedule.anchor
        else item.copy(active = true, schedule = item.schedule.copy(shift = DayShift.NONE)).occurrences(today, today.plusMonths(13)).firstOrNull() ?: today
    }
    var nextDate by remember { mutableStateOf(initialNext) }
    var remaining by remember { mutableStateOf(item.remaining(today)?.toString() ?: "") }
    var pickDate by remember { mutableStateOf(false) }
    val cents = Money.parseInput(amount)?.let { abs(it) }?.takeIf { it > 0 }
    val count = remaining.trim().toIntOrNull()
    val once = period == Period.ONCE
    val valid = name.isNotBlank() && cents != null && (once || remaining.isBlank() || (count != null && count > 0))

    if (pickDate) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = nextDate.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { nextDate = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    pickDate = false
                }) { Text("Готово") }
            },
        ) { DatePicker(picker) }
    }

    fun result(): Planned {
        val base = item.copy(
            name = name.trim(),
            amountCents = if (income) cents!! else -cents!!,
            schedule = Schedule(period, nextDate, if (income) DayShift.NEXT_BUSINESS_DAY else DayShift.NONE),
            category = if (income) Category.INCOME else category.takeIf { it.isSpending } ?: Category.OTHER,
            matchPayee = item.matchPayee.ifBlank { name.trim() },
            variableAmount = variable && !once,
            afterIncome = if (income) null else afterIncome,
            // Новая или перенесённая дата — это первая выплата: раньше неё платёж в прогноз не попадает.
            startDate = if (once) null else if (isNew || nextDate != initialNext) nextDate else item.startDate,
            endDate = null,
        )
        return if (count != null && !once) base.endingAfter(count, nextDate) else base
    }

    BackHandler(onBack = onDismiss)
    Column(
        Modifier.padding(padding).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            when {
                once -> if (isNew) "Разовый платёж" else "Изменить разовый платёж"
                else -> if (isNew) "Новый платёж" else "Изменить платёж"
            },
            style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp),
        )
        if (once) {
            Text(
                "Платёж попадёт в календарь и прогноз: деньги на него откладываются заранее, дневной лимит и лимиты категорий подстраиваются. " +
                    "Когда банк проведёт операцию на эту сумму, платёж отметится сам.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !income, onClick = { income = false }, label = { Text("Списание") })
            FilterChip(selected = income, onClick = { income = true; category = Category.INCOME }, label = { Text("Поступление") })
        }
        OutlinedTextField(name, { name = it }, label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            amount, { amount = it }, label = { Text("Сумма, €") }, singleLine = true, isError = amount.isNotBlank() && cents == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth(),
        )
        Picker("Как часто", period, Period.entries, { it.title }) { period = it }
        OutlinedButton(onClick = { pickDate = true }, modifier = Modifier.fillMaxWidth()) { Text((if (once) "Дата: " else "Ближайшая дата: ") + nextDate.format(fullDate)) }
        if (!income) Picker("Категория", category, Category.entries.filter { it.isSpending }, { it.title }) { category = it }
        if (!once) OutlinedTextField(
            remaining, { remaining = it.filter(Char::isDigit) }, label = { Text("Осталось платежей") },
            supportingText = { Text("Пусто — платёж бессрочный. Для рассрочки укажите число.") },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
        )
        if (!once) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { variable = !variable }) {
            Checkbox(variable, { variable = it })
            Text("Сумма каждый раз разная")
        }
        if (!income) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { afterIncome = !afterIncome }) {
                Checkbox(afterIncome, { afterIncome = it })
                Text("Плачу сам с зарплаты")
            }
            if (afterIncome) Text(
                "Прогноз ставит этот платёж на день зарплаты — каждый месяц, даже если она сдвинется из-за выходных, — и ждёт его, пока он не оплачен.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
            )
        }
        FormButtons(saveEnabled = valid, onDismiss = onDismiss, onSave = { onSave(result()) })
        if (!isNew) TextButton(onClick = onDelete) { Text("Удалить платёж", color = MaterialTheme.colorScheme.error) }
        Text("", Modifier.padding(bottom = 24.dp))
    }
}
