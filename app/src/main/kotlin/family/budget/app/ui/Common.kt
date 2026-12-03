package family.budget.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import family.budget.core.Category
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import family.budget.core.Money
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ru = Locale("ru")
val dayMonth: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM", ru)
val dayMonthWeekday: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM, EE", ru)
val dayMonthTime: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM, HH:mm", ru)
val fullDate: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy", ru)
val monthYear: DateTimeFormatter = DateTimeFormatter.ofPattern("LLLL yyyy", ru)

fun LocalDate.relative(today: LocalDate): String = when (this) {
    today -> "сегодня"
    today.plusDays(1) -> "завтра"
    today.minusDays(1) -> "вчера"
    else -> format(dayMonthWeekday)
}

/** Значок категории: по нему строка узнаётся раньше, чем читается название. */
val Category.emoji: String
    get() = when (this) {
        Category.HOUSING -> "🏠"
        Category.LOANS -> "💳"
        Category.INSURANCE -> "🛡️"
        Category.CHILD -> "🧒"
        Category.TELECOM -> "📱"
        Category.GROCERIES -> "🛒"
        Category.DRUGSTORE -> "💊"
        Category.CAR -> "🚗"
        Category.TRANSPORT -> "🚌"
        Category.ONLINE -> "📦"
        Category.HOME_CLOTHES -> "👕"
        Category.SUBSCRIPTIONS -> "🔁"
        Category.LEISURE -> "☕"
        Category.TRAVEL -> "✈️"
        Category.CASH -> "💶"
        Category.FEES -> "🏦"
        Category.OTHER -> "🧾"
        Category.TRANSFER -> "↔️"
        Category.INCOME -> "💰"
    }

@Composable
fun CategoryBadge(category: Category?, modifier: Modifier = Modifier) {
    Box(
        modifier.padding(end = 12.dp).size(40.dp).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Text(category?.emoji ?: "❔", fontSize = 18.sp) }
}

@Composable
fun AmountRow(label: String, cents: Long, bold: Boolean = false, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(Money.format(cents), style = MaterialTheme.typography.bodyMedium, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal)
    }
}

/** Строка расчёта: сумма со знаком, чтобы было видно, что прибавляется, а что вычитается. */
@Composable
fun SignedRow(label: String, cents: Long, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(Money.format(cents, withSign = true), style = MaterialTheme.typography.bodyMedium)
    }
}

/** Полноэкранная форма ввода суммы в евро. [onConfirm] получает центы. */
@Composable
fun AmountEditor(title: String, initialCents: Long?, padding: PaddingValues, hint: String = "", onDismiss: () -> Unit, onConfirm: (Long) -> Unit) {
    var text by remember { mutableStateOf(initialCents?.let { "%.2f".format(Locale.GERMANY, it / 100.0) } ?: "") }
    val parsed = Money.parseInput(text)
    BackHandler(onBack = onDismiss)
    Column(Modifier.padding(padding).padding(16.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Сумма, €") },
            supportingText = { if (hint.isNotEmpty()) Text(hint) },
            isError = text.isNotBlank() && parsed == null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        FormButtons(saveEnabled = parsed != null, onDismiss = onDismiss, onSave = { onConfirm(parsed!!) })
    }
}

/** Полноэкранная форма для одной строки текста; [secret] скрывает введённое. */
@Composable
fun TextEditor(title: String, label: String, padding: PaddingValues, hint: String = "", secret: Boolean = false, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    BackHandler(onBack = onDismiss)
    Column(Modifier.padding(padding).padding(16.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(label) },
            supportingText = { if (hint.isNotEmpty()) Text(hint) },
            singleLine = true,
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text),
            modifier = Modifier.fillMaxWidth(),
        )
        FormButtons(saveEnabled = text.isNotBlank(), onDismiss = onDismiss, onSave = { onConfirm(text.trim()) })
    }
}

@Composable
fun FormButtons(saveEnabled: Boolean, onDismiss: () -> Unit, onSave: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = saveEnabled, onClick = onSave) { Text("Сохранить") }
        OutlinedButton(onClick = onDismiss) { Text("Отмена") }
    }
}

@Composable
fun <T> Picker(label: String, value: T, options: List<T>, title: (T) -> String, modifier: Modifier = Modifier, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text("$label: ${title(value)}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(title(option)) }, onClick = { open = false; onPick(option) })
            }
        }
    }
}
