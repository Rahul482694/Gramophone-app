#!/usr/bin/env python3
"""What the bass swap did to the low end of a mix.

Two captures of the same pair of bass-heavy tracks, one with the swap off and one with it on. Both
are mono 16-bit WAVs from the app's own capture tap. The fade is the last part of each file, so the
low band is measured over the last few seconds: with the swap on, the ending song's lows have been
taken out by then and the energy below 150 Hz has to fall.
"""
import sys
import wave

import numpy as np

LOW_HZ = 150.0
WINDOW_SECONDS = 4.0


def low_band_energy(path):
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
    tail = samples[-int(rate * WINDOW_SECONDS):]
    spectrum = np.fft.rfft(tail * np.hanning(tail.size))
    frequencies = np.fft.rfftfreq(tail.size, d=1.0 / rate)
    band = (frequencies > 20.0) & (frequencies < LOW_HZ)
    total = np.sum(np.abs(spectrum) ** 2)
    low = np.sum(np.abs(spectrum[band]) ** 2)
    if total <= 0:
        return 0.0, 0.0
    return 10.0 * np.log10(low / total + 1e-12), 10.0 * np.log10(total + 1e-12)


def main(off_path, on_path):
    off_low, off_all = low_band_energy(off_path)
    on_low, on_all = low_band_energy(on_path)
    print(f"swap off: low band {off_low:6.1f} dB of the mix ({off_all:6.1f} dBFS total)")
    print(f"swap on : low band {on_low:6.1f} dB of the mix ({on_all:6.1f} dBFS total)")
    change = off_low - on_low
    print(f"the low band is {change:5.1f} dB lower with the swap on")
    if change < 3.0:
        print("FAIL: the swap did not take the low end out of the mix")
        return 1
    print("PASS: the swap took the low end out of the mix")
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: bass-swap-analysis.py OFF.wav ON.wav")
    sys.exit(main(sys.argv[1], sys.argv[2]))
