package app.noema.family.push

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.noema.family.R
import app.noema.family.ui.MainActivity
import org.json.JSONObject

/**
 * The emergency medical card as a silent, ongoing notification that is fully visible on the
 * lock screen, so anyone helping the baby (or a paramedic) can read it without unlocking.
 */
object LockCard {
    private const val CHANNEL = "noema_card"
    private const val ID = 7_112

    fun text(context: Context, card: JSONObject): String = buildString {
        fun list(key: String) = card.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        fun opt(key: String) = card.optString(key).takeIf { it.isNotBlank() && it != "null" }
        appendLine(context.getString(R.string.card_line_age, card.optString("name"), card.optString("age")))
        opt("blood_group")?.let { appendLine(context.getString(R.string.card_blood, it)) }
        appendLine(context.getString(R.string.card_allergies, list("allergies").ifEmpty { listOf(context.getString(R.string.none_known)) }.joinToString()))
        list("conditions").takeIf { it.isNotEmpty() }?.let { appendLine(context.getString(R.string.card_conditions, it.joinToString())) }
        card.optJSONArray("medicines")?.let { a ->
            if (a.length() > 0) appendLine(context.getString(R.string.card_medicines,
                (0 until a.length()).joinToString("; ") { a.getJSONObject(it).let { m -> m.optString("name") + " " + m.optString("dose") } }))
        }
        if (card.has("weight_kg") && !card.isNull("weight_kg")) appendLine(context.getString(R.string.card_weight, card.optDouble("weight_kg")))
        opt("doctor_name")?.let { appendLine(context.getString(R.string.card_doctor, it, opt("doctor_phone") ?: "")) }
        card.optJSONArray("contacts")?.let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let { c -> appendLine("${c.optString("name")}: ${c.optString("phone")}") }
        }
        append(context.getString(R.string.card_emergency_number))
    }.trim()

    fun show(context: Context, card: JSONObject) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.emergency_card),
            NotificationManager.IMPORTANCE_LOW).apply { lockscreenVisibility = Notification.VISIBILITY_PUBLIC; setShowBadge(false) })
        val body = text(context, card)
        val open = PendingIntent.getActivity(context, ID, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_noema)
            .setContentTitle(context.getString(R.string.card_title, card.optString("name")))
            .setContentText(body.lineSequence().take(2).joinToString(" · "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(ID, n) }
    }

    fun hide(context: Context) = NotificationManagerCompat.from(context).cancel(ID)
}
