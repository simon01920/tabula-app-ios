#!/usr/bin/env bash
# Writes android/golden with the real Swift engine. Run inside WSL: bash android/tools/golden/run.sh
#   run.sh verify <dir>   decode every <name>.share.txt in <dir> (made by Kotlin) and compare with android/golden
#   run.sh decode <file>  what the share link in <file> (made on Android) holds, as Swift reads it
#   run.sh cells <dir>    find the cells of every <name>.ppm in <dir>; writes <name>.cells.txt beside it
#   run.sh fuzz <n> <seed> <file>  a longer import-fuzz.json; test it with TABULA_FUZZ=<file> bash android/gw :core:test --rerun
#   run.sh formats        only formats.json (dates, times, numbers per locale)
#   run.sh ics            only ics.json, ics-fuzz.json and ics-exams-fuzz.json (calendar import)
#   run.sh ics <n> <seed> <file>  a longer ics-exams-fuzz.json; test it with TABULA_ICS=<file> bash android/gw :core:test --rerun
#   run.sh school         only school.json (school connections: snapshots, plans, databases)
#   run.sh school <n> <seed> <file>  n times the random scenarios; test it with TABULA_SCHOOL=<file> bash android/gw :logic:test --rerun
#   run.sh bakalari       only bakalari.json (Bakaláři: addresses, pages, snapshots, plans)
#   run.sh bakalari <n> <seed> <file>  n random classes; test it with TABULA_BAKALARI=<file> bash android/gw :core:test --rerun
#   run.sh optivum        only optivum.json (Optivum: addresses, encodings, lists, class pages, snapshots, plans)
#   run.sh optivum <n> <seed> <file>  n random class pages; test it with TABULA_OPTIVUM=<file> bash android/gw :core:test --rerun
#   run.sh rozklad        only rozklad.json (ПС-Розклад: addresses, requests, answers, links, snapshots, plans)
#   run.sh rozklad <n> <seed> <file>  n random groups and answers; test it with TABULA_ROZKLAD=<file> bash android/gw :core:test --rerun
set -euo pipefail
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
# shellcheck source=../../../scripts/lib/toolchain.sh
. "$REPO_ROOT/scripts/lib/toolchain.sh"
tabula_load_toolchain
tabula_require swift
SCRATCH="${TABULA_SCRATCH:-$HOME/.cache/tabula}/Golden"
swift build -j 4 --package-path "$REPO_ROOT/android/tools/golden" --scratch-path "$SCRATCH" --product Golden
"$SCRATCH/debug/Golden" "$REPO_ROOT" "$@"
