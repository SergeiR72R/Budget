package family.budget.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import family.budget.app.data.AppState
import family.budget.core.Budget
import family.budget.core.DayPoint
import family.budget.core.DailyInsight
import family.budget.core.Forecast
import family.budget.core.ForecastEngine
import family.budget.core.Money
import java.time.temporal.ChronoUnit

@Composable
fun HomeScreen(
    state: AppState,
    forecast: Forecast,
    padding: PaddingValues,
    onSetBalance: (Long) -> Unit,
    onMarkSettled: (String) -> Unit,
    onOpenImport: () -> Unit,
    smsConnected: Boolean = true,
    onConnectSms: () -> Unit = {},
    onOpenCalendar: () -> Unit = {},
    /** SMS банка читает другой телефон семьи (или эта версия приложения их не читает). */
    smsElsewhere: Boolean = false,
    onOpenJournal: () -> Unit = {},
    onPlanPayment: () -> Unit = {},
    /** Утренний разбор динамики трат; null — истории пока мало. */
    insight: DailyInsight? = null,
    onOpenDynamics: () -> Unit = {},
) {
    val today = forecast.today
    var editBalance by remember { mutableStateOf(false) }
    // День, выбранный нажатием на график: под графиком показываются его операции. -1 — ничего не выбрано.
    var chartDay by rememberSaveable { mutableStateOf(-1) }
    val upcoming = forecast.days.take(45).flatMap { day -> day.events.map { day.date to it } }.take(UPCOMING)
    val balanceKnown = state.balanceDate != null
    // Сегодняшние траты, кроме регулярных платежей: их удобно сравнивать с дневным лимитом.
    val spentToday = -state.transactions.filter { it.date == today && it.isExpense && it.plannedId == null && it.category?.isSpending != false }.sumOf { it.amountCents }
    val danger = MaterialTheme.colorScheme.error

    if (editBalance) {
        AmountEditor(
            title = "Остаток на счёте",
            initialCents = state.balanceCents.takeIf { state.balanceDate != null },
            padding = padding,
            hint = "Обновляется сам по SMS банка; вручную нужен, пока SMS не подключены",
            onDismiss = { editBalance = false },
            onConfirm = { onSetBalance(it); editBalance = false },
        )
        return
    }

    LazyColumn(
        modifier = Modifier.padding(padding).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(Modifier.fillMaxWidth().clickable { editBalance = true }.padding(top = 16.dp)) {
                Text("Остаток на счёте", style = MaterialTheme.typography.labelLarge)
                Text(if (balanceKnown) Money.format(state.balanceCents) else "—", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
                Text(
                    state.balanceDate?.let { "на ${it.format(dayMonth)} · нажмите, чтобы поправить" } ?: "Пока не известен",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
        if (!smsConnected && !state.isEmpty) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Подключите SMS банка", style = MaterialTheme.typography.titleMedium)
                        Text("Тогда остаток и списания будут обновляться сами. Приложение читает только сообщения Sparkasse.")
                        Button(onClick = onConnectSms) { Text("Разрешить чтение SMS") }
                        if (!balanceKnown) TextButton(onClick = { editBalance = true }, contentPadding = PaddingValues(0.dp)) { Text("Или ввести остаток вручную") }
                    }
                }
            }
        } else if (!balanceKnown && !state.isEmpty) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (smsElsewhere) "Ждём данные с другого телефона" else "Ждём первое SMS банка", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (smsElsewhere) "Остаток и прогноз появятся, как только телефон, который получает SMS банка, передаст их сюда."
                            else "Как только придёт сообщение о списании или поступлении, здесь появится остаток и прогноз.",
                        )
                        TextButton(onClick = { editBalance = true }, contentPadding = PaddingValues(0.dp)) { Text("Ввести остаток вручную") }
                    }
                }
            }
        }
        if (state.isEmpty) {
            item {
                Card {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("С чего начать", style = MaterialTheme.typography.titleMedium)
                        Text("1. Введите текущий остаток на счёте.\n2. Импортируйте выписку Sparkasse (CSV) — приложение само найдёт зарплату и регулярные списания.\n3. Подтвердите найденное на вкладке «Платежи».")
                        Button(onClick = onOpenImport) { Text("Импортировать выписку") }
                    }
                }
            }
        }
        if (balanceKnown) {
            item {
                val short = forecast.shortfallCents > 0
                val tight = !short && forecast.dailyAllowanceCents < TIGHT_DAILY_CENTS
                val background = when {
                    short -> danger.copy(alpha = 0.14f)
                    tight -> Amber.copy(alpha = 0.16f)
                    else -> MaterialTheme.colorScheme.primaryContainer
                }
                Card(colors = CardDefaults.cardColors(containerColor = background)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val untilIncome = forecast.nextMainIncome?.let { "до зарплаты ${it.format(dayMonth)} — ${ChronoUnit.DAYS.between(today, it)} дн." }
                        if (short) {
                            Text("🔴  Денег не хватает", style = MaterialTheme.typography.labelLarge)
                            Text("Не хватает ${Money.format(forecast.shortfallCents)}", style = MaterialTheme.typography.headlineMedium, color = danger, fontWeight = FontWeight.SemiBold)
                            forecast.firstBelowBuffer?.let {
                                Text("${it.date.format(dayMonth)} на счёте останется меньше подушки ${Money.format(forecast.bufferCents)}. Пополните счёт или отложите траты.")
                            }
                        } else {
                            Text(if (tight) "🟡  Денег впритык" else "🟢  Можно тратить", style = MaterialTheme.typography.labelLarge)
                            Text("${Money.format(forecast.dailyAllowanceCents)} в день", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                            Text(listOfNotNull("Всего ${Money.format(forecast.allowanceUntilIncomeCents)}", untilIncome).joinToString(" "))
                        }
                        if (spentToday > 0) {
                            val over = !short && spentToday > forecast.dailyAllowanceCents
                            Text(
                                "Сегодня уже потрачено ${Money.format(spentToday)}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = if (over) danger else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        // Весь расчёт на виду: строки складываются в итог, и видно, какие платежи в него вошли.
                        val note = MaterialTheme.typography.bodySmall
                        val muted = MaterialTheme.colorScheme.outline
                        val period = forecast.untilIncome
                        val payday = forecast.nextMainIncome
                        Text(if (payday != null) "Расчёт до зарплаты ${payday.format(dayMonth)}" else "Расчёт на ближайшие недели", style = MaterialTheme.typography.labelLarge)
                        AmountRow("Сейчас на счёте", forecast.startBalanceCents)
                        val income = forecast.incomeUntilIncomeCents
                        if (income > 0) {
                            SignedRow("Ещё поступит", income)
                            Text(period.flatMap { it.events }.filter { it.planned.isIncome }.joinToString(", ") { it.planned.name }, style = note, color = muted, maxLines = 2)
                        }
                        SignedRow("Платежи по плану", -forecast.reservedUntilIncomeCents)
                        val oneTime = period.flatMap { it.events }.filter { it.planned.isOneTime && !it.planned.isIncome }
                        if (oneTime.isNotEmpty()) {
                            Text("в том числе разовые: " + oneTime.joinToString(", ") { "${it.planned.name} ${Money.format(-it.planned.amountCents)}" }, style = note, color = muted, maxLines = 3)
                        }
                        SignedRow("Подушка", -forecast.bufferCents)
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        val left = forecast.leftUntilIncomeCents
                        if (left < 0) {
                            AmountRow("Не хватает", -left, bold = true)
                        } else {
                            AmountRow(if (payday != null) "Свободно до зарплаты" else "Свободно", left, bold = true)
                            // Часть свободных денег появится только с поступлениями: до них одной покупкой столько не потратить.
                            if (forecast.freeNowCents < left) {
                                val lowest = period.minBy { it.balanceCents }.date
                                val arrives = period.firstOrNull { day -> day.date > lowest && day.events.any { it.planned.isIncome } }?.date
                                Text(
                                    "Из них уже сейчас свободно ${Money.format(forecast.freeNowCents)}" + if (arrives != null) ", остальное — после поступлений ${arrives.format(dayMonth)}." else ".",
                                    style = note, color = muted,
                                )
                            }
                            // Дневной лимит строже, когда деньги нужны раньше, чем придут поступления, или уже откладываются на платежи после зарплаты.
                            if (forecast.shortfallCents == 0L && forecast.allowanceUntilIncomeCents < left) {
                                Text("На траты из них — ${Money.format(forecast.allowanceUntilIncomeCents)}: лимит считается так, чтобы денег хватало в каждый из дней и на платежи после зарплаты.", style = note, color = muted)
                            }
                        }
                    }
                }
            }
            if (insight != null) item { MorningCard(insight, state, onOpenDynamics) }
            item {
                Text("Прогноз на 45 дней", style = MaterialTheme.typography.titleMedium)
                BalanceChart(forecast, days = 45, modifier = Modifier.fillMaxWidth().height(160.dp).padding(top = 8.dp), selected = chartDay, onSelect = { chartDay = it })
                val usual = forecast.usualDailyCents > 0
                // В один день может сойтись несколько операций — на линии виден только их итог, а здесь всё по отдельности.
                val picked = forecast.days.take(45).getOrNull(chartDay)
                if (picked == null) {
                    Text("Нажмите на график, чтобы увидеть операции любого дня.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 4.dp))
                } else {
                    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(picked.date.format(dayMonthWeekday), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                TextButton(onClick = { chartDay = -1 }, contentPadding = PaddingValues(0.dp)) { Text("Скрыть") }
                            }
                            if (picked.events.isEmpty()) Text("Платежей и поступлений по плану в этот день нет.", style = MaterialTheme.typography.bodySmall)
                            picked.events.forEach { event ->
                                Row {
                                    Text(event.planned.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, modifier = Modifier.weight(1f))
                                    Text(
                                        Money.format(event.planned.amountCents, withSign = true), style = MaterialTheme.typography.bodyMedium,
                                        color = if (event.planned.isIncome) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            if (picked.events.size > 1) {
                                HorizontalDivider(Modifier.padding(vertical = 2.dp))
                                Row {
                                    Text("Итого за день", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                    Text(Money.format(picked.events.sumOf { it.planned.amountCents }, withSign = true), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                }
                            }
                            Text(
                                "Остаток на конец дня: " + if (usual) "${Money.format(picked.usualBalanceCents)} при обычных тратах, ${Money.format(picked.balanceCents)} без них" else Money.format(picked.balanceCents),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
                if (usual) {
                    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("━ если тратить как обычно", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
                        Text("┄ только платежи плана", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
                val low = forecast.days.take(45).minBy { it.usualBalanceCents }
                val lowColor = when {
                    low.usualBalanceCents < forecast.bufferCents -> danger
                    low.usualBalanceCents < warningZoneCents(forecast, 45) -> Amber
                    else -> MaterialTheme.colorScheme.outline
                }
                if (usual) {
                    // Что будет, если ничего не менять: привычный темп трат против того, что можно себе позволить.
                    val hit = forecast.days.take(45).firstOrNull { it.usualBalanceCents < forecast.bufferCents }
                    Text(
                        "Обычно сверх платежей плана уходит около ${Money.format(forecast.usualDailyCents)} в день. " + when {
                            hit == null -> "При таких тратах денег хватает: минимум ${Money.format(low.usualBalanceCents)} — ${low.date.format(dayMonth)}."
                            hit.date == today -> "При таких тратах остаток уже сегодня окажется ниже подушки."
                            else -> "При таких тратах остаток опустится ниже подушки ${hit.date.format(dayMonth)} — через ${ChronoUnit.DAYS.between(today, hit.date)} дн."
                        },
                        style = MaterialTheme.typography.bodySmall, color = lowColor, modifier = Modifier.padding(top = 4.dp),
                    )
                    // Что в «обычно» не входит — чтобы цифра не казалась заниженной.
                    remember(state.transactions, today) { Budget.habit(state.transactions, today) }?.let { habit ->
                        Text(
                            "Крупные разовые покупки (дороже ${Money.format(habit.largeCents)}) в прогноз не входят" +
                                if (habit.largeCount > 0) ": за ${habit.days} дн. их было ${habit.largeCount} на ${Money.format(habit.largeTotalCents)}." else ".",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline,
                        )
                    }
                } else {
                    Text("Минимум ${Money.format(low.balanceCents)} — ${low.date.format(dayMonth)}", style = MaterialTheme.typography.bodySmall, color = lowColor)
                }
            }
        }
        item { Text("Ближайшие списания и поступления", style = MaterialTheme.typography.titleMedium) }
        if (upcoming.isEmpty()) {
            item { Text("Пока пусто. Добавьте регулярные платежи вручную или импортируйте выписку.", color = MaterialTheme.colorScheme.outline) }
        }
        items(upcoming) { (date, event) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                CategoryBadge(event.planned.category)
                Column(Modifier.weight(1f)) {
                    Text(event.planned.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                    val left = event.planned.remaining(event.nominalDate)?.let { " · осталось платежей: $it" }.orEmpty()
                    val status = if (event.overdue) "ждали ${event.nominalDate.format(dayMonth)}, в банке пока не видно" else date.relative(today)
                    val part = if (event.paidCents != 0L) " · остаток, уже внесено ${Money.format(event.paidCents)}" else ""
                    Text(status + left + part, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    if (event.overdue) {
                        TextButton(onClick = { onMarkSettled(ForecastEngine.key(event.planned.id, event.nominalDate)) }, contentPadding = PaddingValues(0.dp)) {
                            Text(if (event.planned.isIncome) "Уже пришло" else "Уже списано")
                        }
                    }
                }
                Text(
                    Money.format(event.planned.amountCents, withSign = true),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = if (event.planned.isIncome) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
            }
            HorizontalDivider()
        }
        if (upcoming.size == UPCOMING) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = onPlanPayment) { Text("Запланировать платёж") }
                    TextButton(onClick = onOpenCalendar) { Text("Весь календарь") }
                }
            }
        }
        if (state.transactions.isNotEmpty()) {
            item { Text("Последние операции", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
            items(state.transactions.take(RECENT_OPERATIONS), key = { it.id }) { tx ->
                Row(Modifier.fillMaxWidth().clickable(onClick = onOpenJournal).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    CategoryBadge(tx.category)
                    Column(Modifier.weight(1f)) {
                        Text(tx.payee.substringBefore('/').ifBlank { "Без названия" }, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                        val category = tx.category?.title ?: "категория не определена"
                        Text("${tx.date.relative(today)} · $category", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                    Text(
                        Money.format(tx.amountCents, withSign = true),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = if (tx.isExpense) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    )
                }
                HorizontalDivider()
            }
        }
        if (state.transactions.isNotEmpty()) {
            item { Button(onClick = onOpenJournal, modifier = Modifier.padding(top = 4.dp)) { Text("Все операции") } }
        }
        item { Text("", Modifier.padding(bottom = 8.dp)) }
    }
}

private const val RECENT_OPERATIONS = 8
private const val UPCOMING = 6
/** Меньше этого в день — уже «впритык». */
private const val TIGHT_DAILY_CENTS = 1_000L
private val Amber = Color(0xFFB26A00)

/** Ниже подушки — красная зона; полоса над ней (десятая часть от пика остатка, минимум 50 €) — жёлтая. */
fun warningZoneCents(forecast: Forecast, days: Int): Long =
    forecast.bufferCents + maxOf(forecast.days.take(days).maxOfOrNull { it.balanceCents }?.div(10) ?: 0, 5_000)

/**
 * Линия остатка по дням. Пунктир — подушка, ниже которой опускаться нельзя: под ней линия красная,
 * в полосе чуть выше — жёлтая, остальное — зелёное. Если известен привычный темп трат, цветная линия —
 * «если тратить как обычно», а тонкая серая — остаток при одних только платежах плана.
 * Нажатие или ведение пальцем выбирает день ([onSelect] получает его номер от сегодняшнего).
 */
@Composable
fun BalanceChart(forecast: Forecast, days: Int, modifier: Modifier = Modifier, selected: Int = -1, onSelect: (Int) -> Unit = {}) {
    val points = forecast.days.take(days)
    val ok = MaterialTheme.colorScheme.primary
    val danger = MaterialTheme.colorScheme.error
    val warn = if (isSystemInDarkTheme()) Color(0xFFE6A23C) else Amber
    val measurer = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelSmall.copy(color = danger)
    val warningCents = warningZoneCents(forecast, days)
    val planOnly = MaterialTheme.colorScheme.outline
    val usual = forecast.usualDailyCents > 0
    val marker = MaterialTheme.colorScheme.onSurface
    fun dayAt(x: Float, width: Int): Int = (x / width * (points.size - 1)).roundToInt().coerceIn(0, points.size - 1)
    val touch = Modifier
        .semantics { contentDescription = "График прогноза" }
        .pointerInput(points.size) { detectTapGestures { onSelect(dayAt(it.x, size.width)) } }
        .pointerInput(points.size) { detectHorizontalDragGestures { change, _ -> onSelect(dayAt(change.position.x, size.width)) } }
    Canvas(modifier.then(touch)) {
        if (points.size < 2) return@Canvas
        val max = maxOf(points.maxOf { it.balanceCents }, warningCents).toFloat()
        val min = minOf(points.minOf { it.usualBalanceCents }, points.minOf { it.balanceCents }, 0L).toFloat()
        val span = (max - min).coerceAtLeast(1f)
        // Небольшие поля, чтобы линия не обрезалась у краёв.
        val top = 6f
        val height = size.height - 2 * top
        fun x(i: Int) = size.width * i / (points.size - 1)
        fun y(v: Long) = top + height * (1 - (v - min) / span)
        val bufferY = y(forecast.bufferCents)
        val warnY = y(warningCents)

        // Зоны фоном: красная под подушкой, жёлтая сразу над ней.
        drawRect(danger.copy(alpha = 0.16f), Offset(0f, bufferY), Size(size.width, size.height - bufferY))
        drawRect(warn.copy(alpha = 0.16f), Offset(0f, warnY), Size(size.width, bufferY - warnY))
        drawLine(danger, Offset(0f, bufferY), Offset(size.width, bufferY), strokeWidth = 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)))
        val text = measurer.measure("Подушка ${Money.format(forecast.bufferCents)}", label)
        drawText(text, topLeft = Offset(size.width - text.size.width - 4f, (bufferY - text.size.height - 2f).coerceAtLeast(0f)))

        // Остаток меняется скачком в день операции, поэтому рисуем ступеньками.
        fun steps(value: (DayPoint) -> Long) = Path().apply {
            moveTo(x(0), y(value(points[0])))
            for (i in 1 until points.size) {
                lineTo(x(i), y(value(points[i - 1])))
                lineTo(x(i), y(value(points[i])))
            }
        }
        if (usual) {
            drawPath(steps { it.balanceCents }, planOnly, style = Stroke(width = 2.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))))
        }
        val path = steps { it.usualBalanceCents }
        val stroke = Stroke(width = 5f)
        // Одна и та же линия красится по высоте: каждая зона вырезает свою часть.
        clipRect(top = 0f, bottom = warnY) { drawPath(path, ok, style = stroke) }
        clipRect(top = warnY, bottom = bufferY) { drawPath(path, warn, style = stroke) }
        clipRect(top = bufferY, bottom = size.height) { drawPath(path, danger, style = stroke) }
        // Выбранный день.
        points.getOrNull(selected)?.let { day ->
            drawLine(marker.copy(alpha = 0.5f), Offset(x(selected), 0f), Offset(x(selected), size.height), strokeWidth = 2f)
            drawCircle(marker, radius = 7f, center = Offset(x(selected), y(day.usualBalanceCents)))
        }
    }
}
