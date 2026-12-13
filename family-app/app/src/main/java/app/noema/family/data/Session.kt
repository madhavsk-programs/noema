package app.noema.family.data

import android.content.Context

/** Sign-in and preferences kept on this phone. */
class Session(context: Context) {
    private val sp = context.getSharedPreferences("noema_family", Context.MODE_PRIVATE)

    var server: String
        get() = sp.getString("server", "http://192.168.1.10:8000")!!
        set(v) = sp.edit().putString("server", v).apply()

    var token: String?
        get() = sp.getString("token", null)
        set(v) = sp.edit().putString("token", v).apply()

    var babyId: String?
        get() = sp.getString("baby_id", null)
        set(v) = sp.edit().putString("baby_id", v).apply()

    /** Accessibility: read new alerts aloud. */
    var speakAlerts: Boolean
        get() = sp.getBoolean("speak_alerts", false)
        set(v) = sp.edit().putBoolean("speak_alerts", v).apply()

    /** True once the person chose read-aloud themselves (so the caregiver default doesn't override it). */
    var speakChosen: Boolean
        get() = sp.getBoolean("speak_chosen", false)
        set(v) = sp.edit().putBoolean("speak_chosen", v).apply()

    /** Accessibility: larger text and controls on top of the system font size. */
    var largeText: Boolean
        get() = sp.getBoolean("large_text", false)
        set(v) = sp.edit().putBoolean("large_text", v).apply()
}
