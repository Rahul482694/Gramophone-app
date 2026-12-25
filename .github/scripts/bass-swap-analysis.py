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
WINDOW_SECONDS = 0.25
SUSTAINED_WINDOWS = 3
# The demo sets a six second fade and the swap's cutoff opens as the fade goes on, so the window is
# the last third of it: early in the fade the filter is still below the tone and there is nothing to
# see, and at the very end the ending song is silent whatever the swap did.
FADE_SECONDS = 6.0
FADE_FROM = 0.70
FADE_TO = 0.90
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


def top_onset(samples, rate):
    """When the incoming song's top tone starts, in seconds, or None if it never does."""
    step = max(1, int(rate * WINDOW_SECONDS))
    count = samples.size // step
    if count == 0:
        return None
    frames = samples[: count * step].reshape(count, step)
    index = np.arange(step)
    phase = 2.0 * np.pi * TOP_HZ / rate * index
    level = np.hypot(frames @ np.cos(phase), frames @ np.sin(phase)) / step
    if level.max() <= 0:
        return None
    loud = level > 0.2 * level.max()
    run = 0
    for index, is_loud in enumerate(loud):
        run = run + 1 if is_loud else 0
        if run >= SUSTAINED_WINDOWS:
            return float(index - SUSTAINED_WINDOWS + 1) * step / rate
    return None


def low_band_share(samples, rate, start, span):
    """How much of the energy in that stretch sits below LOW_HZ, in dB."""
    first = int(start * rate)
    last = min(samples.size, int((start + span) * rate))
    if last - first < rate // 2:
        raise SystemExit("the fade window is not in the capture")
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
    onset = top_onset(samples, rate)
    if onset is None:
        raise SystemExit(f"{path}: the incoming song never appeared, so there was no fade to measure")
    start = onset + FADE_SECONDS * FADE_FROM
    span = FADE_SECONDS * (FADE_TO - FADE_FROM)
    share = low_band_share(samples, rate, start, span)
    print(
        f"{path}: fade at {onset:.1f}s, low band {share:6.1f} dB of the mix "
        f"over {start - onset:.1f}-{start - onset + span:.1f}s of the fade"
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
