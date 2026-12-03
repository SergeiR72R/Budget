package family.budget.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import family.budget.core.Forecast
import family.budget.core.Money
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val dayMonth = DateTimeFormatter.ofPattern("d MMMM", Locale("ru"))
private val shortDay = DateTimeFormatter.ofPattern("d MMM, EE", Locale("ru"))

@Composable
fun HomeScreen(forecast: Forecast, demo: Boolean) {
    val upcoming = forecast.days.take(45).flatMap { day -> day.events.map { day.date to it } }.take(8)
    val danger = MaterialTheme.colorScheme.error
    Scaffold { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text("Остаток на счёте", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 16.dp))
                Text(Money.format(forecast.startBalanceCents), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
                if (demo) Text("Демо-данные: база и импорт появятся на этапе 2", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
            item {
                val short = forecast.shortfallCents > 0
                Card(colors = CardDefaults.cardColors(containerColor = if (short) danger.copy(alpha = 0.12f) else MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        if (short) {
                            Text("Не хватает ${Money.format(forecast.shortfallCents)}", style = MaterialTheme.typography.headlineSmall, color = danger, fontWeight = FontWeight.SemiBold)
                            forecast.firstBelowBuffer?.let { Text("${it.date.format(dayMonth)} остаток опустится ниже подушки ${Money.format(forecast.bufferCents)}") }
                        } else {
                            Text("Можно тратить", style = MaterialTheme.typography.labelLarge)
                            Text("${Money.format(forecast.dailyAllowanceCents)} в день", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                            forecast.nextMainIncome?.let {
                                val days = ChronoUnit.DAYS.between(forecast.today, it)
                                Text("${Money.format(forecast.allowanceUntilIncomeCents)} до зарплаты ${it.format(dayMonth)} (через $days дн.)")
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
                Text("Минимум ${Money.format(low.balanceCents)} — ${low.date.format(dayMonth)}", style = MaterialTheme.typography.bodySmall, color = if (low.balanceCents < forecast.bufferCents) danger else MaterialTheme.colorScheme.outline)
            }
            item { Text("Ближайшие списания и поступления", style = MaterialTheme.typography.titleMedium) }
            items(upcoming) { (date, event) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(event.planned.name, style = MaterialTheme.typography.bodyLarge)
                        val left = event.planned.remaining(date)?.let { " · осталось платежей: $it" }.orEmpty()
                        Text(date.format(shortDay) + (if (event.overdue) " · ожидается" else "") + left, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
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
        }
    }
}

@Composable
private fun AmountRow(label: String, cents: Long, bold: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(Money.format(cents), style = MaterialTheme.typography.bodyMedium, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal)
    }
}

/** Линия остатка по дням; пунктир — подушка, ниже неё линия красная. */
@Composable
private fun BalanceChart(forecast: Forecast, days: Int, modifier: Modifier = Modifier) {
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
            val color: Color = if (points[i - 1].balanceCents < forecast.bufferCents) danger else ok
            val path = Path().apply {
                moveTo(x(i - 1), y(points[i - 1].balanceCents))
                lineTo(x(i), y(points[i - 1].balanceCents))
                lineTo(x(i), y(points[i].balanceCents))
            }
            drawPath(path, color, style = Stroke(width = 5f))
        }
    }
}
