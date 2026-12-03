package family.budget.app.ui

import androidx.compose.foundation.Canvas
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import family.budget.app.data.AppState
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
) {
    val today = forecast.today
    var editBalance by remember { mutableStateOf(false) }
    val upcoming = forecast.days.take(45).flatMap { day -> day.events.map { day.date to it } }.take(10)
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
                Text(Money.format(state.balanceCents), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
                Text(
                    state.balanceDate?.let { "на ${it.format(dayMonth)} · нажмите, чтобы изменить" } ?: "Не задан — нажмите, чтобы ввести",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
        if (!smsConnected && !state.isEmpty) {
            item {
                Card {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("SMS банка не подключены", style = MaterialTheme.typography.titleMedium)
                        Text("Без них остаток и списания не обновляются сами — их придётся вводить вручную.")
                        Button(onClick = onOpenImport) { Text("Подключить в настройках") }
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
        if (state.balanceDate == null) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Text(
                        "Остаток пока не известен. Прогноз и «можно тратить в день» появятся, как только придёт SMS банка или вы введёте остаток вручную.",
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    )
                }
            }
        } else {
            item {
                val short = forecast.shortfallCents > 0
                Card(colors = CardDefaults.cardColors(containerColor = if (short) danger.copy(alpha = 0.12f) else MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        if (short) {
                            Text("Не хватает ${Money.format(forecast.shortfallCents)}", style = MaterialTheme.typography.headlineSmall, color = danger, fontWeight = FontWeight.SemiBold)
                            forecast.firstBelowBuffer?.let {
                                Text("${it.date.format(dayMonth)} остаток опустится ниже подушки ${Money.format(forecast.bufferCents)}: денег на регулярные списания не хватит")
                            }
                        } else {
                            Text("Можно тратить", style = MaterialTheme.typography.labelLarge)
                            Text("${Money.format(forecast.dailyAllowanceCents)} в день", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                            forecast.nextMainIncome?.let {
                                val days = ChronoUnit.DAYS.between(today, it)
                                Text("${Money.format(forecast.allowanceUntilIncomeCents)} до поступления ${it.format(dayMonth)} (через $days дн.)")
                            }
                        }
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AmountRow("Отложено на регулярные списания", forecast.reservedUntilIncomeCents)
                        AmountRow("Подушка", forecast.bufferCents)
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        AmountRow("Свободно сейчас", forecast.freeNowCents, bold = true)
                    }
                }
            }
            item {
                Text("Прогноз на 45 дней", style = MaterialTheme.typography.titleMedium)
                BalanceChart(forecast, days = 45, modifier = Modifier.fillMaxWidth().height(140.dp).padding(top = 8.dp))
                val low = forecast.days.take(45).minBy { it.balanceCents }
                Text(
                    "Минимум ${Money.format(low.balanceCents)} — ${low.date.format(dayMonth)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (low.balanceCents < forecast.bufferCents) danger else MaterialTheme.colorScheme.outline,
                )
            }
        }
        item { Text("Ближайшие списания и поступления", style = MaterialTheme.typography.titleMedium) }
        if (upcoming.isEmpty()) {
            item { Text("Пока пусто. Добавьте регулярные платежи вручную или импортируйте выписку.", color = MaterialTheme.colorScheme.outline) }
        }
        items(upcoming) { (date, event) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(event.planned.name, style = MaterialTheme.typography.bodyLarge)
                    val left = event.planned.remaining(event.nominalDate)?.let { " · осталось платежей: $it" }.orEmpty()
                    val status = if (event.overdue) "ожидалось ${event.nominalDate.format(dayMonth)}" else date.relative(today)
                    Text(status + left, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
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
        if (state.transactions.isNotEmpty()) {
            item { Text("Последние операции", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
            items(state.transactions.take(RECENT_OPERATIONS), key = { it.id }) { tx ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(tx.payee.ifBlank { "Без названия" }, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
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
        item { Text("", Modifier.padding(bottom = 8.dp)) }
    }
}

private const val RECENT_OPERATIONS = 8

/** Линия остатка по дням; пунктир — подушка, ниже неё линия красная. */
@Composable
fun BalanceChart(forecast: Forecast, days: Int, modifier: Modifier = Modifier) {
    val points = forecast.days.take(days)
    val ok = MaterialTheme.colorScheme.primary
    val danger = MaterialTheme.colorScheme.error
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier) {
        if (points.size < 2) return@Canvas
        val max = maxOf(points.maxOf { it.balanceCents }, forecast.bufferCents).toFloat()
        val min = minOf(points.minOf { it.balanceCents }, 0L).toFloat()
        val span = (max - min).coerceAtLeast(1f)
        fun x(i: Int) = size.width * i / (points.size - 1)
        fun y(v: Long) = size.height * (1 - (v - min) / span)
        val bufferY = y(forecast.bufferCents)
        drawLine(grid, Offset(0f, bufferY), Offset(size.width, bufferY), strokeWidth = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)))
        // Остаток меняется скачком в день операции, поэтому рисуем ступеньками.
        for (i in 1 until points.size) {
            val color = if (points[i - 1].balanceCents < forecast.bufferCents) danger else ok
            val path = Path().apply {
                moveTo(x(i - 1), y(points[i - 1].balanceCents))
                lineTo(x(i), y(points[i - 1].balanceCents))
                lineTo(x(i), y(points[i].balanceCents))
            }
            drawPath(path, color, style = Stroke(width = 5f))
        }
    }
}
