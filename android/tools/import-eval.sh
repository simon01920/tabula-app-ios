#!/usr/bin/env bash
# Runs the 21 pictures of the iOS import evaluation through the real ML Kit pipeline on the Tabula_Ref emulator (start it with shot.sh).
# Usage: bash android/tools/import-eval.sh <out dir>       then: TABULA_OCR=<out dir> bash android/gw :core:test --tests '*ImportImageEvalTests*'
set -euo pipefail
export MSYS_NO_PATHCONV=1
here="$(cd "$(dirname "$0")/.." && pwd)"
adb="$(cygpath -u "$LOCALAPPDATA")/Android/Sdk/platform-tools/adb.exe"
out="$1"; mkdir -p "$out"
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
a install -r -g "$(cygpath -w "${APK:-$here/app/build/outputs/apk/debug/app-debug.apk}")" > /dev/null
pkg=sk.simondev.tabula; dir=files/import-eval; tmp=/data/local/tmp/import-eval
app() { a shell run-as $pkg "$@"; }
a shell am force-stop $pkg
a shell "rm -rf $tmp; mkdir -p $tmp; chmod 777 $tmp"
for f in "${PICTURES:-$here/../Packages/TimetableCore/Tests/Fixtures/import-images}"/*.jpg; do a push "$(cygpath -w "$f")" "$tmp/" > /dev/null 2>&1; done
a shell "chmod 666 $tmp/*"
app rm -rf $dir; app mkdir -p $dir; app sh -c "'cp $tmp/*.jpg $dir/'"
a shell am start -W -n $pkg/.MainActivity --es TabulaScreen debug.import-eval --es TabulaSeed secondary > /dev/null
for _ in $(seq 150); do
  if app ls $dir/done.txt > /dev/null 2>&1; then break; fi
  if [ -z "$(a shell pidof $pkg | tr -d '\r')" ]; then echo CRASHED; a logcat -d -b crash | tail -30; exit 1; fi
  sleep 2
done
app rm -f $dir/*.jpg || true
a exec-out "run-as $pkg sh -c 'cd $dir && tar cf - *.json done.txt'" | tar xf - -C "$out"
cat "$out/done.txt"
app rm -rf $dir; a shell rm -rf $tmp
