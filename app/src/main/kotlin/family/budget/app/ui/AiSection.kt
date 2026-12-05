package family.budget.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import family.budget.app.ai.Ai
import family.budget.app.ai.AiAssistant
import family.budget.app.data.AppState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** Раздел настроек «ИИ-помощник»: ключ, категории для неизвестных получателей и разбор месяца. */
@Composable
fun AiSection(state: AppState, ai: Ai, assistant: AiAssistant, today: LocalDate, unknownPayees: Int, onEditKey: () -> Unit, onSetAutoAdvice: (Boolean) -> Unit = {}) {
    val scope = rememberCoroutineScope()
    var hasKey by remember { mutableStateOf(ai.hasKey) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val muted = MaterialTheme.colorScheme.outline

    fun run(action: () -> String) {
        busy = true
        message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(action) }
            busy = false
            message = result.fold({ it to false }, { (it.message ?: "Не получилось связаться с ИИ") to true })
        }
    }

    Text("ИИ-помощник", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
    Text(
        "Работает через Groq. Для категорий отправляются только названия магазинов и организаций с городом, для утреннего совета и разбора периода — только суммы по категориям. Имена, номер счёта и отдельные операции не отправляются.",
        style = MaterialTheme.typography.bodyMedium, color = muted,
    )
    if (!hasKey) {
        Button(onClick = onEditKey, modifier = Modifier.padding(vertical = 8.dp)) { Text("Ввести ключ Groq") }
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onEditKey) { Text("Заменить ключ") }
        TextButton(onClick = { ai.setKey(null); hasKey = false }) { Text("Удалить ключ", color = MaterialTheme.colorScheme.error) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Switch(checked = !state.aiDailyOff, onCheckedChange = onSetAutoAdvice)
        Text("Каждое утро спрашивать у Groq совет по тратам", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
    Button(enabled = !busy && unknownPayees > 0, onClick = { run { assistant.categorize() } }) {
        Text(if (unknownPayees > 0) "Определить категории: $unknownPayees" else "Неизвестных получателей нет")
    }
    OutlinedButton(enabled = !busy, onClick = { run { assistant.report(today); "Разбор готов — он показан ниже и на вкладке «Бюджет»." } }, modifier = Modifier.padding(vertical = 8.dp)) {
        Text("Разбор периода")
    }
    if (busy) Text("Жду ответа ИИ…", style = MaterialTheme.typography.bodyMedium, color = muted)
    message?.let { (text, failed) ->
        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    }
    AiReportCard(state)
}

/** Последний разбор месяца; пусто, пока его не запрашивали. */
@Composable
fun AiReportCard(state: AppState, modifier: Modifier = Modifier) {
    if (state.aiReport.isBlank()) return
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Разбор от ИИ" + (state.aiReportDate?.let { " · ${it.format(dayMonth)}" } ?: ""), style = MaterialTheme.typography.titleSmall)
            Text(state.aiReport, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
