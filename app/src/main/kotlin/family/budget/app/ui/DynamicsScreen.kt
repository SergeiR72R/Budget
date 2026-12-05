package family.budget.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import family.budget.app.ai.AiAssistant
import family.budget.app.data.AppState
import family.budget.app.data.PromptKind
import family.budget.core.CategoryPace
import family.budget.core.DailyInsight
import family.budget.core.Finding
import family.budget.core.Money
import family.budget.core.PaceLevel
import family.budget.core.Tone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

private val AmberLight = Color(0xFFB26A00)
private val AmberDark = Color(0xFFE6A23C)

@Composable
private fun toneColor(tone: Tone): Color = when (tone) {
    Tone.GOOD -> MaterialTheme.colorScheme.primary
    Tone.WARN -> if (isSystemInDarkTheme()) AmberDark else AmberLight
    Tone.INFO -> MaterialTheme.colorScheme.outline
}

/** Строка разбора: цветная точка показывает, хорошая это новость, тревожная или просто факт. */
@Composable
fun FindingRow(finding: Finding, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("●", color = toneColor(finding.tone), style = MaterialTheme.typography.bodyMedium)
        Text(finding.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

/** Карточка на главной: главный вывод утреннего разбора, три наблюдения и совет ИИ, если он сегодняшний. */
@Composable
fun MorningCard(insight: DailyInsight, state: AppState, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Утренний разбор · ${insight.today.format(dayMonth)}", style = MaterialTheme.typography.labelLarge)
            Text(insight.headline, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            insight.findings.take(3).forEach { FindingRow(it) }
            if (state.aiDailyDate == insight.today && state.aiDaily.isNotBlank()) {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Совет ИИ", style = MaterialTheme.typography.labelLarge)
                Text(state.aiDaily, style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = onOpen, contentPadding = PaddingValues(0.dp)) { Text("Динамика трат подробно") }
        }
    }
}

/**
 * Экран «Динамика трат»: текущий период против обычного — в целом и по категориям, все выводы разбора
 * и готовые запросы для ИИ. [assistant] = null — ключа ИИ нет, запросы можно только скопировать.
 */
@Composable
fun DynamicsScreen(
    state: AppState,
    insight: DailyInsight?,
    today: LocalDate,
    padding: PaddingValues,
    onBack: () -> Unit,
    prompt: (PromptKind, String) -> String?,
    assistant: AiAssistant? = null,
    onSetAutoAdvice: (Boolean) -> Unit = {},
) {
    BackHandler(onBack = onBack)
    val muted = MaterialTheme.colorScheme.outline
    LazyColumn(Modifier.padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Динамика трат", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp))
            OutlinedButton(onClick = onBack, modifier = Modifier.padding(top = 8.dp)) { Text("Назад") }
        }
        if (insight == null) {
            item {
                Text(
                    "Пока мало истории. Чтобы сравнивать траты с обычными, нужно минимум три полных периода от зарплаты до зарплаты. " +
                        "Загрузите выписку за несколько месяцев в настройках — или подождите, пока история накопится по SMS.",
                    color = muted,
                )
            }
            return@LazyColumn
        }
        item {
            val p = insight.period
            Text(
                "${p.start.format(dayMonth)} – ${p.endExclusive.minusDays(1).format(dayMonth)} · " +
                    (if (insight.closed) "период закончился" else "прошло ${insight.day} дн. из ${p.totalDays}") +
                    " · «обычно» — по ${insight.periods} прошлым периодам",
                style = MaterialTheme.typography.bodyMedium, color = muted,
            )
            Text(insight.headline, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        }
        item {
            PaceChart(insight, Modifier.fillMaxWidth().height(170.dp))
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("━ этот период", style = MaterialTheme.typography.labelSmall)
                Text("┄ обычно", style = MaterialTheme.typography.labelSmall, color = muted)
                Text("▒ разброс прошлых периодов", style = MaterialTheme.typography.labelSmall, color = muted)
            }
            val t = insight.total
            Text(
                "Повседневные траты: ${Money.round(t.spentCents)} · обычно к этому дню ${Money.round(t.typicalCents)} (от ${Money.round(t.lowCents)} до ${Money.round(t.highCents)})",
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp),
            )
            if (!insight.closed) {
                Text(
                    "Ожидаемый итог периода: около ${Money.round(t.projectedCents)} · обычно ${Money.round(t.typicalFullCents)}",
                    style = MaterialTheme.typography.bodyMedium, color = muted,
                )
            }
            Text(
                "Повседневные траты — всё, кроме платежей плана и крупных разовых покупок дороже ${Money.round(insight.largeCents)}.",
                style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(top = 4.dp),
            )
        }
        item { Text("Что важно сегодня", style = MaterialTheme.typography.titleMedium) }
        items(insight.findings) { FindingRow(it) }
        item { Text("По категориям", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp)) }
        items(insight.categories, key = { it.category.name }) { CategoryPaceRow(it, insight.closed) }
        item { AskAi(state, today, prompt, assistant, onSetAutoAdvice) }
    }
}

/** Накопленные траты по дням периода: линия этого периода поверх полосы «как бывало раньше». */
@Composable
private fun PaceChart(insight: DailyInsight, modifier: Modifier = Modifier) {
    val line = when (insight.total.level) {
        PaceLevel.ABOVE -> if (isSystemInDarkTheme()) AmberDark else AmberLight
        PaceLevel.BELOW -> MaterialTheme.colorScheme.primary
        PaceLevel.USUAL -> MaterialTheme.colorScheme.onSurface
    }
    val band = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    val usual = MaterialTheme.colorScheme.outline
    Canvas(modifier.semantics { contentDescription = "График динамики трат" }) {
        val points = insight.curve
        if (points.size < 2) return@Canvas
        val max = points.maxOf { maxOf(it.highCents, it.currentCents ?: 0) }.coerceAtLeast(1).toFloat()
        val top = 6f
        val height = size.height - 2 * top
        fun x(i: Int) = size.width * i / (points.size - 1)
        fun y(v: Long) = top + height * (1 - v.coerceAtLeast(0) / max)

        val area = Path().apply {
            moveTo(x(0), y(points[0].highCents))
            points.forEachIndexed { i, p -> lineTo(x(i), y(p.highCents)) }
            points.indices.reversed().forEach { i -> lineTo(x(i), y(points[i].lowCents)) }
            close()
        }
        drawPath(area, band)
        val typical = Path().apply {
            moveTo(x(0), y(points[0].typicalCents))
            points.forEachIndexed { i, p -> lineTo(x(i), y(p.typicalCents)) }
        }
        drawPath(typical, usual, style = Stroke(width = 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))))
        val now = points.filter { it.currentCents != null }
        if (now.size >= 2) {
            val current = Path().apply {
                moveTo(x(0), y(now[0].currentCents!!))
                now.forEachIndexed { i, p -> lineTo(x(i), y(p.currentCents!!)) }
            }
            drawPath(current, line, style = Stroke(width = 6f))
        }
        now.lastOrNull()?.let { drawCircle(line, 9f, Offset(x(now.size - 1), y(it.currentCents!!))) }
    }
}

/** Категория: сколько потрачено, сколько обычно к этому дню, и полоска — где мы относительно прошлых периодов. */
@Composable
private fun CategoryPaceRow(c: CategoryPace, closed: Boolean) {
    val p = c.pace
    val color = when (p.level) {
        PaceLevel.ABOVE -> if (isSystemInDarkTheme()) AmberDark else AmberLight
        PaceLevel.BELOW -> MaterialTheme.colorScheme.primary
        PaceLevel.USUAL -> MaterialTheme.colorScheme.outline
    }
    val band = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
    val track = MaterialTheme.colorScheme.surfaceVariant
    val tick = MaterialTheme.colorScheme.onSurface
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("${c.category.emoji}  ${c.category.title}", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text("${Money.round(p.spentCents)} · обычно ${Money.round(p.typicalCents)}", style = MaterialTheme.typography.bodyMedium)
        }
        Canvas(Modifier.fillMaxWidth().height(10.dp)) {
            val max = (maxOf(p.spentCents, p.highCents, p.typicalFullCents, 1) * 1.05f)
            fun x(v: Long) = size.width * (v.coerceAtLeast(0) / max)
            val radius = CornerRadius(size.height / 2)
            drawRoundRect(track, size = size, cornerRadius = radius)
            // Полоса — от наименьшего до наибольшего значения в прошлые периоды; штрих — обычное.
            drawRect(band, Offset(x(p.lowCents), 0f), Size((x(p.highCents) - x(p.lowCents)).coerceAtLeast(2f), size.height))
            drawRoundRect(color, size = Size(x(p.spentCents).coerceAtLeast(if (p.spentCents > 0) size.height else 0f), size.height), cornerRadius = radius, alpha = 0.85f)
            drawRect(tick, Offset(x(p.typicalCents) - 1.5f, 0f), Size(3f, size.height))
        }
        val status = when (p.level) {
            PaceLevel.ABOVE -> "выше обычного на ${Money.round(p.diffCents)}"
            PaceLevel.BELOW -> "ниже обычного на ${Money.round(-p.diffCents)}"
            PaceLevel.USUAL -> "как обычно (от ${Money.round(p.lowCents)} до ${Money.round(p.highCents)})"
        }
        val outlook = when {
            closed -> ""
            c.flexibleLimitCents <= 0 -> " · к концу периода около ${Money.round(p.projectedCents)}"
            c.plannedCents > 0 -> " · к концу периода с платежами плана около ${Money.round(c.projectedTotalCents)} при лимите ${Money.round(c.limitCents)}"
            else -> " · к концу периода около ${Money.round(c.projectedTotalCents)} при лимите ${Money.round(c.limitCents)}"
        }
        val trend = c.trendPercent?.let { " · тренд ${if (it > 0) "+" else "−"}${kotlin.math.abs(it)} %" } ?: ""
        Text(status + outlook + trend, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

/**
 * Готовые запросы для ИИ. Каждый собирается из данных на эту минуту: его можно отправить в Groq прямо отсюда
 * или скопировать и вставить в любой другой чат.
 */
@Composable
private fun AskAi(state: AppState, today: LocalDate, prompt: (PromptKind, String) -> String?, assistant: AiAssistant?, onSetAutoAdvice: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val muted = MaterialTheme.colorScheme.outline
    var busy by remember { mutableStateOf(false) }
    var question by rememberSaveable { mutableStateOf("") }
    var answer by rememberSaveable { mutableStateOf("") }
    var note by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    fun copy(kind: PromptKind) {
        val text = prompt(kind, question)
        if (text == null) note = AiAssistant.NO_HISTORY to true else {
            clipboard.setText(AnnotatedString(text))
            note = "Запрос скопирован — вставьте его в любой чат с ИИ." to false
        }
    }
    /** [show] = false — ответ сохраняется в состоянии (совет на сегодня) и виден в своей карточке. */
    fun run(show: Boolean = true, action: (AiAssistant) -> String) {
        val ai = assistant ?: return
        busy = true
        note = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { action(ai) } }
            busy = false
            result.fold({ answer = if (show) it else "" }, { note = (it.message ?: "Не получилось связаться с ИИ") to true })
        }
    }

    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Спросить ИИ", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
        Text(
            "Запрос собирается из цифр этого экрана на текущий момент. В нём только суммы по категориям, округлённые до евро: без названий магазинов, дат операций и реквизитов.",
            style = MaterialTheme.typography.bodySmall, color = muted,
        )
        if (assistant != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Switch(checked = !state.aiDailyOff, onCheckedChange = { onSetAutoAdvice(it) })
                Text("Каждое утро спрашивать совет у Groq", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
        } else {
            Text("Ключ Groq не задан (его можно ввести в настройках). Запросы можно скопировать и вставить в любой чат с ИИ.", style = MaterialTheme.typography.bodySmall, color = muted)
        }
        if (state.aiDaily.isNotBlank()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Совет ИИ" + (state.aiDailyDate?.let { " · ${it.format(dayMonth)}" } ?: ""), style = MaterialTheme.typography.titleSmall)
                    Text(state.aiDaily, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (assistant != null) Button(enabled = !busy, onClick = { run(show = false) { it.daily(today) } }) { Text("Совет на сегодня") }
            TextButton(onClick = { copy(PromptKind.DAILY) }) { Text("Скопировать запрос на сегодня") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (assistant != null) Button(enabled = !busy, onClick = { run { it.report(today) } }) { Text("Разбор периода") }
            TextButton(onClick = { copy(PromptKind.PERIOD) }) { Text("Скопировать запрос на разбор") }
        }
        OutlinedTextField(
            value = question, onValueChange = { question = it.take(500) }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Свой вопрос") }, placeholder = { Text("Например: на чём проще всего сэкономить 200 € до зарплаты?") },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (assistant != null) Button(enabled = !busy && question.isNotBlank(), onClick = { run { it.answer(today, question) } }) { Text("Спросить") }
            TextButton(enabled = question.isNotBlank(), onClick = { copy(PromptKind.QUESTION) }) { Text("Скопировать запрос с вопросом") }
        }
        if (busy) Text("Жду ответа ИИ…", style = MaterialTheme.typography.bodyMedium, color = muted)
        note?.let { (text, failed) -> Text(text, style = MaterialTheme.typography.bodyMedium, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
        if (answer.isNotBlank()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Ответ ИИ", style = MaterialTheme.typography.titleSmall)
                    Text(answer, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
