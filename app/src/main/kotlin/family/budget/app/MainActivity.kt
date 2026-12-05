package family.budget.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import family.budget.app.ai.GroqAi
import family.budget.app.notify.DailyWorker
import family.budget.app.sms.SmsInbox
import family.budget.app.ui.AppRoot
import family.budget.app.ui.BudgetTheme
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { readSms(SmsInbox.HISTORY_DAYS) }
    private val handler = Handler(Looper.getMainLooper())
    private var permissionsAsked = false

    /** Пока приложение открыто, раз в полминуты смотрим, не появилось ли что-то новое с другого телефона. */
    private val poll = object : Runnable {
        override fun run() {
            (application as BudgetApp).sync.request(delayMillis = 0)
            handler.postDelayed(this, POLL_MILLIS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as BudgetApp
        val ai = GroqAi(applicationContext)
        runCatching { DailyWorker.schedule(applicationContext) }

        val prefs = getSharedPreferences("setup", Context.MODE_PRIVATE)
        val firstRun = !prefs.getBoolean(FIRST_RUN_DONE, false)
        if (firstRun) {
            prefs.edit().putBoolean(FIRST_RUN_DONE, true).apply()
            // Ключ ИИ из предустановок сразу уходит в зашифрованное хранилище.
            if (!ai.hasKey) app.preset?.aiKey?.let { key -> runCatching { ai.setKey(key) } }
        }
        // При медленной сети не заставляем ждать: через несколько секунд спрашиваем разрешения в любом случае.
        if (firstRun) handler.postDelayed({ askFirstPermissions() }, FIRST_SYNC_WAIT_MILLIS)
        thread {
            // Семейный аккаунт из предустановок подключается сам; первый обмен покажет, читает ли SMS другой телефон.
            runCatching { app.preset?.cloud?.let { app.sync.connectPreset(it.email, it.password) } }
            if (firstRun) runOnUiThread { askFirstPermissions() }
        }
        setContent { BudgetTheme { AppRoot(app.repository, ai = ai, sync = app.sync, autoAdvice = true) } }
    }

    /** Разрешения спрашиваем сразу: SMS — только на телефоне, который их читает, уведомления — на обоих. */
    private fun askFirstPermissions() {
        if (permissionsAsked || isFinishing || isDestroyed) return
        permissionsAsked = true
        val app = application as BudgetApp
        val smsDevice = app.repository.state.value.smsDevice
        val smsElsewhere = smsDevice != null && smsDevice != app.sync.device
        val wanted = buildList {
            if (SmsInbox.supported(this@MainActivity) && !smsElsewhere) {
                add(Manifest.permission.READ_SMS)
                add(Manifest.permission.RECEIVE_SMS)
            }
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) runCatching { askPermissions.launch(wanted.toTypedArray()) }
    }

    override fun onResume() {
        super.onResume()
        // Дочитываем SMS, пришедшие, пока приложение было закрыто, и сверяемся с облаком.
        readSms(SmsInbox.RECENT_DAYS)
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, POLL_MILLIS)
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        super.onPause()
    }

    private fun readSms(days: Long) {
        val context = applicationContext
        thread {
            if (SmsInbox.hasPermission(context)) runCatching { SmsInbox.handle(context, SmsInbox.read(context, days), notify = false) }
            (application as BudgetApp).sync.request(delayMillis = 0)
        }
    }

    private companion object {
        const val FIRST_RUN_DONE = "firstRunDone"
        const val POLL_MILLIS = 30_000L
        const val FIRST_SYNC_WAIT_MILLIS = 6_000L
    }
}
