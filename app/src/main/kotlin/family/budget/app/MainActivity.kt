package family.budget.app

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import family.budget.app.ai.GroqAi
import family.budget.app.notify.DailyWorker
import family.budget.app.sms.SmsInbox
import family.budget.app.ui.AppRoot
import family.budget.app.ui.BudgetTheme
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private val askSms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { readSms(SmsInbox.HISTORY_DAYS) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as BudgetApp
        val ai = GroqAi(applicationContext)
        runCatching { DailyWorker.schedule(applicationContext) }

        val prefs = getSharedPreferences("setup", Context.MODE_PRIVATE)
        if (!prefs.getBoolean(FIRST_RUN_DONE, false)) {
            prefs.edit().putBoolean(FIRST_RUN_DONE, true).apply()
            // Ключ ИИ из предустановок сразу уходит в зашифрованное хранилище.
            if (!ai.hasKey) app.preset?.aiKey?.let { key -> runCatching { ai.setKey(key) } }
            // Разрешение на SMS спрашиваем сразу: без него остаток не обновляется сам.
            if (!SmsInbox.hasPermission(this)) {
                askSms.launch(buildList {
                    add(Manifest.permission.READ_SMS)
                    add(Manifest.permission.RECEIVE_SMS)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                }.toTypedArray())
            }
        }
        setContent { BudgetTheme { AppRoot(app.repository, ai = ai) } }
    }

    override fun onResume() {
        super.onResume()
        // Дочитываем SMS, пришедшие, пока приложение было закрыто.
        readSms(SmsInbox.RECENT_DAYS)
    }

    private fun readSms(days: Long) {
        if (!SmsInbox.hasPermission(this)) return
        val context = applicationContext
        thread { runCatching { SmsInbox.handle(context, SmsInbox.read(context, days), notify = false) } }
    }

    private companion object {
        const val FIRST_RUN_DONE = "firstRunDone"
    }
}
