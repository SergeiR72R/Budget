package family.budget.app.notify

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import family.budget.app.BudgetApp
import family.budget.app.ai.Ai
import family.budget.app.ai.AiAssistant
import family.budget.app.ai.GroqAi
import family.budget.app.data.Repository
import family.budget.core.Alert
import family.budget.app.sms.SmsInbox
import family.budget.core.Alerts
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/** Утренняя проверка: дочитать SMS, разобрать динамику трат, предупредить о крупных списаниях и о нехватке денег. */
class DailyWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val context = applicationContext
        runCatching { SmsInbox.handle(context, SmsInbox.read(context, SmsInbox.RECENT_DAYS), notify = false) }
        // Телефон без SMS получает свежие данные из облака.
        runCatching { (context as BudgetApp).sync.sync() }
        val repository = (context as BudgetApp).repository
        val state = repository.state.value
        if (state.balanceDate == null) return Result.success()
        val prefs = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
        val announced = prefs.getStringSet(ANNOUNCED, emptySet()).orEmpty()
        val today = LocalDate.now()
        val alerts = Alerts.daily(repository.forecast(state, today), announced) + listOfNotNull(morning(context, today))
        Notifier.show(context, alerts)
        // Храним только свежие ключи: старые даты больше не понадобятся.
        val keep = (announced + alerts.map { it.id }).filter { key ->
            val date = runCatching { LocalDate.parse(key.substringAfterLast('@')) }.getOrNull()
            date != null && date.isAfter(LocalDate.now().minusDays(10))
        }
        prefs.edit().putStringSet(ANNOUNCED, keep.toSet()).apply()
        return Result.success()
    }

    /** Утренний разбор трат; совет ИИ запрашивается сам, если это не выключено и его сегодня ещё нет. */
    private fun morning(context: Context, today: LocalDate): Alert? {
        val repository = (context as BudgetApp).repository
        val insight = repository.insight(repository.state.value, today) ?: return null
        runCatching { advise(repository, GroqAi(context), today) }
        val state = repository.state.value
        return Alerts.morning(insight, if (state.aiDailyDate == today) state.aiDaily else "")
    }

    companion object {
        /**
         * Запросить совет ИИ на сегодня, если он нужен: ключ есть, автозапрос не выключен, сегодняшнего совета ещё нет
         * (его мог уже получить второй телефон семьи). Возвращает true, если совет получен сейчас.
         */
        fun advise(repository: Repository, ai: Ai, today: LocalDate): Boolean {
            val state = repository.state.value
            if (state.aiDailyOff || state.aiDailyDate == today || !ai.hasKey) return false
            if (repository.insight(state, today) == null) return false
            AiAssistant(repository, ai).daily(today)
            return true
        }

        private const val ANNOUNCED = "announced"
        private const val HOUR = 9

        fun schedule(context: Context) {
            val now = LocalDateTime.now()
            var next = now.toLocalDate().atTime(HOUR, 0)
            if (!next.isAfter(now)) next = next.plusDays(1)
            val request = PeriodicWorkRequestBuilder<DailyWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(Duration.between(now, next).toMinutes(), TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("daily", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
