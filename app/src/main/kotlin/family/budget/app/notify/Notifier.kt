package family.budget.app.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import family.budget.app.MainActivity
import family.budget.app.R
import family.budget.core.Alert

object Notifier {
    private const val STATUS = "status"
    private const val ALERTS = "alerts"

    fun show(context: Context, alerts: List<Alert>) {
        if (alerts.isEmpty()) return
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        val system = context.getSystemService(NotificationManager::class.java)
        system.createNotificationChannel(NotificationChannel(STATUS, "Сколько можно тратить", NotificationManager.IMPORTANCE_LOW))
        system.createNotificationChannel(NotificationChannel(ALERTS, "Предупреждения", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        for (alert in alerts) {
            val notification = NotificationCompat.Builder(context, if (alert.urgent) ALERTS else STATUS)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(alert.title)
                .setContentText(alert.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(alert.text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setPriority(if (alert.urgent) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
                .build()
            try {
                manager.notify(alert.id.hashCode(), notification)
            } catch (_: SecurityException) {
                // Разрешение отозвали между проверкой и показом.
            }
        }
    }
}
