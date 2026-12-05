package family.budget.app.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import family.budget.app.BudgetApp
import family.budget.app.data.BankSms
import family.budget.app.data.SmsSummary
import family.budget.app.notify.Notifier
import family.budget.app.sync.SyncWorker
import family.budget.core.Alerts
import family.budget.core.Category
import family.budget.core.SmsParser
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** Чтение сообщений банка из входящих. Остальные SMS приложение не разбирает и нигде не хранит. */
object SmsInbox {
    /** При каждом открытии приложения дочитываем недавние сообщения — на случай, если уведомление о новом SMS не дошло. */
    const val RECENT_DAYS = 45L
    const val HISTORY_DAYS = 400L

    /** В варианте приложения без SMS (для второго телефона семьи) разрешение даже не объявлено. */
    fun supported(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().contains(Manifest.permission.READ_SMS)
    }.getOrDefault(true)

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun read(context: Context, days: Long): List<BankSms> {
        if (!hasPermission(context)) return emptyList()
        val since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days)
        val columns = arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE)
        val out = ArrayList<BankSms>()
        runCatching {
            context.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, columns, "${Telephony.Sms.DATE} >= ?", arrayOf(since.toString()), "${Telephony.Sms.DATE} ASC")?.use { c ->
                while (c.moveToNext()) {
                    val body = c.getString(1) ?: continue
                    val sender = c.getString(0)
                    if (SmsParser.looksLikeBankSms(sender, body)) out += BankSms(body, c.getLong(2), sender)
                }
            }
        }
        return out
    }

    /** Разобрать сообщения и, если это новое SMS, показать уведомление с пересчитанным лимитом. */
    fun handle(context: Context, messages: List<BankSms>, notify: Boolean): SmsSummary {
        val repository = (context.applicationContext as BudgetApp).repository
        val today = LocalDate.now()
        val old = repository.state.value
        val summary = repository.importSms(messages)
        if (notify && summary.newTransactions.isNotEmpty()) {
            val now = repository.state.value
            val status = Alerts.afterOperations(repository.forecast(old, today), repository.forecast(now, today), summary.newTransactions)
            // Лимиты подстраиваются под остаток, поэтому после покупки могут сдвинуться все; уведомляем только
            // о категориях самих новых операций.
            val touched = summary.newTransactions.mapTo(HashSet()) { it.category ?: Category.OTHER }
            val limits = Alerts.limits(
                repository.progress(old, today).filter { it.category in touched },
                repository.progress(now, today).filter { it.category in touched },
                repository.period(now, today),
            )
            Notifier.show(context, status + limits)
        }
        // Новое сразу отправляем второму телефону — даже если приложение сейчас закрыто.
        if (summary.added + summary.merged > 0) SyncWorker.enqueue(context)
        return summary
    }
}
