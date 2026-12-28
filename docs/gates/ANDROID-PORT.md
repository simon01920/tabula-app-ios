# Gate: native Android and Wear OS port

**Status:** READY FOR REVIEW. Human request of 2026-12-25: the iOS app 1:1 as a native Kotlin app. Everything is in `android/` on the local
branch `android-port`; nothing was pushed. Overview: `android/README.md`. Differences from iOS: "Deviations" in `android/docs/PORTING.md`.

## Done
| Work | Agent · tier | Result |
|---|---|---|
| Core engine, sync logic, presentation logic 1, attachments, Google Drive sync | CORE-A · **Opus 5.6 medium** | Databases and backups byte-identical to Swift; Drive sync tested against a fake server |
| Reference data, schedule, share, import, export, presentation logic 2 | CORE-B · **Opus 5.6 medium** | Golden results equal; photo import measured in `android/docs/IMPORT_EVAL.md` |
| Design system, onboarding, editors, absences | DESIGN · **Opus 5.6 medium** | iOS-style components in Compose, no Material |
| App shell, Today, Timetable | APP-A · **Opus 5.6 medium** | Compared with iOS route by route |
| Reminders, alarms, widgets, live updates, shortcuts | PLATFORM · **Opus 5.6 medium** | Proven on Android 12, 16 and a newer emulator |
| Android wording (13 languages), Settings, Tasks, Exams | SCREENS-B · **Sonnet 5.6 high** | Compared with iOS; stored data checked by hand |
| Wear OS app, complication, tile, phone sender | WEAR · **Sonnet 5.6 high** | Every Apple Watch feature has a counterpart |
| Independent review | QA · **Opus 5.6 medium** | No blocker; 4 major and 5 minor findings, all fixed |

Eight agents of the allowed ten. No Haiku agent was used: the small jobs were done directly.

Also changed outside `android/` (on local `main`): the photo-import crash fix (a5d0536) and share links on `tabula.simondev.app` with the
share Worker limited to its own paths (1a58223).

## Evidence
- **Final run (2026-12-28, bcc45b7):** core 707 (failed 0, skipped 2), logic 648 (failed 0, skipped 0), app 3 (failed 0, skipped 0), wear 9 (failed 0, skipped 0); phone and watch build in debug and release. The two skipped tests need large picture files and passed separately. Of the 779 Swift presentation tests, 756 are covered and 23 do not apply (`android/docs/LOGIC_TESTS.md`).
- **Swift comparison:** databases, backups, CSV, ICS, XLSX, share payloads and reminder plans equal the output of the real Swift engine.
- **Stability:** 15 of 15 fresh first launches of the release build; about 9,000 random inputs on the main screens without a crash.
- **Double-tap bug from the review:** the old build made two timetables, the fixed build one, twice each with slowed animations.
- **Screens:** compared with the iOS screenshots at the same 1320 x 2868 pixels.

## Not done / limits
- **Nothing was run on a real phone or watch.** Checklist: `android/docs/DEVICE_CHECKLIST.md`. Phone-to-watch transfer was never seen working.
- One crash on a first launch was seen once without a log and never again (`android/tools/first-launch.sh` would record it).
- Google Drive sync is off until the OAuth client exists. The share service is not deployed.
- Photo import: 393 of 417 lessons fully right (iOS 405). No Cyrillic. Real handwriting will be worse.
- TalkBack was checked through the accessibility tree only. The new Android texts need native readers.
- Cloud CI does not build `android/` yet.

## Decisions needed
| # | Decision | Recommendation |
|---|---|---|
| AND-1 | Approve the port | After the rows A, B and D of the device checklist |
| AND-2 | Push the branch and `main` to the public GitHub repository | Yes, when you are happy with it; then add an Android CI job |
| AND-3 | Google Play: developer account, signing key, exact-alarm declaration | Needed for a release; the key must never be committed |
| AND-4 | Google Drive sync: create the OAuth client (`android/docs/GOOGLE_DRIVE_SETUP.md`) | After the first release; add "disconnect account" with it |
| AND-5 | Deploy the share service (`docs/SHARING_DEPLOY.md`) | Before advertising share links in either app |
