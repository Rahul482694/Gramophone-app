#!/usr/bin/env python3
"""What the bass swap did to the low end of a mix.

Two captures of the same pair of tracks, one with the swap off and one with it on, both mono 16-bit
WAVs from the app's own capture tap. The ending song is a 60 Hz bass tone and the song coming in is a
900 Hz top tone with nothing below 150 Hz in it, which is what makes the swap visible: whatever is in
the low band during the fade is the ending song, and the swap is what takes it out.

The fade is found from the audio rather than from a clock: the 900 Hz tone first appears when the
incoming song starts, which is the start of the fade. The low band is measured a couple of seconds
into the fade, where the swap has had time to open up, and compared between the two captures. The
demo sets a six second crossfade, so the window stays inside it.

Two bass tones cannot show this: the incoming song's own lows fill the band the swap empties, so both
captures read the same. That was the first version of this check and it proved nothing.
"""
import sys
import wave

import numpy as np

LOW_HZ = 150.0
TOP_HZ = 900.0
# The click that marks every beat of the demo tones is a step in the envelope, and a step carries a
# little energy at every frequency, 900 Hz included. The tone is only counted once it is there for
# half a second, which a click never is.
WINDOW_SECONDS = 0.5
SUSTAINED_WINDOWS = 3
# The demo sets a six second fade and the swap's cutoff opens as the fade goes on, so the window is
# the last third of it: early in the fade the filter is still below the tone and there is nothing to
# see, and at the very end the ending song is silent whatever the swap did.
MIN_DROP_DB = 3.0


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


def fade_window(samples, rate):
    """Where the fade is, from the incoming song's own level: seconds (start, end).

    The incoming tone is silent until the fade begins, rises through it and then holds. Its rise
    marks the start of the fade and the point where it stops rising marks the end, so the window
    does not depend on a clock or on the fade's length.
    """
    step = max(1, int(rate * WINDOW_SECONDS))
    count = samples.size // step
    if count < 4:
        return None
    frames = samples[: count * step].reshape(count, step)
    index = np.arange(step)
    phase = 2.0 * np.pi * TOP_HZ / rate * index
    level = np.hypot(frames @ np.cos(phase), frames @ np.sin(phase)) / step
    peak = level.max()
    if peak <= 0:
        return None

    def first_sustained(threshold, windows):
        run = 0
        for position, value in enumerate(level):
            run = run + 1 if value > threshold * peak else 0
            if run >= windows:
                return (position - windows + 1) * step / rate
        return None

    start = first_sustained(0.05, 2)
    end = first_sustained(0.85, 4)
    if start is None or end is None or end <= start:
        return None
    return start, end


def low_band_share(samples, rate, start, span):
    """How much of the energy in that stretch sits below LOW_HZ, in dB."""
    first = int(start * rate)
    last = min(samples.size, int((start + span) * rate))
    if last - first < rate // 2:
        raise SystemExit(
            f"the fade window is not in the capture ({samples.size / rate:.1f}s recorded, "
            f"the window starts at {start:.1f}s)"
        )
    segment = samples[first:last]
    spectrum = np.abs(np.fft.rfft(segment * np.hanning(segment.size))) ** 2
    frequencies = np.fft.rfftfreq(segment.size, d=1.0 / rate)
    total = spectrum.sum()
    if total <= 0:
        raise SystemExit("the fade window is silent")
    low = spectrum[(frequencies > 20.0) & (frequencies < LOW_HZ)].sum()
    return 10.0 * np.log10(low / total + 1e-12)


def measure(path):
    samples, rate = load(path)
    window = fade_window(samples, rate)
    if window is None:
        raise SystemExit(f"{path}: the incoming song never appeared, so there was no fade to measure")
    start, end = window
    # The last part of the fade: the swap's cutoff opens as the fade goes on, so early on it is
    # still under the tone and there is nothing to see, and right at the end the ending song is
    # silent whatever the swap did.
    measure_from = start + (end - start) * 0.6
    share = low_band_share(samples, rate, measure_from, end - measure_from)
    print(
        f"{path}: fade {start:.1f}-{end:.1f}s, low band {share:6.1f} dB of the mix "
        f"over its last {100 * (1 - 0.6):.0f}%"
    )
    return share


def main(off_path, on_path):
    off_share = measure(off_path)
    on_share = measure(on_path)
    change = off_share - on_share
    print(f"the low band is {change:5.1f} dB lower with the swap on")
    if change < MIN_DROP_DB:
        print("FAIL: the swap did not take the low end out of the mix")
        return 1
    print("PASS: the swap took the low end out of the mix")
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: bass-swap-analysis.py OFF.wav ON.wav")
    sys.exit(main(sys.argv[1], sys.argv[2]))
