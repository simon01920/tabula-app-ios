# Gate: six student features for iOS and Android

**Status:** READY FOR REVIEW (2026-12-29). Contract: `docs/specs/STUDENT_TOOLS.md`. iOS: branch `feature/student-tools` (pushed, for CI).
Android: branch `feature/student-tools-android` (local, contains the iOS side). `main` and `android-port` are untouched.
Screens: `docs/screenshots/student-tools/`.

## Done
| Feature | iOS | Android |
|---|---|---|
| 1 Holidays by country and region | Terms & Holidays › Find Holidays | same |
| 2 Quiet during lessons | reminders wait; Focus filter; steps for a Focus | reminders wait; Do Not Disturb switched by the app |
| 3 Revision plan | exam page; sessions are tasks | same |
| 4 Calendar import (.ics file or link) | every import entry | same |
| 5 Grades with averages | first row of the Exams tab | same |
| 6 Add Homework | Control Centre control, Lock Screen widget | Quick Settings tile |

Saved data (approved 2026-12-28): `grades`, task `examID` + `durationMinutes`, settings `quietDuringLessons`; all optional, schema version 1.

| Work | Agent · tier |
|---|---|
| Core, mutations, review fixes, Kotlin port of them | CORE-1 · Opus 5.6 medium |
| Holiday lookup, calendar import, Kotlin port | CORE-2 · Opus 5.6 medium |
| iOS screens: holidays, import, quiet, controls | IOS-A · Opus 5.6 medium |
| iOS screens: grades, revision | IOS-B · Sonnet 5.6 high |
| Android: silence, tile, holidays, import | ANDROID-A · Opus 5.6 medium |
| Android: grades, revision | ANDROID-B · Sonnet 5.6 high |
| 118 texts in 12 languages | L10N · Sonnet 5.6 high |
| Two independent reviews | QA · Opus 5.6 medium |

## Evidence
- Swift: core 758, UI 809 tests, 0 failed; `validate.sh` passes. iOS CI: see "CI" below.
- Android: core 776 (2 skipped, they need large pictures), logic 678, app 5, wear 9, 0 failed; phone and watch build in debug and release.
- Swift and Kotlin give the same results: 16,000 random calendars, grade averages, study plans and quiet reminder plans.
- Reviews: no blocker. Round 1: 5 major, 6 minor; round 2: 0 major, 6 minor. Fixed except the points under "Known limits".
- Do Not Disturb proven with real alarms on Android 12 and 16 emulators.

## Known limits
- An iOS app cannot silence the iPhone. The Focus filter and the Control Centre button exist only in Xcode/TestFlight builds, not in the xtool build.
- Android: a force stop or "Clear storage" during a lesson leaves Do Not Disturb on until the app is opened or the user ends it.
- School holidays exist only for some countries (SK, CZ, DE, AT, CH, FR, partly PL); elsewhere they are added by hand.
- Calendar import is a one-time copy; no teachers; monthly repeats: first date only; a title that changes per event becomes its own subject.
- Replacing a timetable deletes its grades (the app says so and makes a backup). Opening "Find Holidays" already loads the region list.
- Home Screen widgets show a revision session by its topic only.

## Not checked
- Nothing was tried on a real phone or watch: `docs/checklists/STUDENT_TOOLS_DEVICE.md`, `android/docs/DEVICE_CHECKLIST.md`.
- The Focus filter, Control Centre button and Lock Screen widget were never tapped. No real university calendar was tried.
- TalkBack and VoiceOver by ear; Samsung and Xiaomi battery limits; native reading of the translations.

## Decisions needed
| # | Decision | Recommendation |
|---|---|---|
| ST-1 | Merge into `main` and `android-port` | After a short try on a real phone |
| ST-2 | Slovak wording: "Učenie", "blok", "Ticho počas hodín", "Toto obdobie" | Owner reads them first |
| ST-3 | Keep grades when a timetable is replaced (match by subject name) | Yes, as a later step |

## CI
iOS CI on c1b951d: https://github.com/simon01920/tabula-app-ios/actions/runs/52553978566
