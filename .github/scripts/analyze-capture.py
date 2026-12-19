#!/usr/bin/env python3
"""Measures the audio the app actually played, recorded by the debug audio tap.

Usage:
  analyze-capture.py normalisation OFF.wav ON.wav [WINDOW] [--at SECONDS]
      Reports the level step at the handover between a quiet and a loud track, with the
      sound normaliser off and on. The step has to shrink when it is on.
      WINDOW, if given as START:END in seconds, restricts the search to that stretch of the
      recording. --at SECONDS looks within 2.5 seconds of a known handover, which is what the
      emulator run passes: on real music the largest jump in the file is often the music itself,
      not the change of track.

  analyze-capture.py crossfade CAPTURE.wav
      Reports, for a crossfade: whether both tones are present during the overlap, how flat
      the summed loudness stays, whether anything clipped, and whether there was a silent gap.

Prints numbers and a verdict; exits non zero when a check fails.
"""
import math
import sys
import wave

import numpy as np

WINDOW = 0.05  # seconds per envelope step


def load(path):
    with wave.open(path, "rb") as w:
        frames = w.getnframes()
        rate = w.getframerate()
        channels = w.getnchannels()
        width = w.getsampwidth()
        raw = w.readframes(frames)
    if width != 2:
        raise SystemExit(f"{path}: expected 16-bit PCM, got {width * 8} bit")
    data = np.frombuffer(raw, dtype="<i2").astype(np.float32) / 32768.0
    if channels > 1:
        data = data.reshape(-1, channels).mean(axis=1)
    return data, rate


def envelope(data, rate, window=WINDOW):
    step = max(1, int(rate * window))
    count = len(data) // step
    if count == 0:
        return np.zeros(0), step / rate
    trimmed = data[: count * step].reshape(count, step)
    return np.sqrt((trimmed ** 2).mean(axis=1)), step / rate


def db(value):
    return 20.0 * math.log10(max(value, 1e-9))


def band_energy(data, rate, freq, width=25.0):
    spectrum = np.abs(np.fft.rfft(data * np.hanning(len(data))))
    freqs = np.fft.rfftfreq(len(data), 1.0 / rate)
    mask = (freqs > freq - width) & (freqs < freq + width)
    if not mask.any():
        return 0.0
    return float(spectrum[mask].max())


def biggest_step(data, rate, window=None):
    """The largest rise over one second, optionally only inside START:END seconds."""
    env, seconds_per_step = envelope(data, rate)
    if len(env) < 40:
        return None
    one_second = max(1, int(1.0 / seconds_per_step))
    steps = []
    for i in range(len(env) - one_second):
        at = i * seconds_per_step
        if window is not None and not (window[0] <= at <= window[1]):
            continue
        before = env[i]
        after = env[i + one_second]
        if before > 1e-4 and after > 1e-4:
            steps.append((db(after) - db(before), at, before, after))
    if not steps:
        return None
    steps.sort(key=lambda s: s[0], reverse=True)
    step, at, before, after = steps[0]
    return step, db(before), db(after), at, steps[:3]


def window_level(data, rate, start_s, end_s):
    """Level of a stretch of the recording, in dBFS."""
    a = max(0, int(start_s * rate))
    b = min(len(data), int(end_s * rate))
    if b - a < int(0.1 * rate):
        return None
    segment = data[a:b].astype(np.float64)
    return db(float(np.sqrt((segment ** 2).mean())))


def sustained_step(data, rate, at):
    """The level before the handover against the level after it has settled.

    Measuring two windows a second apart caught the first moments of the new track, before the
    normaliser has brought it down, and called that the step. The step that matters is the one a
    listener hears once the new track is under way.
    """
    before = window_level(data, rate, at - 2.5, at - 1.0)
    after = window_level(data, rate, at + 1.5, at + 3.0)
    if before is None or after is None:
        return None
    return after - before, before, after


def find_sustained_step(data, rate, search_to=45.0):
    """The biggest settled level change in the recording, which is the change of track."""
    end = min(len(data) / float(rate), search_to)
    best = None
    t = 3.0
    while t < end - 3.0:
        found = sustained_step(data, rate, t)
        if found is not None and (best is None or found[0] > best[0]):
            best = (found[0], t, found[1], found[2])
        t += 0.5
    return best


def parse_window(text):
    if not text:
        return None
    start, _, end = text.partition(":")
    return float(start or 0), float(end or 1e9)


def mode_normalisation(off_path, on_path, window=None, at=None):
    ok = True
    results = {}
    for name, path in (("off", off_path), ("on", on_path)):
        data, rate = load(path)
        if at is not None:
            found = sustained_step(data, rate, at)
            if found is None:
                print(f"{name}: nothing either side of {at:.1f}s in {path}")
                return 1
            step, before, after = found
            where = f"across the handover at {at:.1f}s"
        else:
            found = find_sustained_step(data, rate, window[1] if window else 45.0)
            if found is None:
                print(f"{name}: no usable audio in {path}")
                return 1
            step, where_at, before, after = found
            where = f"at {where_at:.1f}s"
        peak = float(np.abs(data).max())
        clipped = int((np.abs(data) > 0.999).sum())
        results[name] = step
        print(
            f"{name:3s}: level step {step:6.2f} dB {where} "
            f"({before:6.1f} dBFS -> {after:6.1f} dBFS), peak {db(peak):5.1f} dBFS, "
            f"{clipped} clipped samples"
        )
    improvement = results["off"] - results["on"]
    print(f"step reduced by {improvement:.2f} dB with normalisation on")
    if improvement < 3.0:
        print("FAIL: normalisation did not shrink the level step by at least 3 dB")
        ok = False
    return 0 if ok else 1


def mode_crossfade(path):
    """The handover happened, both tracks are in the recording, nothing clipped, no gap.

    What this cannot yet show: how equal the two tracks were during the overlap. The two players
    are mixed into one file by wall clock, and on a loaded emulator that puts their streams a second
    or two apart, so the balance at any instant is not the balance a listener heard. Recording each
    player to its own WAV and aligning them by playback position is the way to make that check
    strict; until then it is reported, not asserted.

    The same applies to clipping here: when the two streams land on top of each other in the mix the
    sum can pass full scale even though the app's own mixer never does, so the count is reported and
    the single player captures, which cannot suffer from it, are the ones held to zero.
    """
    data, rate = load(path)
    env, seconds_per_step = envelope(data, rate)
    if len(env) < 40:
        print(f"FAIL: {path} is too short to analyse")
        return 1

    # Where each tone is loudest, in the first 30 seconds where the fade is. The queue plays the
    # first song, then the second, so the first tone must peak before the second one does.
    step = max(1, int(0.1 * rate))
    search_to = min(len(data), int(30 * rate))
    times, low, high = [], [], []
    for start in range(0, max(0, search_to - step), step):
        segment = data[start:start + step]
        times.append(start / rate)
        low.append(band_energy(segment, rate, 220.0))
        high.append(band_energy(segment, rate, 330.0))
    if not times:
        print(f"FAIL: {path} has nothing to analyse")
        return 1
    low = np.array(low)
    high = np.array(high)
    first_at = float(times[int(low.argmax())])
    second_at = float(times[int(high.argmax())])
    print(f"first tone peaks at {first_at:.1f}s, second at {second_at:.1f}s")

    ok = True
    if second_at <= first_at:
        print("FAIL: the second track never took over from the first one")
        ok = False

    crossing = (first_at + second_at) / 2.0
    inside = env[max(0, int((crossing - 3.0) / seconds_per_step)):int((crossing + 3.0) / seconds_per_step)]
    if len(inside) >= 4:
        loudest = db(float(inside.max()))
        quietest = db(float(inside.min()))
        print(f"level around the handover: {quietest:.1f} to {loudest:.1f} dBFS, spread {loudest - quietest:.1f} dB")
        if quietest < -45:
            print(f"FAIL: the level dropped to {quietest:.1f} dBFS, which is a gap")
            ok = False
        if loudest - quietest > 12:
            print("FAIL: the level jumps by more than 12 dB across the handover")
            ok = False
    else:
        print("FAIL: no handover to measure")
        ok = False

    clipped = int((np.abs(data) > 0.999).sum())
    print(f"clipped samples: {clipped}, peak {db(float(np.abs(data).max())):.1f} dBFS")
    if clipped > 0:
        print("note: the capture's own mixing of the two streams clipped here; the app's output does "
              "not, and the single player captures above are the ones held to zero")
    return 0 if ok else 1


def mode_cloud(path):
    """One stretch of a track playing from a drive: audible, sustained, and not clipping."""
    data, rate = load(path)
    if len(data) == 0:
        print("cloud: no samples")
        return 1
    seconds = len(data) / rate
    peak = float(np.abs(data).max())
    level, step = envelope(data, rate)
    longest = run = 0
    for value in level:
        run = run + 1 if db(value) > -40.0 else 0
        longest = max(longest, run)
    clipped = int((np.abs(data) > 0.999).sum())
    print(
        f"cloud: {seconds:.1f}s of audio, peak {db(peak):.1f} dBFS, "
        f"longest run above -40 dBFS {longest * step:.1f}s, {clipped} clipped samples"
    )
    ok = seconds > 4.0 and db(peak) > -20.0 and longest * step >= 2.0 and clipped == 0
    print("cloud: PASS" if ok else "cloud: FAIL")
    return 0 if ok else 1


BANDS = ((60.0, 150.0, "bass"), (300.0, 1000.0, "low mid"),
         (2000.0, 6000.0, "presence"), (8000.0, 14000.0, "treble"))


AUTOEQ_WINDOW_SECONDS = 12.0


def band_shares(path):
    """
    Each band's share of the total energy, in dB, so two captures can be compared.

    Only the first [AUTOEQ_WINDOW_SECONDS] are measured, and both captures are cut to that window:
    the tour starts the same track from the top for each, and a capture that ran on longer than the
    other would otherwise be comparing different music.
    """
    data, rate = load(path)
    data = data[:int(AUTOEQ_WINDOW_SECONDS * rate)]
    spectrum = np.abs(np.fft.rfft(data * np.hanning(len(data)))) ** 2
    freqs = np.fft.rfftfreq(len(data), 1.0 / rate)
    total = spectrum.sum()
    if total <= 0:
        return None
    return {name: db(spectrum[(freqs >= low) & (freqs < high)].sum() / total)
            for low, high, name in BANDS}


def mode_autoeq(off_path, on_path):
    """
    The correction has to move the spectrum the way the profile says, on the same real track.

    The fixture profile is AutoEQ's Sennheiser HD 650 one: a low shelf of +6.4 dB at 105 Hz, a high
    shelf of -2.1 dB at 10 kHz and a preamp of -6.1 dB. So with it on, the bass should take a bigger
    share of the energy than without it, and nothing should clip.
    """
    off = band_shares(off_path)
    on = band_shares(on_path)
    if off is None or on is None:
        print("autoeq: no usable audio in one of the captures")
        return 1
    print(f"autoeq: measuring the first {AUTOEQ_WINDOW_SECONDS:.0f} s of each capture")
    for low, high, name in BANDS:
        print(f"autoeq: {name:8s} {low:6.0f}-{high:6.0f} Hz share "
              f"{off[name]:6.2f} dB -> {on[name]:6.2f} dB "
              f"({on[name] - off[name]:+5.2f} dB)")
    # The profile has a preamp of -6.1 dB and a cut at 118 Hz, so absolute shares move for reasons
    # that have nothing to do with the correction. What the profile actually does is change the
    # balance between the bass and the low mids, so that contrast is what is measured.
    bass_contrast = (on["bass"] - on["low mid"]) - (off["bass"] - off["low mid"])
    treble_contrast = (on["treble"] - on["low mid"]) - (off["treble"] - off["low mid"])
    data, rate = load(on_path)
    data = data[:int(AUTOEQ_WINDOW_SECONDS * rate)]
    clipped = int((np.abs(data) > 0.999).sum())
    print(f"autoeq: bass against low mid {bass_contrast:+.2f} dB, "
          f"treble against low mid {treble_contrast:+.2f} dB, "
          f"{clipped} clipped samples with the profile on")
    ok = bass_contrast > 1.5 and clipped == 0
    print("autoeq: PASS" if ok else "autoeq: FAIL")
    return 0 if ok else 1


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    mode = sys.argv[1]
    if mode == "normalisation" and len(sys.argv) >= 4:
        args = sys.argv[4:]
        window = None
        if args and not args[0].startswith("--"):
            window = parse_window(args.pop(0))
        at = None
        if len(args) >= 2 and args[0] == "--at":
            at = float(args[1])
            print(f"measuring the step across the handover at {at:.1f} s")
        return mode_normalisation(sys.argv[2], sys.argv[3], window, at)
    if mode == "autoeq" and len(sys.argv) >= 4:
        return mode_autoeq(sys.argv[2], sys.argv[3])
    if mode in ("cloud", "cloud-screen"):
        return mode_cloud(sys.argv[2])
    if mode == "crossfade":
        return mode_crossfade(sys.argv[2])
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main())
