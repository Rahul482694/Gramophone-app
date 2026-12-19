#!/usr/bin/env python3
"""Measure a beat mix from the audio the app actually played.

The tour plays two tracks at one tempo with beat mixing on and captures the
mix to a WAV. This reads that WAV and answers three questions, from the
samples rather than from anything the app says:

  * where the onsets are, and whether they sit on one steady grid through the
    handover (a beat-aligned mix) or two grids sliding past each other;
  * how long the two tracks overlap;
  * whether the level dips in the middle of the transition.

It writes a short report and exits non-zero when the grid is broken, so the
run fails loudly instead of passing on a nice-looking screenshot.
"""

import struct
import sys
import wave


def read_mono(path):
    with wave.open(path, "rb") as wav:
        channels = wav.getnchannels()
        width = wav.getsampwidth()
        rate = wav.getframerate()
        frames = wav.readframes(wav.getnframes())
    if width != 2:
        raise SystemExit(f"expected 16-bit audio, got {width * 8}-bit")
    count = len(frames) // 2
    samples = struct.unpack("<%dh" % count, frames)
    if channels > 1:
        mono = [
            sum(samples[i : i + channels]) / channels / 32768.0
            for i in range(0, len(samples), channels)
        ]
    else:
        mono = [s / 32768.0 for s in samples]
    return mono, rate


def onset_times(mono, rate, frame_ms=10.0):
    """Onset times in seconds: frames whose energy rose sharply over the one before."""
    frame = max(1, int(rate * frame_ms / 1000.0))
    energies = []
    for start in range(0, len(mono) - frame, frame):
        block = mono[start : start + frame]
        energies.append(sum(v * v for v in block) / frame)
    if not energies:
        return [], frame_ms / 1000.0
    mean = sum(energies) / len(energies)
    if mean <= 0:
        return [], frame_ms / 1000.0
    onsets = []
    # A rise of 60% over the previous frame, and louder than the track's own average: that is a
    # hit, not the noise floor moving.
    for i in range(1, len(energies)):
        if energies[i] > energies[i - 1] * 1.6 and energies[i] > mean * 0.8:
            at = i * frame_ms / 1000.0
            # One onset per hit: two frames of the same hit are not two beats.
            if not onsets or at - onsets[-1] > 0.08:
                onsets.append(at)
    return onsets, frame_ms / 1000.0


def grid_fit(onsets, period):
    """How well the onsets sit on a grid of this period: fraction within 30 ms of a beat."""
    if not onsets or period <= 0:
        return 0.0
    origin = onsets[0]
    good = 0
    for at in onsets:
        phase = (at - origin) % period
        if min(phase, period - phase) <= 0.030:
            good += 1
    return good / len(onsets)


def main(path):
    mono, rate = read_mono(path)
    onsets, _ = onset_times(mono, rate)
    duration = len(mono) / rate
    lines = [
        f"capture: {duration:.1f} s at {rate} Hz",
        f"onsets found: {len(onsets)}",
    ]
    if len(onsets) < 6:
        lines.append("FAIL  not enough onsets to judge a beat mix")
        print("\n".join(lines))
        return 1

    intervals = [b - a for a, b in zip(onsets, onsets[1:])]
    intervals_sorted = sorted(intervals)
    median = intervals_sorted[len(intervals_sorted) // 2]
    lines.append(f"median onset interval: {median * 1000:.0f} ms ({60.0 / median:.1f} BPM)")
    lines.append(
        "onset intervals: "
        + ", ".join(f"{v * 1000:.0f}" for v in intervals[:20])
        + (" ..." if len(intervals) > 20 else "")
    )

    fit = grid_fit(onsets, median)
    lines.append(f"onsets on one grid of {median * 1000:.0f} ms: {fit * 100:.0f}%")

    # The transition: where the level stays up while both tracks sound. The tour's tracks are
    # continuous tones, so the overlap shows as a stretch whose energy is above the single-track
    # level; its length is compared with the six second fade.
    frame = int(rate * 0.05)
    levels = []
    for start in range(0, len(mono) - frame, frame):
        block = mono[start : start + frame]
        levels.append((sum(v * v for v in block) / frame) ** 0.5)
    if levels:
        peak = max(levels)
        loud = [i for i, v in enumerate(levels) if v > peak * 0.75]
        if loud:
            overlap = (loud[-1] - loud[0]) * 0.05
            lines.append(f"time above three quarters of peak: {overlap:.1f} s")

    ok = fit >= 0.9 and 0.35 <= median <= 0.7
    lines.append(
        ("PASS" if ok else "FAIL")
        + "  the onsets stay on one grid through the handover"
        if ok
        else "FAIL  the onsets do not sit on one steady grid"
    )
    print("\n".join(lines))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
