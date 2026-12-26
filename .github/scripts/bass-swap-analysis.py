#!/usr/bin/env python3
"""What the bass swap did to the ending song's low end.

Two captures of the same pair of tracks, one with the swap off and one with it on, both mono 16-bit
WAVs from the app's own capture tap. The ending song is a 60 Hz tone and the song coming in is a
900 Hz tone, so the two songs can be told apart by frequency.

What is measured is the ending song's own tone: how loud 60 Hz is inside the fade against how loud it
was before the fade began. With the swap off it is unchanged, and with the swap on it falls away as
the filter opens. Measuring the share of energy below 150 Hz instead proves nothing - a quieter 60 Hz
tone is still 100% of the band it sits in - which is how the first two versions of this check managed
to pass and fail in the wrong places.

The window is placed from the audio: the incoming song's tone appears when the fade has run its
course, and the six seconds before that are the fade.
"""
import sys
import wave

import numpy as np

OUTGOING_HZ = 60.0
INCOMING_HZ = 900.0
WINDOW_SECONDS = 0.5
FADE_SECONDS = 6.0  # the crossfade the demo sets
BASELINE_SECONDS = 3.0  # how much of the song before the fade the comparison is against
TAIL_SECONDS = 2.0  # how much of the end of the fade is measured
MIN_DROP_DB = 6.0  # what the swap has to take out of the ending song's low end
MAX_UNCHANGED_DB = 2.0  # how much the same tone may move with the swap off


def load(path):
    with wave.open(path, "rb") as handle:
        channels = handle.getnchannels()
        width = handle.getsampwidth()
        rate = handle.getframerate()
        frames = handle.readframes(handle.getnframes())
    if width != 2:
        raise SystemExit(f"{path}: expected 16-bit samples, got {width * 8}-bit")
    samples = np.frombuffer(frames, dtype="<i2").astype(np.float64) / 32768.0
    if channels > 1:
        samples = samples.reshape(-1, channels).mean(axis=1)
    if samples.size == 0:
        raise SystemExit(f"{path}: no samples")
    return samples, rate


def tone_levels(samples, rate, frequency):
    """Magnitude of one frequency per window, and the window length in seconds."""
    step = max(1, int(rate * WINDOW_SECONDS))
    count = samples.size // step
    if count == 0:
        return np.zeros(0), WINDOW_SECONDS
    frames = samples[: count * step].reshape(count, step)
    index = np.arange(step)
    phase = 2.0 * np.pi * frequency / rate * index
    return np.hypot(frames @ np.cos(phase), frames @ np.sin(phase)) / step, step / rate


def fade_end(samples, rate):
    """When the incoming song arrives, in seconds: the end of the fade."""
    level, seconds = tone_levels(samples, rate, INCOMING_HZ)
    if level.size == 0 or level.max() <= 0:
        return None
    full = level > 0.9 * level.max()
    hold = 0
    for position, is_full in enumerate(full):
        hold = hold + 1 if is_full else 0
        if hold >= 5:  # two and a half seconds: a stray tone from the previous song cannot do this
            return (position - 4) * seconds
    return None


def level_over(samples, rate, start, span):
    """The outgoing tone's level over a stretch, as one number."""
    level, seconds = tone_levels(samples, rate, OUTGOING_HZ)
    first = max(0, int(start / seconds))
    last = min(level.size, int((start + span) / seconds))
    if last - first < 2:
        raise SystemExit("the stretch to measure is not in the capture")
    return float(np.median(level[first:last]))


def measure(path):
    samples, rate = load(path)
    end = fade_end(samples, rate)
    if end is None:
        raise SystemExit(f"{path}: the incoming song never arrived, so there was no fade")
    start = max(0.0, end - FADE_SECONDS)
    before = level_over(samples, rate, max(0.0, start - BASELINE_SECONDS), BASELINE_SECONDS)
    during = level_over(samples, rate, max(start, end - TAIL_SECONDS), TAIL_SECONDS)
    if before <= 0 or during <= 0:
        raise SystemExit(f"{path}: the ending song's tone was silent")
    change = 20.0 * np.log10(during / before)
    print(
        f"{path}: fade {start:.1f}-{end:.1f}s, the ending song's 60 Hz is {change:+6.1f} dB "
        f"at the end of it"
    )
    return change


def main(off_path, on_path):
    off_change = measure(off_path)
    on_change = measure(on_path)
    failed = False
    if off_change < -MAX_UNCHANGED_DB:
        print(
            f"FAIL: with the swap off the ending song's low end moved {off_change:+.1f} dB, "
            f"so the two captures are not the same mix"
        )
        failed = True
    if on_change > -MIN_DROP_DB:
        print(
            f"FAIL: the swap took only {abs(on_change):.1f} dB out of the ending song's low end, "
            f"needed {MIN_DROP_DB:.0f}"
        )
        failed = True
    if not failed:
        print(
            f"PASS: the swap took {abs(on_change):.1f} dB out of the ending song's low end "
            f"(it moved {off_change:+.1f} dB with the swap off)"
        )
    return 1 if failed else 0


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: bass-swap-analysis.py OFF.wav ON.wav")
    sys.exit(main(sys.argv[1], sys.argv[2]))
