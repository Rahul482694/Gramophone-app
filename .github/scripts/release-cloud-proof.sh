#!/usr/bin/env bash
# Plays a track from his Pixeldrain on the published release APK, driven from the shell because a
# release build has no test harness: every tap comes from a uiautomator dump, and the proof is what
# the system reports (the media session's state and position, the mixer's active track, the audio
# service's player), not anything the app records about itself.
set -euo pipefail
set -x
PKG=io.github.rahul482694.gramophone
mkdir -p out
: > out/cloud-proof.txt

say() { echo "$@" | tee -a out/cloud-proof.txt; }

adb root || true
sleep 3
adb wait-for-device
adb install -r out/published-release.apk
adb shell pm list packages | grep -i gramophone | tee out/packages.txt || true
adb shell pm grant "$PKG" android.permission.READ_MEDIA_AUDIO || true
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb shell dumpsys package "$PKG" > out/package-dump.txt || true
grep -E "versionName|versionCode" out/package-dump.txt | head -2
adb shell cmd package list packages -U | grep "$PKG" | grep -o "uid:[0-9]*" | head -1 | tee out/uid.txt || true
# The emulator's launcher goes unresponsive on this image and its "isn't responding" dialog sits on
# top of our screen, which is what made the dump "not ours" and every tap say the row was missing.
adb shell settings put global hide_error_dialogs 1 || true
adb shell settings put global window_animation_scale 0 || true
adb logcat -c

dump_ui() {
  for attempt in 1 2 3 4; do
    adb shell rm -f /sdcard/ui.xml > /dev/null 2>&1 || true
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 || true
    adb pull /sdcard/ui.xml out/ui.xml > /dev/null 2>&1 || true
    # A dump that did not happen leaves the previous file, or an empty one, and the app has to be in
    # it for a tap to mean anything.
    if [ -s out/ui.xml ] && grep -q "$PKG" out/ui.xml; then
      say "screen dump: $(wc -c < out/ui.xml) bytes, $(grep -o "text=\"" out/ui.xml | wc -l) texts"
      return 0
    fi
    # The launcher on this image throws its own "isn't responding" dialog over the app, and
    # hide_error_dialogs does not cover it. It is in the dump, so tap its own Wait button.
    if [ -s out/ui.xml ] && grep -q "isn't responding" out/ui.xml; then
      local wait_xy
      wait_xy=$(python3 .github/scripts/find-node.py out/ui.xml "Wait" 0 2>/dev/null) && \
        adb shell input tap $wait_xy && say "dismissed the launcher's dialog at $wait_xy"
    fi
    say "the screen dump was empty or not ours (attempt $attempt), retrying"
    sleep 3
  done
  return 1
}

tap_text() { # $1 text to find, $2 nth match
  dump_ui || { say "could not dump the screen looking for $1"; return 1; }
  local xy
  xy=$(python3 .github/scripts/find-node.py out/ui.xml "$1" "${2:-0}") || { say "no '$1' on the screen"; return 1; }
  say "tapping '$1' at $xy"
  adb shell input tap $xy
  sleep 2
}

adb shell am start -W -n "$PKG/.ui.fragments.settings.CloudDrivesSettingsActivity"
sleep 5
adb exec-out screencap -p > out/01-cloud-settings.png || true

# An account is added the way he adds one: Add account, the drive, then a name and the key in one
# dialog. The key field carries the "API key" hint, so tapping that lands in the field itself.
tap_text "Add account" || say "could not open the add account flow"
sleep 3
tap_text "Pixeldrain" || say "the drive list did not offer Pixeldrain"
sleep 3
tap_text "API key" || say "the key field is not in the dialog"
sleep 2
adb shell input text "$PIXELDRAIN_KEY"
sleep 2
adb exec-out screencap -p > out/02-key-entered.png || true
tap_text "OK" || tap_text "Save" || say "could not confirm the account dialog"
sleep 8
adb exec-out screencap -p > out/03-account.png || true

# The music is in the library now, so the proof goes to the Songs tab rather than a browser.
# The library is opened by name rather than through the launcher: the launcher restores the last
# screen, which here is the settings page the account was just added on.
adb shell am start -W -n "$PKG/.ui.MainActivity" > /dev/null 2>&1 || true
sleep 8
opened_tab=""
for attempt in 1 2 3 4 5 6; do
  if tap_text "Songs"; then opened_tab="yes"; break; fi
  sleep 4
done
[ -n "$opened_tab" ] || say "could not open the Songs tab"
sleep 4
adb exec-out screencap -p > out/03-files.png || true

# The run uploads a fresh track before this script starts, so it is in the list under its own name.
# The drive's rows sort into the list, so it may take a scroll or two to reach.
# The run's own track, by name. Older tracks with the same prefix are rate-limited by a free
# Pixeldrain account and would fail to play, which once made a working app look broken.
TRACK="${CLOUD_PROOF_NAME:-Gramophone test}"
say "looking for the run's own track: $TRACK"
found=""
for attempt in 1 2 3 4 5 6 7 8 9 10; do
  if tap_text "$TRACK"; then found="yes"; break; fi
  adb shell input swipe 540 1700 540 500 200
  sleep 2
done
[ -n "$found" ] || say "the fresh track is not on the Songs list"
# The clip is a minute long on purpose: the first read has to land while it is playing, not after.
sleep 4
adb shell dumpsys media_session > out/media-session-1.txt || true
adb exec-out screencap -p > out/04-playing.png || true
sleep 8
adb shell dumpsys media_session > out/media-session-2.txt || true
adb shell dumpsys audio > out/dumpsys-audio.txt || true
adb shell dumpsys media.audio_flinger > out/audio-flinger.txt || true
adb logcat -d > out/logcat-release.txt || true

say "----- what the app said -----"
grep -iE "CloudPlay|pixeldrain|403|InvalidResponseCode" out/logcat-release.txt | tail -20 | tee -a out/cloud-proof.txt || true

python3 .github/scripts/check-release-playback.py out | tee -a out/cloud-proof.txt
