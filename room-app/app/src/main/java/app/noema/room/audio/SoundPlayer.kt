package app.noema.room.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Plays soothing sounds on the room phone, generated on the phone (no audio files needed):
 *  - white noise (soft, low-passed)
 *  - shushing (noise with a slow "shh" rhythm)
 *  - lullaby: "Twinkle, Twinkle, Little Star" (traditional, public domain) as soft tones
 *  - the parent's own voice (`parent_voice`): a recording or ElevenLabs clip from the backend,
 *    played on repeat with a short pause between ([playFile]).
 */
class SoundPlayer {
    @Volatile private var playing = false
    private var thread: Thread? = null

    val isPlaying: Boolean get() = playing

    fun play(sound: String, volume: Double, durationSeconds: Double?) {
        stop()
        playing = true
        thread = Thread({
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(RATE)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.setVolume(volume.toFloat().coerceIn(0f, 1f))
            track.play()
            val end = durationSeconds?.let { System.currentTimeMillis() + (it * 1000).toLong() }
            try {
                when (sound) {
                    "lullaby" -> while (playing && !over(end)) lullaby(track, end)
                    "shush" -> noise(track, end, shush = true)
                    else -> noise(track, end, shush = false) // white_noise and anything unknown
                }
            } finally {
                track.stop()
                track.release()
                playing = false
            }
        }, "noema-sound-out").apply { start() }
    }

    /** Plays an audio file (the parent's voice) on repeat until [durationSeconds] or [stop]. */
    fun playFile(path: String, volume: Double, durationSeconds: Double?) {
        stop()
        playing = true
        thread = Thread({
            val end = durationSeconds?.let { System.currentTimeMillis() + (it * 1000).toLong() }
            try {
                while (playing && !over(end)) {
                    val mp = android.media.MediaPlayer()
                    try {
                        mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        mp.setDataSource(path)
                        mp.setVolume(volume.toFloat().coerceIn(0f, 1f), volume.toFloat().coerceIn(0f, 1f))
                        mp.prepare()
                        mp.start()
                        while (playing && mp.isPlaying && !over(end)) Thread.sleep(200)
                        if (mp.isPlaying) mp.stop()
                    } finally {
                        mp.release()
                    }
                    var pause = 0
                    while (playing && !over(end) && pause < 20) { Thread.sleep(100); pause++ }  // 2 s between repeats
                }
            } catch (_: InterruptedException) {
            } finally {
                playing = false
            }
        }, "noema-voice-out").apply { start() }
    }

    fun stop() {
        playing = false
        thread?.join(1000)
        thread = null
    }

    private fun over(end: Long?) = end != null && System.currentTimeMillis() > end

    private fun noise(track: AudioTrack, end: Long?, shush: Boolean) {
        val buf = ShortArray(RATE / 10)
        var lp = 0.0
        var t = 0L
        while (playing && !over(end)) {
            for (i in buf.indices) {
                val white = Random.nextDouble(-1.0, 1.0)
                lp += 0.15 * (white - lp) // gentle low-pass: softer than raw white noise
                val env = if (shush) 0.35 + 0.65 * (0.5 + 0.5 * sin(2 * PI * t / (RATE * 1.6))) else 1.0
                val v = (if (shush) white * 0.6 else lp * 2.2) * env
                buf[i] = (v.coerceIn(-1.0, 1.0) * 9000).toInt().toShort()
                t++
            }
            track.write(buf, 0, buf.size)
        }
    }

    private fun lullaby(track: AudioTrack, end: Long?) {
        // note (semitones from C5), beats; "Twinkle, Twinkle, Little Star"
        val c = 0; val d = 2; val e = 4; val f = 5; val g = 7; val a = 9
        val melody = listOf(
            c to 1, c to 1, g to 1, g to 1, a to 1, a to 1, g to 2,
            f to 1, f to 1, e to 1, e to 1, d to 1, d to 1, c to 2,
            g to 1, g to 1, f to 1, f to 1, e to 1, e to 1, d to 2,
            g to 1, g to 1, f to 1, f to 1, e to 1, e to 1, d to 2,
            c to 1, c to 1, g to 1, g to 1, a to 1, a to 1, g to 2,
            f to 1, f to 1, e to 1, e to 1, d to 1, d to 1, c to 2,
        )
        val beat = 0.55
        for ((semi, beats) in melody) {
            if (!playing || over(end)) return
            val freq = 523.25 * Math.pow(2.0, semi / 12.0) / 2 // one octave lower: warmer
            val n = (RATE * beat * beats).toInt()
            val buf = ShortArray(n)
            for (i in 0 until n) {
                val tt = i.toDouble() / RATE
                val env = (1 - exp(-tt * 30)) * exp(-tt * 2.2)
                val v = sin(2 * PI * freq * tt) * 0.8 + sin(4 * PI * freq * tt) * 0.15
                buf[i] = (v * env * 12000).toInt().toShort()
            }
            track.write(buf, 0, n)
        }
        val gap = ShortArray(RATE)
        track.write(gap, 0, gap.size)
    }

    companion object {
        private const val RATE = 22_050
    }
}
