#!/usr/bin/env python3
"""Synthesizes the meditation timer's gong: app/src/main/res/raw/gong.wav.

A struck singing bowl, made from first principles so it is short and clean: a fundamental and
two of a bowl's inharmonic partials, each a slowly beating pair of sines, each dying away
exponentially (the higher ones faster), with a soft few-millisecond strike and a smooth fade to
exact silence at the end. Mono, 16-bit PCM, 44.1 kHz, 2.8 s.

Deterministic: only the Python standard library, no randomness, so the same script always writes
the same bytes. Run it from anywhere:

    python3 tools/make_gong.py
"""

import math
import os
import struct
import wave

RATE = 44_100
SECONDS = 2.8
# The loudest sample, as a share of full scale: a little headroom, never a clipped sample.
PEAK = 0.89

FUNDAMENTAL = 392.0  # G4: carries on a phone speaker, still deep enough to feel like a bowl.

# (frequency ratio to the fundamental, amplitude, decay time constant in s, beat in Hz).
# The ratios are those of a struck bowl, not of a string; the beat is the bowl's slow shimmer.
PARTIALS = [
    (1.000, 1.00, 1.10, 0.9),
    (2.756, 0.42, 0.55, 1.7),
    (5.404, 0.16, 0.28, 2.3),
]

ATTACK = 0.006  # s: a soft strike, no click.
RELEASE = 0.45  # s: the last part fades smoothly to exact silence.


def sample(t: float) -> float:
    value = 0.0
    for ratio, amplitude, decay, beat in PARTIALS:
        f = FUNDAMENTAL * ratio
        # Two sines a few tenths of a hertz apart beat slowly, as a real bowl does.
        tone = 0.5 * (math.sin(2 * math.pi * (f - beat / 2) * t) + math.sin(2 * math.pi * (f + beat / 2) * t))
        value += amplitude * math.exp(-t / decay) * tone
    return value


def envelope(t: float) -> float:
    rise = 1.0 if t >= ATTACK else 0.5 - 0.5 * math.cos(math.pi * t / ATTACK)
    left = SECONDS - t
    fall = 1.0 if left >= RELEASE else 0.5 - 0.5 * math.cos(math.pi * max(left, 0.0) / RELEASE)
    return rise * fall


def main() -> None:
    count = round(RATE * SECONDS)
    raw = [sample(i / RATE) * envelope(i / RATE) for i in range(count)]
    scale = PEAK / max(abs(v) for v in raw)
    frames = b"".join(struct.pack("<h", round(v * scale * 32767)) for v in raw)
    out = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "res", "raw", "gong.wav")
    with wave.open(out, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(frames)
    print(f"wrote {os.path.normpath(out)}: {count} samples, {SECONDS} s")


if __name__ == "__main__":
    main()
