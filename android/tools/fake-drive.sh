#!/usr/bin/env bash
# The fake Google Drive of CloudSyncTests on port 8099, to see sync in a debug build without a Google account. Prints every request.
# Usage:  bash android/gw :logic:testClasses :app:assembleDebug -PdriveTestServer=http://127.0.0.1:8099
#         bash android/tools/fake-drive.sh        and, per emulator: adb -s <emulator> reverse tcp:8099 tcp:8099
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
java="${TABULA_JDK:-/c/Program Files/Android/Android Studio/jbr}/bin/java.exe"
path=""
for d in "$here"/{core,logic,l10n}/build/classes/kotlin/{main,test}; do [ -d "$d" ] && path+="$(cygpath -w "$d");"; done
for jar in kotlin-stdlib kotlinx-coroutines-core-jvm junit-jupiter-api opentest4j; do
  file="$(find ~/.gradle/caches/modules-2 -name "$jar-[0-9]*.jar" ! -name '*sources*' | sort -V | tail -1)"; [ -n "$file" ] && path+="$(cygpath -w "$file");"
done
exec "$java" -cp "$path" sk.simondev.tabula.logic.sync.CloudSyncTestsKt
