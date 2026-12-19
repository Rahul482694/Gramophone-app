#!/usr/bin/env python3
"""Measure a beat mix from the audio the app actually played.

The tour plays two tracks at one tempo with beat mixing on and captures the
mix to a WAV. This reads that WAV and answers, from the samples rather than
from anything the app says:

  * where the handover is, found from the two tones rather than from a clock;
  * whether the beats before it and the beats after it sit on one steady grid,
    which is what a beat-aligned mix means: the incoming track's beats land on
    the ending track's beat line instead of drifting past it;
  * how far apart the two grids are, in milliseconds;
  * how long the two tracks overlap and whether the level dips.

It writes a short report and exits non-zero when the beats do not line up, so
the run fails loudly instead of passing on a nice-looking screenshot.

One limit, measured rather than assumed: the capture mixes the two players by
wall clock, so the overlap's balance cannot be read from it (the two players'
streams land a second or so apart on a loaded emulator). What it can read is
the beat grid, because both halves of the grid come from the same player's
stream, one sample after another: the ending track's tail and the incoming
track's head are contiguous, so their timing relative to each other is real.
"""

import math
import sys
import wave

import numpy as np

A_TONE = 220.0
B_TONE = 330.0
WINDOW = 0.05  # seconds per tone-level step
FRAME_MS = 10.0  # onset resolution
GRID_TOLERANCE = 0.030  # a beat counts as on the grid within 30 ms
MAX_SHIFT = 0.030  # how far apart the two grids may be and still count as aligned


def load(path):
    with wave.open(path, "rb") as wav:
        channels = wav.getnchannels()
        width = wav.getsampwidth()
        rate = wav.getframerate()
        frames = wav.readframes(wav.getnframes())
    if width != 2:
        raise SystemExit(f"{path}: expected 16-bit audio, got {width * 8}-bit")
    data = np.frombuffer(frames, dtype="<i2").astype(np.float32) / 32768.0
    if channels > 1:
        data = data.reshape(-1, channels).mean(axis=1)
    return data, rate


def tone_levels(data, rate, freq, window=WINDOW):
    """Magnitude of one frequency per window, which says which track is sounding."""
    step = max(1, int(rate * window))
    count = len(data) // step
    if count == 0:
        return np.zeros(0), step / rate
    frames = data[: count * step].reshape(count, step)
    index = np.arange(step)
    phase = 2.0 * math.pi * freq / rate * index
    real = frames @ np.cos(phase)
    imag = frames @ np.sin(phase)
    return np.hypot(real, imag) / step, step / rate


def handover_time(data, rate):
    """When the second tone takes over from the first, in seconds, or None."""
    a, seconds = tone_levels(data, rate, A_TONE)
    b, _ = tone_levels(data, rate, B_TONE)
    if len(a) == 0:
        return None
    # Both tones are present for a while; the handover is where the second one stays louder than
    # the first for a run of windows, not a single crossing caused by a click.
    louder = b > a
    run = max(3, int(0.25 / seconds))
    for i in range(len(louder) - run):
        if louder[i : i + run].all():
            return i * seconds
    return None


def onsets(data, rate):
    """Onset times in seconds: frames whose energy rose sharply over the one before."""
    step = max(1, int(rate * FRAME_MS / 1000.0))
    count = len(data) // step
    if count < 4:
        return []
    frames = data[: count * step].reshape(count, step)
    energy = (frames ** 2).mean(axis=1)
    mean = float(energy.mean())
    if mean <= 0:
        return []
    found = []
    # A rise of 60% over the previous frame, and louder than the track's own average: a hit, not
    # the noise floor moving.
    for i in range(1, len(energy)):
        if energy[i] > energy[i - 1] * 1.6 and energy[i] > mean * 0.8:
            at = i * FRAME_MS / 1000.0
            if not found or at - found[-1] > 0.08:
                found.append(at)
    return found


def grid(times):
    """The period of the best grid through these onsets, its phase, and how well they fit.

    The phase is the circular mean of where each onset sits inside its beat, which is exact: a
    search over candidate phases would land anywhere inside the tolerance and put a bias of up to
    the tolerance on every reading.
    """
    if len(times) < 3:
        return None
    intervals = sorted(b - a for a, b in zip(times, times[1:]))
    period = intervals[len(intervals) // 2]
    if period <= 0:
        return None
    angles = [2.0 * math.pi * (at / period) for at in times]
    mean_sin = sum(math.sin(a) for a in angles) / len(angles)
    mean_cos = sum(math.cos(a) for a in angles) / len(angles)
    if abs(mean_sin) < 1e-12 and abs(mean_cos) < 1e-12:
        return None
    phase = (math.atan2(mean_sin, mean_cos) / (2.0 * math.pi)) * period
    phase %= period
    fit = sum(
        1
        for at in times
        if min((at - phase) % period, period - ((at - phase) % period)) <= GRID_TOLERANCE
    ) / len(times)
    return period, phase, fit


def shift_between(period, phase_a, phase_b):
    """How far apart two grids of one period are, in seconds, in -period/2 .. period/2."""
    difference = (phase_b - phase_a) % period
    if difference > period / 2:
        difference -= period
    return difference


def main(path):
    data, rate = load(path)
    duration = len(data) / rate
    times = onsets(data, rate)
    lines = [
        f"capture: {duration:.1f} s at {rate} Hz",
        f"onsets found: {len(times)}",
    ]
    if len(times) < 12:
        lines.append("FAIL  not enough onsets to judge a beat mix")
        print("\n".join(lines))
        return 1

    change = handover_time(data, rate)
    if change is None:
        lines.append("FAIL  the second track never took over from the first")
        print("\n".join(lines))
        return 1
    lines.append(f"handover at: {change:.2f} s")

    # A short guard either side of the handover: the click that straddles it belongs to neither
    # grid cleanly, and the first seconds of a capture can carry the tail of whatever played before.
    before = [at for at in times if 3.0 <= at <= change - 0.3]
    after = [at for at in times if at >= change + 0.3]
    lines.append(f"onsets before the handover: {len(before)}, after it: {len(after)}")

    before_grid = grid(before)
    after_grid = grid(after)
    if before_grid is None or after_grid is None:
        lines.append("FAIL  one side of the handover has too few beats to judge")
        print("\n".join(lines))
        return 1

    period_before, phase_before, fit_before = before_grid
    period_after, phase_after, fit_after = after_grid
    lines.append(
        f"before: {period_before * 1000:.0f} ms grid ({60.0 / period_before:.1f} BPM), "
        f"{fit_before * 100:.0f}% of onsets on it"
    )
    lines.append(
        f"after:  {period_after * 1000:.0f} ms grid ({60.0 / period_after:.1f} BPM), "
        f"{fit_after * 100:.0f}% of onsets on it"
    )
    shift = shift_between((period_before + period_after) / 2.0, phase_before, phase_after)
    lines.append(f"the two grids are {shift * 1000:+.0f} ms apart")

    # Where the handover happened inside the beat, which is what the app logs as the ending song's
    # position past its beat: a sanity number for whoever reads this next to the log line.
    lines.append(
        "onsets either side (s): "
        + ", ".join(f"{v:.2f}" for v in before[-3:])
        + " | "
        + ", ".join(f"{v:.2f}" for v in after[:3])
    )

    step = max(1, int(rate * 0.05))
    count = len(data) // step
    levels = np.sqrt((data[: count * step].reshape(count, step) ** 2).mean(axis=1))
    if count:
        peak = float(levels.max())
        loud = np.nonzero(levels > peak * 0.75)[0]
        if len(loud):
            lines.append(f"time above three quarters of peak: {(loud[-1] - loud[0]) * 0.05:.1f} s")
        lines.append(f"peak level: {20.0 * math.log10(max(peak, 1e-9)):.1f} dBFS")

    aligned = (
        fit_before >= 0.9
        and fit_after >= 0.9
        and abs(shift) <= MAX_SHIFT
        and abs(period_before - period_after) / period_after <= 0.02
    )
    if aligned:
        lines.append(
            f"PASS  the incoming track's beats land on the ending track's grid "
            f"({shift * 1000:+.0f} ms apart)"
        )
    else:
        lines.append(
            "FAIL  the two tracks' beats do not line up through the handover "
            f"(grids {shift * 1000:+.0f} ms apart, fits {fit_before * 100:.0f}% and "
            f"{fit_after * 100:.0f}%)"
        )
    print("\n".join(lines))
    return 0 if aligned else 1


def check_log(path):
    """The alignment as the app itself measured it: both songs' positions read in one tick.

    This is the number the mix is judged by. The capture cannot place the two players against each
    other (they are mixed into one file by wall clock, which on a loaded emulator puts their streams
    up to a second apart, and the audio is tapped before the volume is applied, so the fade itself
    is invisible). The players' own positions are on one clock, and the difference between the two
    songs' beats at the same instant is exactly what a listener hears.
    """
    import re

    readings = []
    try:
        with open(path, encoding="utf-8", errors="replace") as log:
            for line in log:
                match = re.search(r"beat mix check: the two songs are (-?\d+) ms apart", line)
                if match:
                    readings.append((line.strip(), int(match.group(1))))
    except OSError as error:
        print(f"FAIL  the device log could not be read: {error}")
        return 1
    if not readings:
        print("FAIL  the app never reported where the two songs were on the beat")
        return 1
    for raw, _ in readings:
        print("  " + raw.split("Crossfade: ")[-1])
    worst = max(readings, key=lambda item: abs(item[1]))[1]
    ok = abs(worst) <= 30
    print(
        ("PASS" if ok else "FAIL")
        + f"  the two songs are {worst} ms apart on the beat (worst of {len(readings)} transitions)"
    )
    return 0 if ok else 1


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--check-log":
        sys.exit(check_log(sys.argv[2]))
    sys.exit(main(sys.argv[1]))
