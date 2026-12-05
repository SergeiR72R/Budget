package family.budget.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import family.budget.app.sync.SyncEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/** Раздел настроек «Семья»: общий бюджет на двух телефонах. */
@Composable
fun FamilySection(sync: SyncEngine, onLogin: () -> Unit) {
    val status by sync.status.collectAsState()
    val scope = rememberCoroutineScope()
    val muted = MaterialTheme.colorScheme.outline

    Text("Семья", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
    when {
        !status.available -> Text("Обмен между телефонами в этой сборке не настроен.", style = MaterialTheme.typography.bodyMedium, color = muted)
        status.account == null -> {
            Text(
                "Чтобы бюджет был одинаковым на обоих телефонах, войдите на каждом под одной семейной почтой и паролем. Если такого аккаунта ещё нет, он будет создан.",
                style = MaterialTheme.typography.bodyMedium, color = muted,
            )
            status.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            Button(onClick = onLogin, modifier = Modifier.padding(vertical = 8.dp)) { Text("Войти в семейный аккаунт") }
        }
        else -> {
            val last = status.lastSyncMillis.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(dayMonthTime) }
            Text(
                if (last != null) "Бюджет общий на обоих телефонах. Последний обмен: $last" else "Семейный аккаунт подключён, первый обмен ещё не прошёл.",
                style = MaterialTheme.typography.bodyMedium, color = muted,
            )
            status.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !status.busy, onClick = { scope.launch(Dispatchers.IO) { sync.sync() } }) {
                    Text(if (status.busy) "Обмен…" else "Обновить сейчас")
                }
                TextButton(onClick = { sync.disconnect() }) { Text("Выйти", color = MaterialTheme.colorScheme.error) }
            }
            Text("Аккаунт: ${status.account}", style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
}

/** Полноэкранная форма входа в семейный аккаунт. */
@Composable
fun FamilyLogin(sync: SyncEngine, padding: PaddingValues, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    BackHandler(onBack = onDone)
    Column(Modifier.padding(padding).padding(16.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Семейный аккаунт", style = MaterialTheme.typography.headlineSmall)
        Text("Одна почта и один пароль на оба телефона. Письмо на почту не приходит — подойдёт любой ваш адрес.", color = MaterialTheme.colorScheme.outline)
        OutlinedTextField(
            value = email, onValueChange = { email = it }, label = { Text("Почта") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password, onValueChange = { password = it }, label = { Text("Пароль (не короче 6 символов)") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy && email.isNotBlank() && password.length >= 6,
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { sync.connect(email, password) } }
                        busy = false
                        result.fold(onSuccess = { onDone() }, onFailure = { error = it.message ?: "Не получилось войти" })
                    }
                },
            ) { Text(if (busy) "Вхожу…" else "Войти") }
            OutlinedButton(onClick = onDone) { Text("Отмена") }
        }
    }
}
