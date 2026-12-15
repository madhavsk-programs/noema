"""Lullabies that sound like songs: the voice (sung softly by ElevenLabs v3, or read in the family's copied voice
by Kyutai Pocket TTS) over a quiet music-box tune of the traditional melody. Pure Python, no audio libraries.

The melodies are traditional and in the public domain ("Twinkle, Twinkle" is the 18th-century French tune
"Ah! vous dirai-je, maman"); the other songs get a gentle generic lullaby pattern.
"""

from __future__ import annotations

import io
import math
import struct
import wave

RATE = 24_000

# MIDI notes: (note, beats). One beat = BEAT seconds.
_TWINKLE = [(60, 1), (60, 1), (67, 1), (67, 1), (69, 1), (69, 1), (67, 2), (65, 1), (65, 1), (64, 1), (64, 1), (62, 1),
            (62, 1), (60, 2), (67, 1), (67, 1), (65, 1), (65, 1), (64, 1), (64, 1), (62, 2), (67, 1), (67, 1), (65, 1),
            (65, 1), (64, 1), (64, 1), (62, 2)]
_GENTLE = [(60, 1), (64, 1), (67, 1), (64, 1), (65, 1), (69, 1), (72, 1), (69, 1), (67, 1), (71, 1), (74, 1), (71, 1),
           (60, 1), (64, 1), (67, 2)]
MELODIES = {"twinkle": _TWINKLE}
BEAT = 0.62


def _music_box(seconds: float, song: str, gain: float = 0.16) -> list[float]:
    """A soft music box (sine with two quiet overtones and a bell-like decay), looped to `seconds`, faded out."""
    notes = MELODIES.get(song, _GENTLE)
    n = int(seconds * RATE)
    out = [0.0] * n
    t0 = 0.0
    while int(t0 * RATE) < n:
        for midi, beats in notes:
            start = int(t0 * RATE)
            if start >= n:
                break
            f = 440.0 * 2 ** ((midi + 12 - 69) / 12)  # one octave up: music-box register
            length = min(int(1.6 * RATE), n - start)
            w = 2 * math.pi * f / RATE
            for i in range(length):
                env = math.exp(-3.2 * i / RATE)
                out[start + i] += gain * env * (math.sin(w * i) + 0.25 * math.sin(2 * w * i) + 0.08 * math.sin(3 * w * i))
            t0 += beats * BEAT
    fade = int(1.5 * RATE)
    for i in range(max(0, n - fade), n):
        out[i] *= (n - i) / fade
    return out


def pcm16_from_wav(data: bytes) -> bytes:
    """The raw 16-bit samples of a WAV (also a streamed one whose header sizes are unknown)."""
    i = data.find(b"data")
    return data[i + 8:] if i >= 0 else data


def mix_wav(voice_pcm16: bytes, song: str, lead_in: float = 1.2, tail: float = 2.0) -> bytes:
    """The voice (24 kHz mono 16-bit) over the music box, as a WAV file."""
    voice = struct.unpack(f"<{len(voice_pcm16) // 2}h", voice_pcm16[: len(voice_pcm16) // 2 * 2])
    start = int(lead_in * RATE)
    total = start + len(voice) + int(tail * RATE)
    box = _music_box(total / RATE, song)
    samples = bytearray()
    for i in range(total):
        v = voice[i - start] / 32768.0 if start <= i < start + len(voice) else 0.0
        x = max(-1.0, min(1.0, v * 0.95 + box[i]))
        samples += struct.pack("<h", int(x * 32767))
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(bytes(samples))
    return buf.getvalue()
