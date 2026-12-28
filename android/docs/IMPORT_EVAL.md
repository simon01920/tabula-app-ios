# Photo import on Android: measured quality

The 21 pictures of the iOS evaluation (`docs/eval/IMPORT_EVAL.md`) through the real Android pipeline on the `Tabula_Ref` emulator, 2026-12-26:
ML Kit (bundled Latin model) on the page and four quarters, cells from the pixels, the shared parser. "Right" = day, start, end, subject, room and
teacher all match (case and diacritics ignored). "Flagged" = shown as "needs checking" in the review.

| Picture | Lessons | Right slot | Fully right | Fully right on iOS | Invented | Flagged |
|---|---|---|---|---|---|---|
| blind-en-word | 22 | 22 | **20** | 20 | 0 | 2 |
| blind-en-word-photo | 22 | 22 | **16** | 18 | 0 | 5 |
| blind-ro-university | 12 | 12 | **12** | 12 | 0 | 6 |
| blind-sk-dark-phone | 21 | 21 | **21** | 21 | 0 | 3 |
| cs-bakalari-photo | 34 | 34 | **33** | 33 | 0 | 15 |
| cs-bakalari-screenshot | 34 | 34 | **34** | 34 | 0 | 11 |
| de-columns-photo | 27 | 27 | **27** | 27 | 0 | 0 |
| de-columns-screenshot | 27 | 27 | **27** | 27 | 0 | 0 |
| de-handwritten-photo | 27 | 21 | **18** | 27 | 0 | 11 |
| en-agenda-phone | 9 | 9 | **9** | 9 | 0 | 0 |
| new-en-borderless | 21 | 21 | **21** | 21 | 0 | 2 |
| new-en-google-calendar | 9 | 9 | **8** | 8 | 0 | 0 |
| new-hu-cards | 25 | 25 | **25** | 25 | 0 | 3 |
| new-sk-asc-teachers | 22 | 22 | **22** | 20 | 0 | 0 |
| new-sk-asc-teachers-photo | 22 | 22 | **22** | 22 | 0 | 4 |
| pl-vulcan-screenshot | 27 | 27 | **21** | 26 | 0 | 3 |
| sk-asc-photo | 13 | 13 | **13** | 13 | 0 | 0 |
| sk-asc-screenshot | 13 | 13 | **13** | 13 | 0 | 0 |
| sk-uni-week | 10 | 10 | **8** | 10 | 0 | 6 |
| sk-uni-week-dark | 10 | 10 | **10** | 10 | 0 | 6 |
| sk-uni-week-no-times | 10 | 10 | **8** | 9 | 0 | 7 |
| **All 21** | 417 | 411 | **388** | 405 | 0 | 84 |

**388 of 417 (93 %) against 405 (97 %) with Apple's Vision.** Nothing is invented. Without the handwriting font: 370 of 390 against 378.
2 to 7 seconds per picture on the emulator, which is slower than a phone.

## What is wrong

- **Handwriting font** (`de-handwritten-photo`, 9 lessons): ML Kit reads "Wontag" for "Montag", so the whole Monday column is lost. Its six lessons are
  **missing without a warning**; the user only sees that Monday is empty. The model is made for print; real handwriting will be worse.
- **1 / I / l in room codes** (8 lessons): "S1" → "SI", "MU1" → "MUI". Not repaired: "BI", "HI" and Roman numerals are real texts.
- **Spaces** (6): "matematyka" → "matematy ka", "v C" → "vC" where both passes swallow the space.
- **Missed words** (3): "wf", "Nowak J.". Single letters: "Z" → "N", "Horváth" → "Horváh".
- Two subjects that iOS gets wrong too ("Statistics Lab", "Religious Education"), and one end time without printed times.

## What the ML Kit mapping does (`logic/imports/OCRReading.kt`)

The parser is the shared one, unchanged. The first run without any mapping gave 383.

| Rule | Why | Effect |
|---|---|---|
| A gap of 0.7 to 1 text heights is a separator, except before an initial | ML Kit leaves out the dot in "Seminár • J21" | 3 lessons (one still has a wrong end) |
| Of two readings with the same letters, the one with more spaces | "vC" in a quarter, "v C" on the page | 3 lessons |
| Confidence × 0.6 / 0.45 | ML Kit is less sure of good text than Vision (which says 1 for every line here) | flagged lessons 215 → 84 |

Of the 23 lessons with a wrong field, 14 are flagged (iOS: 3 of 12); 70 flagged lessons are right (iOS: 22).
Tried and dropped, because they helped nowhere: splitting lines at wide gaps (broke the Hungarian cards), spaces from the character boxes (too coarse).

**Limits.** The rules were chosen on these same pictures, so expect a new layout to do somewhat worse. The pictures are drawn by a script and the
photos are simulated. The document scanner, a real camera and a real phone are not tested. Cyrillic, Greek, Chinese and Japanese cannot be read
(the capture screen says so).

## Run it again

```
bash android/gw :app:assembleDebug
bash android/tools/import-eval.sh <dir>       # emulator running (shot.sh starts it)
TABULA_OCR=<dir> bash android/gw :core:test --rerun --tests '*ImportImageEvalTests*'     # PICTURE and WRONG lines in the test output
```
