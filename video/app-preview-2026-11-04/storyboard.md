# Storyboard (v5) — Tabula App Preview, EN, iPhone, 29.0 s

Canvas 886×1920, 30 fps CFR, 870 frames (end-exclusive). Real screen inside **Apple's official iPhone 18 Pro Max bezel (Glacier)**, as is (base scale 0.52 = 764×1560 at x 61, y 304); captions in the paper band above, never on the device. Camera: establishing full device from frame 0; top-anchored push-ins to 0.585 at 3.5–4.5 (out at 6.3–7.1) and 9.5–10.4 (out at 11.3–11.9). Footage: Phase 10 build, run 42344413950, with real UI motion kept (taps, sheets, pushes, scroll). "Sequences shortened." at 26.3–29.0 under the device. Seams snap to beats of the lo-fi bed (take D, 92 BPM; `audio/beats-D.json`). Transitions: 0.3 s dissolves only.

| # | Time (s) / frames | Picture (clip, see capture-manifest.md) | Caption (Inter 700, ink `#2541B2`; highlighter `#FFE04A`) | Notes |
|---|---|---|---|---|
| 1 | 0.000–3.000 / 0–90 | c1a Today (NOW Mathematics · Next Biology) → dissolve at 1.6 → c1b week grid | **Your school day, / in order.** ("in order." highlighted) | Hook: product + benefit in the first second. Dissolve hides CI tap lag |
| 2 | 3.000–7.800 / 90–234 | c2b Reading Timetable (own photo; "Everything happens on this iPhone.") → real transition to the Check Timetable review (4.4) → c2c real Approve press (6.4), Add sheet rising → c2d sheet dismisses → imported week (7.32) (`previewBlank` start) | **Import your timetable / from a photo.** ("from a photo." highlighted) | No "AI" anywhere (Phase 10 shows the AI line only when it really ran; not shown here). Picker and Import screen not shown (stock photos, DEBUG row). Push-in on the review |
| 3 | 7.800–11.767 / 234–353 | c3a grid → real tap → lesson sheet rises → c3b real tap → task sheet rises → c3c real tick of "Questions 1–10" (1/2) | **Keep homework / with each lesson.** | beat seam 7.785 |
| 4 | 11.767–15.667 / 353–470 | c4a Today → real Exams-tab tap → list (Biology quiz, in 3 days) → c4b real tap → detail push | **Stay ahead of / tasks and exams.** | beat seam 11.765 |
| 5 | 15.667–20.267 / 470–608 | c5a Edit Exam: real scroll down to Reminders ("Remind me", 1 day before, 18:00) → dissolve 17.867 → c5b Settings → real tap → Reminders push | **Reminders. / Notifications. / Alarms.** (56 px list) | In-app controls only; no delivery shown or implied; Time Sensitive not claimed |
| 6a | 20.267–22.833 / 608–685 | c6a Day view (10:20 now line) → dissolve 21.6 → c6b Tiles view | **Week, day or tiles.** | beat seam 20.255 |
| 6b | 22.833–26.100 / 685–783 | c6c Week grid (static) | **Also in Tabula: / widgets, Live Activities / and Apple Watch.** (plain text, no chips, no highlight) | Owner decision: mentioned in text, no footage (outside the app). Evidence: compiled + rendered (+ widget with App Group data on the sim) |
| 7 | 26.100–29.000 / 783–870 | c7 Today (static) | App icon + **Tabula** / **Ready for your next lesson.** | Held 2.9 s; music resolves; 0.8 s fade-out |

Audio: ElevenLabs Music v2.5 take D (lo-fi bedroom pop, instrumental), one bed, no SFX, no voice. Mix target about −16 LUFS integrated, ≤ −1 dBTP (conform step).

Rejected along the way: batch 1 music (owner: generic); a 3-line s5 at 62 px (crowded → 56 px list); the raw S1 tap (exposed about 3 s of simulator lag → dissolve); after QA, the PhotosPicker shot (simulator stock photos), the chip-style pills over tiles (looked like app controls / a widget), the static 1.7 s reading hold (recut to show the steps advancing).
