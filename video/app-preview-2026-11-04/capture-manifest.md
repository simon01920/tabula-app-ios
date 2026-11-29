# Capture manifest — Tabula App Preview (EN, iPhone), v5

All footage is `xcrun simctl io <udid> recordVideo --codec=h264` of the real TabulaApp simulator binary, driven by real XCUITest taps (`PreviewCapture/Sources/PreviewCaptureTests.swift`, workflow `.github/workflows/app-preview-capture.yml`, both on `main`). There are no debug fixture routes standing in for flows and no HTML rebuilds of UI. Two views start at real routes (`timetable.day`, `timetable.tiles`).

## Build and environment (v5 re-capture, 2026-11-07)
| Field | Value |
|---|---|
| Source | **`main` @ `7f7b463`** = Phase 10 (WP1–WP7 + QA fixes) + the merged capture harness. Every clip in v5 comes from this commit |
| Run | **R6** https://github.com/simon01920/tabula-app-ios/actions/runs/42344413950 (workflow_dispatch on main, conclusion **success**: S1, S8a, S8b, S4, S5, S3, S2 all rc=0, clips decodable) |
| Runner | `Xcode 27.0 (Build version 27A266a)`, `iOS 27.2`, **iPhone 18 Pro Max** simulator (1320×2868), light mode, Large text, signing `adhoc` |
| Data | In-memory seeds only (never the owner's data): `preview` (Class 11B), `previewBlank` for the import; `-AppleLanguages (en) -AppleLocale en_GB`; Europe/London |
| Clock | **Controlled**: seed reference instant Tue 2026-11-10 10:20 GMT; status bar overridden to 10:20. A visual fixture only: it proves no timed delivery |
| Reminders | `-TabulaReminders fake` (default): in-memory clients; nothing reached the notification centre or AlarmKit |
| Raw files | `video/captures/run-42344413950/app-preview-6/video-out/<shot>/<shot>.mp4` (git-ignored; VFR h264 1320×2868, with `manifest.json`, `xcodebuild.log`, keyframes). Earlier runs R3–R5 (Phase 9 build) are kept for history and are no longer used |

## Processing
- Every read uses `ffmpeg -fflags +igndts` (raw `recordVideo` DTS lag PTS by about 93 s).
- `video/tools/prep_clips.py`: trim → CFR 30 → Lanczos 1320×2868 → **880×1912** (same aspect; headroom for the camera push-ins) → H.264 CRF 12. No speed change, no crop, no retouch.
- Composited inside **Apple's official iPhone 18 Pro Max bezel (Glacier)**, used as is; the screen opening is exactly 1320×2868 at (75, 66). Footage is masked to the bezel's own screen shape (`video/tools/make_bezel_assets.py`). Base scale 0.52; two top-anchored push-ins to 0.585 (import review, homework tick).

## Clip map (generated from `prep_clips.CLIPS` + each shot's `manifest.json`; in/out = source PTS seconds)
| Clip | Scene | Shot | Run @ SHA | Launch args | In → out | Shows / edit note |
|---|---|---|---|---|---|---|
| c1a_today | 1 | S1_today_to_week | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB` | 264 → 266 | Today (NOW Mathematics, Next Biology) -> real tap on the Timetable tab (highlight moves at 265.8) |
| c1b_week | 1 | S1_today_to_week | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB` | 267.05 → 268.85 | Week grid as it renders (267.05). The ~3.5 s CI-simulator tap-to-render lag (265.8 -> 267.05, about 1.2 s on the Phase 10 build) is cut with a dissolve |
| c2b_reading | 2 | S2_photo_import | 42344413950 @ `7f7b463` | `-TabulaSeed previewBlank -AppleLanguages (en) -AppleLocale en_GB` | 95.6 → 98.2 | Reading Timetable (own photo; footer 'Everything happens on this iPhone.') -> real transition into the Check Timetable review (97.0) -> review hold |
| c2c_approve | 2 | S2_photo_import | 42344413950 @ `7f7b463` | `-TabulaSeed previewBlank -AppleLanguages (en) -AppleLocale en_GB` | 101.3 → 102.9 | Same review screen -> real Approve tap (102.2) -> Add Timetable sheet starts to rise |
| c2d_week | 2 | S2_photo_import | 42344413950 @ `7f7b463` | `-TabulaSeed previewBlank -AppleLanguages (en) -AppleLocale en_GB` | 106 → 107.4 | Real 'Add as New Timetable' tap -> the imported week appears (106.4) |
| c3a_lesson | 3 | S3_lesson_homework | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB` | 83.7 → 85.7 | Week grid -> real tap on Wed P1 Mathematics -> lesson sheet rises (84.9-85.5) with its task |
| c3b_task | 3 | S3_lesson_homework | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB` | 89.4 → 90.7 | Real tap on 'Finish algebra exercises' -> task sheet (90.0-90.6) |
| c3c_tick | 3 | S3_lesson_homework | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB` | 96 → 97.3 | Real tick of 'Questions 1-10' (96.35) -> 1/2 |
| c4a_exams | 4 | S4_exam | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB` | 61.7 → 64 | Today -> real tap on the Exams tab -> Exams list (Biology quiz, in 3 days; tab tap 62.25) |
| c4b_detail | 4 | S4_exam | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB` | 69.1 → 71.2 | Real tap on Biology quiz -> exam detail push (69.4-70.0) |
| c5a_exam_reminder | 5 | S4_exam | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB` | 76.9 → 79.3 | Edit Exam (opened via the real Edit button; later cancelled): real scroll down to Reminders: Remind me on, 1 day before 18:00 |
| c5b_reminders | 5 | S5_reminders | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB` | 112.95 → 115.65 | Settings -> real tap on Reminders (113.05) -> push -> per-kind rows, quiet hours, loud alarms |
| c6a_day | 6a | S8a_day | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB -TabulaScreen timetable.day` | 84.3 → 86.3 | Day view (time blocks), 10:20 now line on Mathematics |
| c6b_tiles | 6a | S8b_tiles | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB -TabulaScreen timetable.tiles` | 43.3 → 45.3 | Tiles view, Mathematics NOW |
| c6c_week | 6b | S1_today_to_week | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB` | 269 → 272.6 | Week grid (static hold) under the text-only 'Also in Tabula' mention |
| c7_today | 7 | S1_today_to_week | 42344413950 @ `7f7b463` | `-TabulaSeed preview -AppleLanguages (en) -AppleLocale en_GB` | 261 → 264.2 | Today (static hold) for the close |

## Edits that hide real steps (dissolves only; none implies a function the app lacks; disclosed on screen as "Sequences shortened.")
- **S1:** about 1.2 s tab-switch render lag on the CI simulator (tap 265.8 → grid 267.05) sits inside the Today → week dissolve.
- **S2:** View Options → Import screen (has the DEBUG row "Use Sample Picture (Debug)") → PhotosPicker (simulator stock photos) are **not used**. The scene opens on Reading Timetable with the owner's own photo. Its footer now reads "Everything happens on this iPhone.", and the review shows **no Apple Intelligence line** (Phase 10 shows it only when Apple Intelligence really ran). Shown in real time: reading → review (97.0), Approve press (102.2), the Add sheet rising, the sheet dismissing, the week (106.4). Skipped: the review hold from 98.2 to 101.3 and the "Add as New Timetable" tap (105.6).
- **S3:** lesson tap, sheet, task tap, task sheet and tick all shown; the waits between them are skipped.
- **S4/S5:** the exam reminder is shown inside the real Edit Exam sheet (the Edit tap and the later Cancel are not shown); the editor scroll down to Reminders is real.
