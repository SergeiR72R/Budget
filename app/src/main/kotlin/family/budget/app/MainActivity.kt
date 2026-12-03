package family.budget.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import family.budget.app.notify.DailyWorker
import family.budget.app.sms.SmsInbox
import family.budget.app.ui.AppRoot
import family.budget.app.ui.BudgetTheme
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repository = (application as BudgetApp).repository
        runCatching { DailyWorker.schedule(applicationContext) }
        setContent { BudgetTheme { AppRoot(repository) } }
    }

    override fun onResume() {
        super.onResume()
        // Дочитываем SMS, пришедшие, пока приложение было закрыто.
        if (SmsInbox.hasPermission(this)) {
            val context = applicationContext
            thread { runCatching { SmsInbox.handle(context, SmsInbox.read(context, SmsInbox.RECENT_DAYS), notify = false) } }
        }
    }
}
