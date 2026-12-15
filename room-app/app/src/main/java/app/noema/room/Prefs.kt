package app.noema.room

import android.content.Context
import org.json.JSONArray

/** What the room phone remembers after pairing. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("noema_room", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = sp.getString("server", "") ?: ""
        set(v) = sp.edit().putString("server", v.trimEnd('/')).apply()

    var deviceToken: String
        get() = sp.getString("token", "") ?: ""
        set(v) = sp.edit().putString("token", v).apply()

    var deviceId: String
        get() = sp.getString("device_id", "") ?: ""
        set(v) = sp.edit().putString("device_id", v).apply()

    var babyId: String
        get() = sp.getString("baby_id", "") ?: ""
        set(v) = sp.edit().putString("baby_id", v).apply()

    /** Shown on the camera overlay ("Aarav · Asleep"). */
    var babyName: String
        get() = sp.getString("baby_name", "Baby") ?: "Baby"
        set(v) = sp.edit().putString("baby_name", v).apply()

    /** Zones from the parent app (set_zones command), as the contract's JSON array. */
    var zonesJson: String
        get() = sp.getString("zones", "[]") ?: "[]"
        set(v) = sp.edit().putString("zones", v).apply()

    // Parents' privacy and recording settings (contract DeviceSettings), pushed with set_settings.
    var snapshots: Boolean
        get() = sp.getBoolean("snapshots", true)
        set(v) = sp.edit().putBoolean("snapshots", v).apply()

    var eventClips: Boolean
        get() = sp.getBoolean("event_clips", false)
        set(v) = sp.edit().putBoolean("event_clips", v).apply()

    var rewindHours: Float
        get() = sp.getFloat("rewind_hours", 4f)
        set(v) = sp.edit().putFloat("rewind_hours", v).apply()

    var aloneMinutes: Float
        get() = sp.getFloat("alone_minutes", 5f)
        set(v) = sp.edit().putFloat("alone_minutes", v).apply()

    var setupDone: Boolean
        get() = sp.getBoolean("setup_done", false)
        set(v) = sp.edit().putBoolean("setup_done", v).apply()

    val isPaired: Boolean get() = deviceToken.isNotEmpty() && serverUrl.isNotEmpty()

    fun zones(): JSONArray = runCatching { JSONArray(zonesJson) }.getOrDefault(JSONArray())

    fun clear() = sp.edit().clear().apply()
}
