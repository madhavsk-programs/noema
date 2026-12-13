package app.noema.room

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class NoemaRoomApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_MONITOR, "Monitoring", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while this phone is watching the baby's room"
            }
        )
    }

    companion object {
        const val CHANNEL_MONITOR = "monitor"
    }
}
