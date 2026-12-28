#!/usr/bin/env bash
# Compares the dates, times and numbers the ICU of the Tabula_Ref emulator prints with real Swift output (android/golden/formats.json).
# Usage: bash android/tools/format-check.sh      (start the emulator with shot.sh, build :app:assembleDebug first)
set -euo pipefail
export MSYS_NO_PATHCONV=1
here="$(cd "$(dirname "$0")/.." && pwd)"
adb="$(cygpath -u "$LOCALAPPDATA")/Android/Sdk/platform-tools/adb.exe"
# The lock of shot.sh: agents in different worktrees must not mix their apps.
lock="${TMPDIR:-/tmp}/tabula-emulator"
until mkdir "$lock" 2>/dev/null; do p=$(cat "$lock/pid" 2>/dev/null || true); if [ -n "$p" ] && ! kill -0 "$p" 2>/dev/null; then rm -rf "$lock"; fi; sleep 2; done
echo $$ > "$lock/pid"; trap 'rm -rf "$lock"' EXIT
dev=""
for s in $("$adb" devices | awk '/^emulator-.*device\r?$/{print $1}'); do
  if "$adb" -s "$s" emu avd name 2>/dev/null | grep -q Tabula_Ref; then dev="$s"; fi
done
[ -n "$dev" ] || { echo "Tabula_Ref is not running"; exit 1; }
a() { "$adb" -s "$dev" "$@"; }
pkg=sk.simondev.tabula; tmp=/data/local/tmp/formats.json
a install -r -g "$(cygpath -w "${APK:-$here/app/build/outputs/apk/debug/app-debug.apk}")" > /dev/null
a shell am force-stop $pkg
a push "$(cygpath -w "$here/golden/formats.json")" $tmp > /dev/null
a shell chmod 666 $tmp
a shell run-as $pkg rm -f files/formats.txt; a shell run-as $pkg cp $tmp files/formats.json
a shell am start -W -n $pkg/.MainActivity --es TabulaScreen debug.format-check --es TabulaSeed secondary > /dev/null
for _ in $(seq 60); do
  if a shell run-as $pkg ls files/formats.txt > /dev/null 2>&1; then break; fi
  if [ -z "$(a shell pidof $pkg | tr -d '\r')" ]; then echo CRASHED; a logcat -d -b crash | tail -30; exit 1; fi
  sleep 1
done
echo "Android $(a shell getprop ro.build.version.release | tr -d '\r')"
a exec-out run-as $pkg cat files/formats.txt; echo
a shell run-as $pkg rm -f files/formats.txt files/formats.json; a shell rm -f $tmp
