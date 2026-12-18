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

# 1. the media session: a playing state, and a position that moved between two reads
def session_position(text):
    blocks = text.split("MediaSession")
    for block in blocks:
        if pkg in block and "state=PlaybackState" in block:
            state = re.search(r"state=PlaybackState \{state=(\d+)", block)
            pos = re.search(r"position=(\d+)", block)
            if state and pos:
                return int(state.group(1)), int(pos.group(1))
    return None

first, second = session_position(read("media-session-1.txt")), session_position(read("media-session-2.txt"))
if first and second:
    state, pos1 = first
    _, pos2 = second
    moved = (pos2 - pos1) / 1000.0
    lines.append(f"media session: state={state} (3 is playing), position {pos1} -> {pos2} ms, moved {moved:.1f}s")
    # A position that advanced is the claim. The state name is worth printing, but this emulator has
    # reported STOPPED at the end of a clip that plainly played, and PLAYING is not the only honest
    # shape of "it played".
    verdicts.append(moved >= 2.0)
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
