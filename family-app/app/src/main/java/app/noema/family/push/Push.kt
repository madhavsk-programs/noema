package app.noema.family.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.noema.family.BuildConfig
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.ui.MainActivity
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Push alerts through Firebase Cloud Messaging, so they arrive with the app closed.
 * Firebase is configured from secrets/google-services.json at build time (see app/build.gradle.kts);
 * without it, alerts still arrive live while the app is open.
 */
object Push {
    const val CHANNEL_URGENT = "noema_alerts"
    const val CHANNEL_QUIET = "noema_updates"
    private const val TAG = "NoemaPush"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var app: Context
    var enabled = false
        private set

    fun init(context: Context) {
        app = context.applicationContext
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_URGENT, app.getString(R.string.channel_alerts),
            NotificationManager.IMPORTANCE_HIGH).apply {
            description = app.getString(R.string.channel_alerts_desc)
            enableVibration(true)
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        })
        nm.createNotificationChannel(NotificationChannel(CHANNEL_QUIET, app.getString(R.string.channel_updates),
            NotificationManager.IMPORTANCE_DEFAULT))
        if (BuildConfig.FIREBASE_APP_ID.isBlank()) return
        runCatching {
            if (FirebaseApp.getApps(app).isEmpty()) {
                FirebaseApp.initializeApp(app, FirebaseOptions.Builder()
                    .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                    .setApiKey(BuildConfig.FIREBASE_API_KEY)
                    .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                    .setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID)
                    .build())
            }
            enabled = true
        }.onFailure { Log.w(TAG, "Firebase setup failed; push disabled", it) }
    }

    /** Send this phone's push token to the backend (after sign-in, and whenever it changes). */
    fun register() {
        if (!enabled) return
        FirebaseMessaging.getInstance().token.addOnSuccessListener { t -> upload(t) }
    }

    fun upload(token: String) {
        val api = AppState.api ?: return
        scope.launch { runCatching { api.registerPushToken(token) }.onFailure { Log.w(TAG, "token upload failed", it) } }
    }

    /** Silence an alert at once: someone is with the baby. Cancelling the notification stops its alarm sound
     * (it kept ringing for seconds after "I'm with the baby"). Alarm-channel notifications from a push the system
     * showed while the app was closed are cancelled too, since their ids are not ours. */
    fun silence(alertId: String) {
        Ring.dismiss(alertId)
        if (!::app.isInitialized) return
        val nm = app.getSystemService(NotificationManager::class.java)
        runCatching { nm.cancel(alertId.hashCode()) }
        runCatching { nm.cancel(Ring.RING_ID) }
        runCatching { nm.activeNotifications.filter { it.notification.channelId == CHANNEL_URGENT }.forEach { nm.cancel(it.tag, it.id) } }
    }

    /** Shows an alert as a system notification (used while the app is open, and for data messages). */
    fun show(context: Context, id: String, title: String, body: String, severity: String) {
        val urgent = severity == "urgent" || severity == "emergency"
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, if (urgent) CHANNEL_URGENT else CHANNEL_QUIET)
            .setSmallIcon(R.drawable.ic_noema)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(if (urgent) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(if (urgent) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id.hashCode(), n) }
    }
}

class NoemaMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) = Push.upload(token)

    /** Notification messages arrive here only while the app is in the foreground. */
    override fun onMessageReceived(message: RemoteMessage) {
        // Alerts stopped on this phone: no alarm, sound or voice until the person starts them again.
        if (app.noema.family.data.AppState.session.alertsPaused) return
        val n = message.notification
        val data = message.data
        when (data["kind"]) {
            "routine" -> if (app.noema.family.data.AppState.session.speakAlerts) Speaker.say(n?.title ?: data["title"].orEmpty())
            // Medicine time: read the medicine and amount aloud (picture-and-voice reminder), then refresh today's doses.
            "dose" -> {
                if (app.noema.family.data.AppState.session.speakAlerts)
                    Speaker.say((n?.title ?: data["title"].orEmpty()) + ". " + (n?.body ?: data["body"].orEmpty()))
                CoroutineScope(Dispatchers.Main).launch { runCatching { app.noema.family.data.AppState.refreshCare() } }
            }
            "medicine_update" -> {
                if (app.noema.family.data.AppState.session.speakAlerts)
                    Speaker.say((n?.title ?: data["title"].orEmpty()) + ". " + (n?.body ?: data["body"].orEmpty()))
                CoroutineScope(Dispatchers.Main).launch { runCatching { app.noema.family.data.AppState.refreshCare() } }
            }
            // A voice note: read its (translated) text aloud for caregivers who prefer listening.
            "voice_note" -> if (app.noema.family.data.AppState.session.speakAlerts)
                Speaker.say((n?.title ?: data["title"].orEmpty()) + ". " + (n?.body ?: data["body"].orEmpty()))
            "ring" -> return Ring.show(this, data["alert_id"].orEmpty(), data["title"].orEmpty(), data["body"].orEmpty())
            "hospital" -> return Ring.hospital(this, data["title"].orEmpty(), data["body"].orEmpty())
        }
        val severity = data["severity"] ?: "urgent"
        if (data["kind"] in setOf(null, "alert") && Ring.isFullScreen(severity)) {
            return Ring.show(this, data["alert_id"] ?: message.messageId ?: "noema",
                n?.title ?: data["title"] ?: getString(R.string.app_name), n?.body ?: data["body"].orEmpty())
        }
        Push.show(this, data["alert_id"] ?: message.messageId ?: "noema",
            n?.title ?: data["title"] ?: getString(R.string.app_name), n?.body ?: data["body"].orEmpty(),
            data["severity"] ?: "urgent")
    }
}
