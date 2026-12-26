#!/usr/bin/env bash
# Fresh first launches in a row; prints launch times and saves the log of any crash or ANR.
# Usage: bash android/tools/first-launch.sh <apk> <serial> [runs] [out dir]
# On the shared emulator (emulator-5580) hold its lock first, as shot.sh does. Clears the app's data on that device.
set -uo pipefail
export MSYS_NO_PATHCONV=1
adb="$(cygpath -u "$LOCALAPPDATA")/Android/Sdk/platform-tools/adb.exe"; app=sk.simondev.tabula
apk="$1"; dev="$2"; runs="${3:-15}"; out="${4:-${TMPDIR:-/tmp}/tabula-first-launch}"; mkdir -p "$out"
case "$dev" in emulator-*) ;; *) echo "emulators only: this clears the app's data"; exit 2;; esac
a() { "$adb" -s "$dev" "$@"; }
a uninstall $app > /dev/null 2>&1; a install -g "$(cygpath -w "$apk")" > /dev/null || exit 1
bad=0
for i in $(seq "$runs"); do
  a shell pm clear $app > /dev/null; a logcat -b all -c 2>/dev/null
  time=$(a shell am start -W -n $app/.MainActivity | tr -d '\r' | sed -n 's/^TotalTime: //p')
  sleep 2
  log=$(a logcat -b crash,main,system -d 2>/dev/null)
  if grep -qE "FATAL EXCEPTION|ANR in $app|Fatal signal" <<< "$log" || [ -z "$(a shell pidof $app | tr -d '\r')" ]; then
    bad=$((bad + 1)); echo "$log" > "$out/bad-$i.log"; echo "run $i: ${time:-?} ms  FAILED -> $out/bad-$i.log"
  else echo "run $i: ${time:-?} ms"; fi
done
echo "$bad of $runs failed"; [ "$bad" = 0 ]
