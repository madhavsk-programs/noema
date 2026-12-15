package app.noema.family.push

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.ui.Ink
import app.noema.family.ui.Orange

/**
 * Escalation step "ring": nobody has answered an urgent alert, so every phone rings like an
 * incoming call (full screen, alarm sound, vibration) until someone says "I'm going".
 */
object Ring {
    const val CHANNEL = "noema_ring"

    /** The alert ringing now (the same alert arrives by push and by the live connection: ring once). */
    @Volatile var ringing: String? = null
    @Volatile internal var screen: java.lang.ref.WeakReference<RingActivity>? = null

    /** Urgent and emergency alerts go straight to the full-screen alarm (no small notification first). */
    fun isFullScreen(severity: String) = severity == "urgent" || severity == "emergency"

    /** Stop the ring screen for this alert (someone is with the baby, or the alert is over). */
    fun dismiss(alertId: String) {
        if (alertId.isNotBlank() && ringing != null && ringing != alertId) return
        screen?.get()?.closeFromElsewhere()
    }

    fun show(context: Context, alertId: String, title: String, body: String) {
        if (alertId.isNotBlank() && ringing == alertId && screen?.get() != null) return
        ringing = alertId
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(android.app.NotificationChannel(CHANNEL, context.getString(R.string.channel_ring),
                NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null) // the ring screen plays the alarm itself
                enableVibration(false)
            })
        }
        val intent = Intent(context, RingActivity::class.java)
            .putExtra("alert_id", alertId).putExtra("title", title).putExtra("body", body)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(context, alertId.hashCode(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_noema)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .setOngoing(true)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(RING_ID, n) }
        // If the app is open, show the ring screen straight away.
        runCatching { context.startActivity(intent) }
    }

    /** Escalation step "hospital": a notification that opens maps searching nearby children's hospitals. */
    fun hospital(context: Context, title: String, body: String) {
        val maps = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode("children's hospital emergency")))
        val pi = PendingIntent.getActivity(context, 7, maps, PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, Push.CHANNEL_URGENT)
            .setSmallIcon(R.drawable.ic_noema)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setContentIntent(pi)
            .addAction(0, context.getString(R.string.open_maps), pi)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(HOSPITAL_ID, n) }
    }

    const val RING_ID = 4242
    private const val HOSPITAL_ID = 4243
}

class RingActivity : ComponentActivity() {
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        Ring.screen = java.lang.ref.WeakReference(this)
        val alertId = intent.getStringExtra("alert_id").orEmpty()
        val title = intent.getStringExtra("title").orEmpty()
        val body = intent.getStringExtra("body").orEmpty()
        startAlarm()
        setContent {
            Column(
                Modifier.fillMaxSize().background(Ink).padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(title, color = Orange, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
                Text(body, color = Color.White, fontSize = 20.sp, textAlign = TextAlign.Center)
                Button(
                    onClick = {
                        if (alertId.isNotBlank()) AppState.acknowledge(alertId)
                        close()
                    },
                    modifier = Modifier.fillMaxWidth().height(80.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Ink),
                ) { Text(getString(R.string.im_going), fontSize = 24.sp, fontWeight = FontWeight.Bold) }
                OutlinedButton(onClick = ::close, modifier = Modifier.fillMaxWidth().height(60.dp)) {
                    Text(getString(R.string.silence), color = Color.White, fontSize = 18.sp)
                }
            }
        }
    }

    private fun startAlarm() {
        ringtone = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            if (Build.VERSION.SDK_INT >= 28) isLooping = true
            play()
        }
        vibrator = getSystemService(Vibrator::class.java)?.also {
            it.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0))
        }
    }

    private fun close() {
        ringtone?.stop()
        vibrator?.cancel()
        NotificationManagerCompat.from(this).cancel(Ring.RING_ID)
        Ring.ringing = null
        finish()
    }

    internal fun closeFromElsewhere() = runOnUiThread { close() }

    override fun onDestroy() {
        ringtone?.stop()
        vibrator?.cancel()
        super.onDestroy()
    }
}
