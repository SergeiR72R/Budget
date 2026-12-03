package family.budget.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import family.budget.core.DayPoint
import family.budget.core.Forecast
import family.budget.core.Money
import java.time.LocalDate
import java.time.YearMonth

/** Календарь списаний: месяц сеткой, под ней — операции выбранного дня и прогноз остатка на конец дня. */
@Composable
fun CalendarScreen(forecast: Forecast, padding: PaddingValues, balanceKnown: Boolean = true) {
    val today = forecast.today
    val byDate = remember(forecast) { forecast.days.associateBy { it.date } }
    val lastMonth = YearMonth.from(forecast.days.last().date)
    var month by remember { mutableStateOf(YearMonth.from(today)) }
    var selected by remember { mutableStateOf(today) }
    val danger = MaterialTheme.colorScheme.error

    Column(Modifier.padding(padding).padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = month > YearMonth.from(today), onClick = { month = month.minusMonths(1) }) { Text("‹ Раньше") }
            Text(month.atDay(1).format(monthYear).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
            TextButton(enabled = month < lastMonth, onClick = { month = month.plusMonths(1) }) { Text("Позже ›") }
        }
        Row(Modifier.fillMaxWidth()) {
            listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс").forEach {
                Text(it, Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            }
        }
        val first = month.atDay(1)
        val cells = List(first.dayOfWeek.value - 1) { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }
        cells.chunked(7).forEach { week ->
            Row(Modifier.fillMaxWidth()) {
                week.forEach { date ->
                    Box(Modifier.weight(1f).aspectRatio(1f).padding(2.dp)) {
                        if (date != null) DayCell(date, byDate[date], if (balanceKnown) forecast.bufferCents else Long.MIN_VALUE, date == selected, date == today) { selected = date }
                    }
                }
                repeat(7 - week.size) { Box(Modifier.weight(1f)) }
            }
        }

        val day = byDate[selected]
        Text(selected.format(fullDate), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
        if (day == null) {
            Text(if (selected < today) "Прошедший день" else "Вне горизонта прогноза", color = MaterialTheme.colorScheme.outline)
        } else {
            if (balanceKnown) {
                Text(
                    "Остаток на конец дня: ${Money.format(day.balanceCents)}",
                    color = if (day.balanceCents < forecast.bufferCents) danger else MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (balanceKnown && day.balanceCents < forecast.bufferCents) {
                Text("Ниже подушки ${Money.format(forecast.bufferCents)} на ${Money.format(forecast.bufferCents - day.balanceCents)}", style = MaterialTheme.typography.bodySmall, color = danger)
            }
            if (day.events.isEmpty()) Text("Регулярных операций нет", color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 8.dp))
            day.events.forEach { event ->
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(event.planned.name)
                        Text(event.planned.category.title + (if (event.overdue) " · ожидалось ${event.nominalDate.format(dayMonth)}" else "") + (if (event.paidCents != 0L) " · остаток, уже внесено ${Money.format(event.paidCents)}" else ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                    Text(Money.format(event.planned.amountCents, withSign = true), fontWeight = FontWeight.Medium, color = if (event.planned.isIncome) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }
                HorizontalDivider()
            }
        }
        val monthDays = forecast.days.filter { YearMonth.from(it.date) == month }
        if (monthDays.isNotEmpty()) {
            val out = -monthDays.sumOf { d -> d.events.filter { !it.planned.isIncome }.sumOf { it.planned.amountCents } }
            val income = monthDays.sumOf { d -> d.events.filter { it.planned.isIncome }.sumOf { it.planned.amountCents } }
            Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Итого за месяц (с сегодняшнего дня)", style = MaterialTheme.typography.titleSmall)
                AmountRow("Регулярные списания", out)
                AmountRow("Поступления", income)
            }
        }
    }
}

@Composable
private fun DayCell(date: LocalDate, day: DayPoint?, bufferCents: Long, selected: Boolean, today: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val low = day != null && day.balanceCents < bufferCents
    val background = when {
        low -> scheme.error.copy(alpha = 0.14f)
        day?.events?.isNotEmpty() == true -> scheme.surfaceVariant
        else -> Color.Transparent
    }
    Column(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .then(if (selected) Modifier.border(2.dp, scheme.primary, RoundedCornerShape(8.dp)) else Modifier)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            date.dayOfMonth.toString(),
            fontWeight = if (today) FontWeight.Bold else FontWeight.Normal,
            color = if (day == null) scheme.outline else scheme.onSurface,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            if (day?.events?.any { !it.planned.isIncome } == true) Box(Modifier.size(6.dp).clip(CircleShape).background(scheme.error))
            if (day?.events?.any { it.planned.isIncome } == true) Box(Modifier.size(6.dp).clip(CircleShape).background(scheme.primary))
        }
    }
}
