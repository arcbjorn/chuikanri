#!/usr/bin/env bash
# Restarts an emulator with a PIN set and checks that data and capture survive.
# Usage: scripts/restart_test.sh SERIAL, for example emulator-5554. Needs the debug, test and publisher APKs installed.
set -euo pipefail
source "$(dirname "$0")/env.sh"
PATH="$PATH:$ANDROID_HOME/platform-tools"
serial=${1:?serial of an emulator}
[[ $serial == emulator-* ]] || { echo "Emulators only. This sets a PIN and restarts the device."; exit 2; }
app=io.github.arcbjorn.chuikanri.debug; pin=2468
on() { adb -s "$serial" shell "$@"; }
half() { on am instrument -w -e phase "$1" -e class "io.github.arcbjorn.chuikanri.RestartTest#$1" "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee /dev/stderr | grep -q '^OK (1 test)'; }
wait_for() { local what=$1; shift; for _ in $(seq 60); do "$@" && return; sleep 1; done; echo "FAILED: $what"; exit 1; }
booted() { [[ $(on getprop sys.boot_completed 2>/dev/null) == 1 ]]; }
running() { on pidof "$app" > /dev/null; }
unlocked() { on dumpsys user | grep -q 'State: RUNNING_UNLOCKED'; }

half before
on locksettings set-pin "$pin"
trap 'on locksettings clear --old "$pin" > /dev/null' EXIT
adb -s "$serial" reboot
adb -s "$serial" wait-for-device
wait_for "the restart" booted
sleep 3
running && { echo "FAILED: the app runs before the first unlock"; exit 1; }
echo "ok: nothing runs before the first unlock"
on input keyevent WAKEUP; on wm dismiss-keyguard; sleep 1; on input text "$pin"; on input keyevent ENTER
wait_for "the unlock" unlocked
wait_for "Android starting the app again" running
echo "ok: Android started the app again"
post() {
    sleep 3
    on am broadcast --receiver-foreground --include-stopped-packages -a io.github.arcbjorn.chuikanri.publisher.POST \
        -n io.github.arcbjorn.chuikanri.publisher/.ScenarioReceiver --es scenario "$1" > /dev/null
    sleep 3
}
post ASSIGNED_TO_OTHER
# The way Android ends a process when it needs the memory: without a word to the app.
old=$(on pidof "$app")
# Android 13 does not let run-as send signals. Emulators have su.
on run-as "$app" kill -9 "$old" 2>/dev/null || on su 0 kill -9 "$old"
replaced() { local now; now=$(on pidof "$app") && [[ $now != "$old" ]]; }
wait_for "Android starting the app after it was killed" replaced
echo "ok: Android started the app after it was killed"
post DRILL
half after
echo "ok: data and capture survived the restart and the kill"
