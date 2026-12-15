package app.noema.family.push

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Accessibility: reads alerts aloud (for caregivers who don't read, or when hands are busy).
 * Uses the phone's own text-to-speech, in the app's language (English or Hindi).
 * Natural voices (ElevenLabs, from the backend) are in NaturalVoice.
 */
object Speaker {
    private var tts: TextToSpeech? = null
    private var ready = false

    fun init(context: Context) {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                val locale = context.resources.configuration.locales[0]
                val ok = tts?.setLanguage(locale) ?: TextToSpeech.LANG_NOT_SUPPORTED
                if (ok < TextToSpeech.LANG_AVAILABLE) tts?.setLanguage(Locale.ENGLISH)
            }
        }
    }

    fun setLanguage(tag: String) {
        val ok = tts?.setLanguage(Locale.forLanguageTag(tag)) ?: TextToSpeech.LANG_NOT_SUPPORTED
        if (ok < TextToSpeech.LANG_AVAILABLE) tts?.setLanguage(Locale.ENGLISH)
    }

    fun stop() { tts?.stop() }

    fun say(text: String) {
        if (ready) tts?.speak(text, TextToSpeech.QUEUE_ADD, null, text.hashCode().toString())
    }
}
