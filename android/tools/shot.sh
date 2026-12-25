#!/usr/bin/env bash
# Screenshots on the shared Tabula_Ref emulator (iPhone geometry: 1320x2868 at 3x).
# Usage: bash android/tools/shot.sh <out dir> <id[@seed[@lang]]>...      ids/seeds as in scripts/ui-screens-full.txt
#   THEMES="light dark ax"   which variants (default "light")            APK=<path>  default: this checkout's debug APK
# Installs the APK and shoots under one lock, so agents in different worktrees do not mix their apps.
set -euo pipefail
export MSYS_NO_PATHCONV=1
here="$(cd "$(dirname "$0")/.." && pwd)"
sdk="$(cygpath -u "$LOCALAPPDATA")/Android/Sdk"; adb="$sdk/platform-tools/adb.exe"
out="$1"; shift; mkdir -p "$out"
apk="${APK:-$here/app/build/outputs/apk/debug/app-debug.apk}"
lock="${TMPDIR:-/tmp}/tabula-emulator"
until mkdir "$lock" 2>/dev/null; do p=$(cat "$lock/pid" 2>/dev/null || true); if [ -n "$p" ] && ! kill -0 "$p" 2>/dev/null; then rm -rf "$lock"; fi; sleep 2; done
echo $$ > "$lock/pid"; trap 'rm -rf "$lock"' EXIT
dev=""
for s in $("$adb" devices | awk '/^emulator-.*device\r?$/{print $1}'); do
  if "$adb" -s "$s" emu avd name 2>/dev/null | grep -q Tabula_Ref; then dev="$s"; fi
done
if [ -z "$dev" ]; then
  nohup "$sdk/emulator/emulator.exe" -avd Tabula_Ref -port 5580 -no-window -no-audio -no-boot-anim -gpu host > "${TMPDIR:-/tmp}/tabula-emulator.log" 2>&1 &
  dev=emulator-5580
  timeout 170 "$adb" -s "$dev" wait-for-device
  timeout 170 bash -c "until [ \"\$('$adb' -s $dev shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')\" = 1 ]; do sleep 2; done"
  for k in window_animation_scale transition_animation_scale animator_duration_scale; do "$adb" -s "$dev" shell settings put global $k 0; done
fi
a() { "$adb" -s "$dev" "$@"; }
a shell input keyevent KEYCODE_WAKEUP; a shell wm dismiss-keyguard; a shell svc power stayon true
a install -r -g "$(cygpath -w "$apk")" > /dev/null
a shell settings put global sysui_demo_allowed 1
demo() { a shell am broadcast -a com.android.systemui.demo -e command "$@" > /dev/null; }
demo enter; demo clock -e hhmm 0941; demo notifications -e visible false; demo battery -e level 100 -e plugged false
for theme in ${THEMES:-light}; do
  a shell cmd uimode night "$([ "$theme" = dark ] && echo yes || echo no)" > /dev/null
  a shell settings put system font_scale "$([ "$theme" = ax ] && echo 2.0 || echo 1.0)"
  for entry in "$@"; do
    IFS=@ read -r id seed lang <<< "$entry"
    a shell am force-stop sk.simondev.tabula
    a logcat -c
    a shell am start -W -n sk.simondev.tabula/.MainActivity --es TabulaScreen "$id" --es TabulaSeed "${seed:-secondary}" --es TabulaLanguage "${lang:-en}" > /dev/null
    sleep "${SETTLE:-1}"
    file="$out/${id}_${seed:-secondary}${lang:+_$lang}-$theme.png"
    # Settled = two equal pictures in a row that are not one flat colour (screen off, not drawn yet).
    last=""; settled=no
    for _ in $(seq "${TRIES:-12}"); do
      a exec-out screencap -p > "$file"; now=$(md5sum < "$file")
      if [ "$now" = "$last" ] && [ "$(stat -c %s "$file")" -gt 30000 ]; then settled=yes; break; fi
      last="$now"; sleep 1
    done
    [ "$settled" = yes ] || echo "NOT SETTLED: $entry ($theme)"
    if [ -z "$(a shell pidof sk.simondev.tabula | tr -d '\r')" ]; then echo "CRASHED: $entry ($theme)"; a logcat -d -b crash | tail -30; else echo "$file"; fi
  done
done
a shell cmd uimode night no > /dev/null; a shell settings put system font_scale 1.0
