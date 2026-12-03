package family.budget.app.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import family.budget.app.data.AppState
import family.budget.app.data.BankSms
import family.budget.app.data.SmsSummary
import family.budget.app.sms.SmsInbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/** Раздел настроек «SMS банка»: разрешение, состояние и загрузка истории. */
@Composable
fun SmsSection(state: AppState, importSms: (List<BankSms>) -> SmsSummary, elsewhere: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf(SmsInbox.hasPermission(context)) }
    var refused by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val muted = MaterialTheme.colorScheme.outline

    fun load() {
        busy = true
        scope.launch {
            val summary = withContext(Dispatchers.IO) { runCatching { importSms(SmsInbox.read(context, SmsInbox.HISTORY_DAYS)) } }
            busy = false
            result = summary.fold(
                onSuccess = { if (it.messages == 0) "Сообщений банка не найдено" else "Сообщений банка: ${it.messages} · новых операций: ${it.added} · склеено с выпиской: ${it.merged}" },
                onFailure = { "Не получилось прочитать SMS: ${it.message ?: it.javaClass.simpleName}" },
            )
        }
    }

    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = SmsInbox.hasPermission(context)
        refused = !granted
        if (granted) load()
    }
    // Разрешение могли выдать в системных настройках — проверяем при возвращении в приложение.
    LifecycleResumeEffect(Unit) {
        granted = SmsInbox.hasPermission(context)
        onPauseOrDispose { }
    }

    Text("SMS банка", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
    var here by remember { mutableStateOf(false) }
    if (!granted && elsewhere && !here) {
        Text(
            "SMS банка читает другой телефон семьи — остаток и операции приходят оттуда сами. Здесь ничего подключать не нужно.",
            style = MaterialTheme.typography.bodyMedium, color = muted,
        )
        if (SmsInbox.supported(context)) TextButton(onClick = { here = true }) { Text("Читать SMS и на этом телефоне") }
    } else if (!granted) {
        Text(
            "Приложение разбирает только сообщения «Umsatzwecker» от Sparkasse: по ним обновляется остаток и отмечаются списания. Сообщения остаются на телефоне.",
            style = MaterialTheme.typography.bodyMedium, color = muted,
        )
        Button(
            onClick = {
                val permissions = buildList {
                    add(Manifest.permission.READ_SMS)
                    add(Manifest.permission.RECEIVE_SMS)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                }
                request.launch(permissions.toTypedArray())
            },
            modifier = Modifier.padding(vertical = 8.dp),
        ) { Text("Разрешить чтение SMS") }
        run {
            Text(
                "Если Android не показывает запрос или отказывает: откройте «О приложении» → меню ⋮ → «Разрешить ограниченные настройки», затем в «Разрешениях» включите SMS. Так бывает у приложений, установленных из файла.",
                style = MaterialTheme.typography.bodySmall, color = if (refused) MaterialTheme.colorScheme.error else muted,
            )
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
                modifier = Modifier.padding(vertical = 8.dp),
            ) { Text("Открыть «О приложении»") }
        }
    } else {
        val last = state.lastSmsMillis.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(dayMonthTime) }
        Text(
            if (last != null) "SMS читаются. Последнее сообщение банка: $last" else "SMS читаются. Сообщений банка пока не было.",
            style = MaterialTheme.typography.bodyMedium, color = muted,
        )
        OutlinedButton(enabled = !busy, onClick = { load() }, modifier = Modifier.padding(vertical = 8.dp)) {
            Text(if (busy) "Читаю SMS…" else "Загрузить SMS за год")
        }
        result?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}
