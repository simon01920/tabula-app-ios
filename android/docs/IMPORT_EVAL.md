# Photo import on Android: measured quality

The 21 pictures of the iOS evaluation (`docs/eval/IMPORT_EVAL.md`) through the real Android pipeline on the `Tabula_Ref` emulator, 2026-12-28:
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
| de-handwritten-photo | 27 | 27 | **23** | 27 | 0 | 17 |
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
| **All 21** | 417 | 417 | **393** | 405 | 0 | 90 |

**393 of 417 (94 %) against 405 (97 %) with Apple's Vision**, all in the right slot. Nothing is invented. Without the handwriting font: 370 of 390 against
378. 2 to 7 seconds per picture on an idle emulator (this run shared the machine with other work: up to 21), which is slower than a phone.

## What is wrong

- **Handwriting font** (`de-handwritten-photo`, 4 lessons): "Wathematik", "Biologjie". The weekdays "Wontag" and "Domerstag" were misread too; before the
  weekday repair the whole Monday column was lost without a warning. Real handwriting will be worse.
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
| A misread weekday is repaired (below) | "Wontag" loses a whole day | 5 lessons (6 more slots) |
| Confidence × 0.6 / 0.45 | ML Kit is less sure of good text than Vision (which says 1 for every line here) | flagged lessons 215 → 84 |

Of the 24 lessons with a wrong field, 15 are flagged (iOS: 3 of 12); 75 flagged lessons are right (iOS: 22).
Tried and dropped, because they helped nowhere: splitting lines at wide gaps (broke the Hungarian cards), spaces from the character boxes (too coarse).

## A day must not disappear silently (`logic/imports/WeekdayRepair.kt`)

- **Repair.** Three or more weekdays were read, exactly one text stands where a missing weekday belongs, and it is one letter (long names: two) away from
  that weekday in the same language and style. It is read as that weekday, and all lessons of the day "need checking".
- **Notice.** When texts that look like a day's lessons stand where no weekday was read, the review says that a day name could not be read.
- **Check.** On the 42 tables of these pictures (what Vision read and what ML Kit read) there is no false notice. With one weekday label removed at a time,
  201 of 206 cases give the notice. The other 5: Friday in a strongly tilted photo (2) and "St" removed beside "Št" (3), which are the same letters without
  the accent. The unit tests use drawn-up tables, not these pictures.

## Japanese and Chinese

Two more bundled models (`text-recognition-japanese`, `text-recognition-chinese` 16.0.1). The model of the app's language reads first. Another one takes over
when fewer than three weekdays were found, or when the weekdays belong to the other script (月 火 水: Japanese, 星期 / 周: Chinese). The debug APK grew from
126.2 to 128.7 MB. Pictures: `android/tools/import-images-cjk.py`, a Japanese and a Chinese school table, each as a screenshot and a simulated photo.
"auto" is the same screenshot with no language given, so the Latin model reads first.

| Picture | Lessons | Right slot | Subject and room right | Fully right | Invented | Flagged |
|---|---|---|---|---|---|---|
| ja-junior-high | 26 | 26 | 26 | 0 | 0 | 26 |
| ja-junior-high-photo | 26 | 26 | 24 | 0 | 0 | 26 |
| auto-kanji | 26 | 26 | 26 | 0 | 0 | 26 |
| zh-middle-school | 27 | 27 | 25 | **24** | 0 | 0 |
| zh-middle-school-photo | 27 | 27 | 25 | **25** | 0 | 3 |
| auto-hanzi | 27 | 27 | 25 | **24** | 0 | 0 |

The Japanese table prints teachers by bare surname ("佐藤"). The shared parser takes a name only with a title (先生, 老师), so the teacher stays empty and the
lesson is flagged; that rule is the same on iOS. Misread: 科 → 料, 体育 → 体有, 语文 → 语改, 音乐 → 音訴, 机房2 → 机机房2, 黄 → 黃. The screenshot mistakes are not flagged.
There is no Vision run of these pictures to compare with. A page in Japanese or Chinese with English weekdays, in an app in another language, is still read
with the Latin model.

**Limits.** The rules were chosen on these same pictures, so expect a new layout to do somewhat worse. The pictures are drawn by a script and the
photos are simulated. The document scanner, a real camera and a real phone are not tested. Cyrillic cannot be read
(the capture screen says so), nor can Greek and other scripts that no app language uses.

## Run it again

```
bash android/gw :app:assembleDebug
bash android/tools/import-eval.sh <dir>       # emulator running (shot.sh starts it)
TABULA_OCR=<dir> bash android/gw :core:test --rerun --tests '*ImportImageEvalTests*'     # PICTURE and WRONG lines in the test output

py -3 android/tools/import-images-cjk.py <pictures>
PICTURES=<pictures> bash android/tools/import-eval.sh <dir>
TABULA_OCR=<dir> TABULA_PICTURES=<pictures> bash android/gw :core:test --rerun --tests '*ImportImageEvalTests*'
```
