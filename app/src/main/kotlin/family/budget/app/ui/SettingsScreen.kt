package family.budget.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import family.budget.app.ai.Ai
import family.budget.app.ai.AiAssistant
import family.budget.app.data.AppState
import family.budget.app.data.BankSms
import family.budget.app.data.ImportSummary
import family.budget.app.data.SmsSummary
import family.budget.app.sync.SyncEngine
import family.budget.core.Money
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable
fun SettingsScreen(
    state: AppState,
    padding: PaddingValues,
    onSetBalance: (Long) -> Unit,
    onSetBuffer: (Long) -> Unit,
    importCsv: (String) -> ImportSummary,
    importSms: (List<BankSms>) -> SmsSummary,
    today: LocalDate,
    ai: Ai?,
    assistant: AiAssistant?,
    unknownPayees: Int,
    onImported: () -> Unit,
    sync: SyncEngine? = null,
    smsElsewhere: Boolean = false,
    onSetAutoAdvice: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editBalance by remember { mutableStateOf(false) }
    var editBuffer by remember { mutableStateOf(false) }
    var editKey by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // Sparkasse отдаёт CSV в ISO-8859-1.
                    val text = context.contentResolver.openInputStream(uri)!!.use { String(it.readBytes(), Charsets.ISO_8859_1) }
                    importCsv(text)
                }
            }
            busy = false
            message = result.fold(
                onSuccess = { "Новых операций: ${it.added}\nСклеено с SMS: ${it.merged}\nУже были: ${it.skipped}\nНайдено регулярных платежей: ${it.suggestions}" to (it.suggestions > 0) },
                onFailure = { "Не получилось прочитать файл: ${it.message ?: it.javaClass.simpleName}" to false },
            )
        }
    }

    if (editBalance) {
        AmountEditor("Остаток на счёте", state.balanceCents.takeIf { state.balanceDate != null }, padding, onDismiss = { editBalance = false }) { onSetBalance(it); editBalance = false }
        return
    }
    if (editBuffer) {
        AmountEditor("Подушка", state.bufferCents, padding, hint = "Ниже этой суммы остаток опускаться не должен", onDismiss = { editBuffer = false }) { onSetBuffer(it); editBuffer = false }
        return
    }
    if (editKey && ai != null) {
        TextEditor(
            "Ключ Groq", "Ключ (начинается с gsk_)", padding, secret = true,
            hint = "Хранится только на этом телефоне в зашифрованном виде",
            onDismiss = { editKey = false },
        ) { ai.setKey(it); editKey = false }
        return
    }
    if (login && sync != null) {
        FamilyLogin(sync, padding) { login = false }
        return
    }
    message?.let { (text, hasSuggestions) ->
        AlertDialog(
            onDismissRequest = { message = null },
            title = { Text("Импорт выписки") },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = { message = null; if (hasSuggestions) onImported() }) { Text(if (hasSuggestions) "К платежам" else "Понятно") }
            },
        )
    }

    Column(Modifier.padding(padding).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Настройки", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
        Setting("Остаток на счёте", state.balanceDate?.let { "${Money.format(state.balanceCents)} на ${it.format(dayMonth)}" } ?: "Не задан") { editBalance = true }
        Setting("Подушка", "${Money.format(state.bufferCents)} — прогноз предупреждает, если остаток опустится ниже") { editBuffer = true }
        Setting("Доходы: зарплата, Kindergeld, пособие", "Сумма, день и дата первой выплаты меняются на вкладке «Платежи»", onClick = onImported)

        SmsSection(state, importSms, smsElsewhere)
        if (sync != null) FamilySection(sync, onLogin = { login = true })

        Text("Выписка Sparkasse", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
        Text(
            "В онлайн-банке: Umsätze → Export → CSV-CAMT. Приложение добавит операции, определит категории и найдёт регулярные платежи. Повторный импорт дубликатов не создаёт.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline,
        )
        Button(enabled = !busy, onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.padding(vertical = 8.dp)) {
            Text(if (busy) "Читаю файл…" else "Выбрать файл CSV")
        }
        val needReview = state.transactions.count { it.isExpense && it.needsReview }
        Text("Операций в журнале: ${state.transactions.size}" + if (needReview > 0) " · без уверенной категории: $needReview" else "", style = MaterialTheme.typography.bodyMedium)
        if (ai != null && assistant != null) AiSection(state, ai, assistant, today, unknownPayees, onEditKey = { editKey = true }, onSetAutoAdvice = onSetAutoAdvice)
        Text("", Modifier.padding(bottom = 16.dp))
    }
}

@Composable
private fun Setting(title: String, value: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
    }
    HorizontalDivider()
}
