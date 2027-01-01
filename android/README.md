# Tabula for Android and Wear OS

Native Kotlin / Jetpack Compose port of the iOS and Apple Watch app. Contract, deviations and how to add a screen: `docs/PORTING.md`.
Components (SwiftUI to Kotlin table): `design/README.md`. Phone checklist: `docs/DEVICE_CHECKLIST.md`.

| Task (Git Bash, repo root) | Command |
|---|---|
| Build the phone and watch apps | `bash android/gw :app:assembleDebug :wear:assembleDebug` |
| All tests | `bash android/gw :core:test :logic:test :app:testDebugUnitTest :wear:testDebugUnitTest` |
| Privacy check (runs with the app tests and every release build; release builds also run `registrarCheck`) | `bash android/gw :app:privacyCheck :wear:privacyCheck` |
| Release build (unsigned) | `bash android/gw :app:assembleRelease :wear:assembleRelease` |
| Screenshots on the reference emulator | `bash android/tools/shot.sh <out dir> today@secondary settings@secondary@sk` |
| Side by side with iOS | `py -3 android/tools/compare.py <ios.png> <android.png> <out.png>` |
| Fresh first launches | `bash android/tools/first-launch.sh <apk> emulator-5580` |
| Date formats, phone against iOS | `bash android/tools/format-check.sh` |
| Reference data from the Swift engine (WSL) | `android/tools/golden/run.sh` |
| The same for school connections only; a longer random run | `run.sh school`; `run.sh school 400 7 <file>`, then `TABULA_SCHOOL=<file> bash android/gw :logic:test --rerun --tests '*SchoolGolden*'` |
| Texts after a change of the iOS catalog or `l10n/overrides` | `py -3 android/tools/xcstrings_to_android.py` |

`gw` sets the right JDK and allows two builds at a time. Never run two builds in the same checkout at once.
Install on a phone with USB debugging: `adb install -r android/app/build/outputs/apk/debug/app-debug.apk`.
Still switched off: Google Drive sync (`docs/GOOGLE_DRIVE_SETUP.md`). Not deployed: the share service (`../docs/SHARING_DEPLOY.md`).
