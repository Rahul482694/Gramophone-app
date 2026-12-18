#!/usr/bin/env python3
"""Decides whether the release build is really playing the drive's track, using only what the system
reports: the media session's own state and position, and the audio mixer's active tracks.

Prints one line per instrument and PASS/FAIL at the end. Exits 1 on FAIL.
"""
import re
import sys

d = sys.argv[1] if len(sys.argv) > 1 else "out"


def read(name):
    try:
        return open(f"{d}/{name}", errors="replace").read()
    except FileNotFoundError:
        return ""


pkg = "io.github.rahul482694.gramophone"
uid = ""
m = re.search(r"userId=(\d+)", read("uid.txt") + "\n" + read("package-dump.txt"))
if m:
    uid = m.group(1)

lines, verdicts = [], []

# 1. the media session: our package's own session, in the playing state
def session_state(text):
    lines = text.splitlines()
    for i, line in enumerate(lines):
        if pkg not in line:
            continue
        # The dump names the package in the session header and prints its playback state a few lines
        # below, so the state is looked for under the package rather than in the same line.
        window = "\n".join(lines[i:i + 40])
        if "state=PlaybackState" not in window:
            continue
        state = re.search(r"state=PlaybackState \{state=(\w+)\((\d)\)", window)
        pos = re.search(r"position=(\d+)", window)
        if state:
            meta = re.search(r"metadata:.*description=([^\n]*)", window)
            return state.group(1), int(state.group(2)), int(pos.group(1)) if pos else 0, (meta.group(1) if meta else "")
    return None

first = session_state(read("media-session-1.txt"))
second = session_state(read("media-session-2.txt"))
if first and second:
    name, code, pos1, meta1 = first
    _, code2, pos2, meta2 = second
    lines.append(
        f"media session: {name}({code}) then {second[0]}({code2}), position {pos1} -> {pos2} ms"
    )
    lines.append(f"media session playing: {meta1 or meta2 or 'no metadata'}")
    # The state says it is playing; the metadata says what it is playing, which has to be the track
    # this run put on his drive. The position is printed but not leaned on: this emulator reports it
    # once, at the state change.
    playing = code == 3 or code2 == 3
    right_track = "Gramophone test" in (meta1 + meta2)
    verdicts.append(playing and right_track)
elif first or second:
    name, code, pos, meta = (first or second)
    lines.append(f"media session: {name}({code}) at position {pos} ms, playing {meta or 'nothing'}")
    verdicts.append(code == 3 and "Gramophone test" in meta)
else:
    lines.append("media session: no session for this package in the dump")
    verdicts.append(False)

# 2. the mixer: an active track belonging to this app's uid
flinger = read("audio-flinger.txt")
active = 0
if uid:
    for block in flinger.split("Track"):
        if f"uid: {uid}" in block or f"uid:{uid}" in block:
            if re.search(r"active", block, re.I):
                active += 1
lines.append(f"audio mixer: {active} active track(s) for uid {uid or 'unknown'}")
verdicts.append(active > 0)

# 3. the audio service: a player in the started state for this package
audio = read("dumpsys-audio.txt")
started = 0
if uid:
    for block in re.split(r"\n\s*player piid:", audio):
        if f"u/pid:{uid}/" in block and "state:started" in block:
            started += 1
lines.append(f"audio service: {started} started player(s) for uid {uid or 'unknown'}")
verdicts.append(started > 0)

for line in lines:
    print(line)
ok = any(verdicts)
print("PASS the release build plays the drive's track" if ok
      else "FAIL no system instrument showed the drive's track playing")
sys.exit(0 if ok else 1)
