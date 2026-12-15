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

    /** Show the emergency medical card on the lock screen. */
    var lockCard: Boolean
        get() = sp.getBoolean("lock_card", false)
        set(v) = sp.edit().putBoolean("lock_card", v).apply()

    /** The app's language chosen in NOEMA (en, hi, ta); null = the phone's language. */
    var appLanguage: String?
        get() = sp.getString("app_language", null)
        set(v) = sp.edit().putString("app_language", v).apply()

    /** The AI tab reads each answer aloud (ElevenLabs voice when set up, else the phone's voice). */
    var aiSpeak: Boolean
        get() = sp.getBoolean("ai_speak", false)
        set(v) = sp.edit().putBoolean("ai_speak", v).apply()

    /** Alerts stopped on this phone (no alarms, sounds or read-aloud) until the person starts them again. */
    var alertsPaused: Boolean
        get() = sp.getBoolean("alerts_paused", false)
        set(v) = sp.edit().putBoolean("alerts_paused", v).apply()

    /** Read stories, answers and voice notes with the natural (ElevenLabs) voice when available. */
    var naturalVoice: Boolean
        get() = sp.getBoolean("natural_voice", true)
        set(v) = sp.edit().putBoolean("natural_voice", v).apply()
}
