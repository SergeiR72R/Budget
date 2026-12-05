package family.budget.app.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import family.budget.app.data.BankSms
import family.budget.core.SmsParser
import kotlin.concurrent.thread

/** Новое SMS: если оно от банка, сразу обновляем остаток и журнал. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull() ?: return
        val now = System.currentTimeMillis()
        // Длинное сообщение приходит несколькими частями — склеиваем их по отправителю.
        val messages = parts.filterNotNull().groupBy { it.originatingAddress }
            .map { (sender, list) -> BankSms(list.joinToString("") { it.messageBody.orEmpty() }, now, sender) }
            .filter { SmsParser.looksLikeBankSms(it.sender, it.body) }
        if (messages.isEmpty()) return
        val pending = goAsync()
        thread {
            try {
                // Прошлые сообщения нужны для сверки остатков: по ней видно, сколько банк не перечислил за «...».
                val earlier = SmsInbox.read(context.applicationContext, SmsInbox.RECENT_DAYS)
                SmsInbox.handle(context.applicationContext, earlier + messages, notify = true)
            } finally {
                pending.finish()
            }
        }
    }
}
