# SCHOOL_SYNC_AIS: AiS2 (UPJŠ) and UIS (IS4U)

Base and rules: SCHOOL_SYNC.md. "AIS" means two unrelated products; the user picks the university, never the product. Everything needs a sign-in. Facts from open-source clients (C)
or public pages (V); **no signed-in answer has been seen by us**: decoders accept every spelling the clients show, refuse what could change the data (§5) with `unexpectedAnswer`, and never write a guess.
Shipped as "Beta".

## 1. Universities (V 2026-12-31)
AiS2: ais2.{uniba, upjs, umb, euba, ucm, ukf, uvlf, aku, ujs, vsvu}.sk; not answering that day: ais2.tnuni.sk, ais2.ku.sk, ais2.vsmu.sk.
UIS: is.stuba.sk, is.uniag.sk, is.tuzvo.sk, is.paneurouni.com. The same code serves Czech UIS schools later (MENDELU, ČZU, VŠE).

## 2. Sign-in (both)
The university's own page in a web view; Tabula never sees the password. Cookies go to the Keychain (`JSESSIONID` for AiS2, `UISAuth` for UIS). A dead session → "Sign in again"; never an automatic
login attempt (accounts lock after 5 wrong passwords). Finished = the session cookie works on one read request.
AiS2 then: `POST /ais/rest/apps/get-access-token` with a fixed header read from the public `/ais/apps/student/sk/main.js` → response header `AISAuth`; sent on every call together with the cookie,
replaced whenever an answer carries a new one.

## 3. Reads (fixed list, read only; some GET addresses in both products change state)
| | AiS2, JSON under `/ais/rest/` | UIS under `/auth/` |
|---|---|---|
| Studies | `portal/student-predmety/studia` → sheet id | from the page |
| Timetable | `apps/rozvrh/data` | `katalog/rozvrhy_view.pl?rozvrh_student=<id>;zobraz=1;format=json` → `periodicLessons` |
| Dated lessons | – | plus `typ_vypisu=konani;konani_od=D.M.YYYY;konani_do=D.M.YYYY` → `blockLessons`, `daysOff` |
| Grades | `portal/student-predmety/znamky/{sheet}` | later (HTML) |
| Exams | `portal/student-predmety/skusky/{sheet}/v2` | later (HTML) |
| Term dates | `portal/student-predmety/upozornenia/{sheet}` | later |

- At most one request at a time, 40 a minute, timetable not more often than every 15 minutes.
- Lessons carry their own times, odd/even weeks, date ranges, type and room → `SchoolLesson` with `start`/`end`, `cycleWeeks`, `validity`, `lessonType`.
- Letter grades: as in SCHOOL_SYNC_MAIS.md §2 (A=1 … FX=4, weight = credits, letter in the title). That file is only on the branch
  `feature/mais` until it is merged; the rule is the owner's decision M-1 there.
- First version: AiS2 and UIS timetable; AiS2 grades and exams. UIS grades/exams (HTML) later.

## 4. Needed from volunteers
One AiS2 student (ideally Comenius plus one other) and one UIS student: exact list in `docs/checklists/AIS_VOLUNTEER_TEST.md` (what to click, what to save, how to remove personal data and cookies).

## 5. Built in TimetableCore (2026-12-31, `TimetableCore/AIS/`)
- `AISUniversity.all`, `AISAllowList.check`, `AiS2`/`UIS` request builders, `AISPacing`, decoders → `AISRead`, `AISSnapshot.make`. Pure, Linux-tested.
- Unknown keys (owner decision M1, 2026-12-31; a long refuse list would break the import for everybody): always refused at the root.
  Inside a list item: value `null`, `false`, `0`, `""` or `[]` → ignored; folded name with `zrus`, `storno`, `cancel`, `odpad`,
  `presun`, `nahrad`, `supl`, `odhlas`, `tyzd`, `tyden`, `week`, `parit`, `pravid`, `period`, `freq`, `cykl`, `cycle` → refused; with
  `skup`, `group`, `kruz`, `zapis`, `zaps`, `regist`, `prihl`, `stav`, `status`, `state`, `platn`, `valid`, `datum`, `date`, `aktiv`,
  `active` → imported, listed in `uncertainFields` (the preview says some lessons may not be the student's); anything else → ignored,
  listed in `unknownFields`. Names only, never values. Missing required fields, wrong types and unknown values of known fields
  (`pravidelnost`, `typ`, letters, `week`) are always refused.
- Signed in: AiS2 sets `JSESSIONID` before sign-in and votr saw `get-access-token` answer 200 without a session, so the proof is the
  studies read; UIS: `/auth/` not answered as a dead session. Dead session = 401/403, a redirect to a sign-in page, or a sign-in form.
- Token hand-over: POST (ais-euba, ais2-exam-watcher); votr uses GET. Volunteer list A9 settles it.
- Scope = host + AiS2 study ID or UIS student number (not the enrolment sheet, which is new every year). The person comes only from
  the refresh's own proof read (`AiS2.person(of:at:stored:)`, `UIS.person(inPage:at:stored:)`); another one than the stored one is
  `wrongPerson`, and `AISSnapshot.make` takes only that checked `AISPerson`.
- **New study (Bc. → Mgr.)** gives a new study ID: the refresh answers `wrongPerson`. The app then offers to connect the new study as a
  new timetable (new scope) and to disconnect the old one; the old timetable keeps its lessons until the user deletes it (the planner
  never removes them by itself, because the new scope attaches instead of refreshing). It must not reuse the old connection.
- **No data loss across years:** grades of sheet Y/Y+1 cover 1 October Y to 30 September Y+1 (`decodeGrades(_:sheet:)`; a September
  resit of the old sheet is outside the new one), and the year is part of each grade's ID, so a repeated subject keeps last year's FX
  next to this year's grade. Exams cover tomorrow on (`decodeExams(_:today:)`): past exams, and one AiS2 drops on its own day, stay.
- Odd/even weeks (`AISWeekAnchor`): AiS2 shows only `pravidelnost = "TYZ"` (weekly); other codes are refused, words ("nepárny týždeň") are read. UIS
  `week` words, or the same words in `note` followed by "týždeň"; `periodicity` 0/1, or 2 with words. A two-week cycle needs the
  user's answer to "which week is odd" (`weekParityNeeded`), like the photo import.
- UIS dated read: a dated lesson that is a weekly lesson on that date changes nothing or its room/building/teacher; others are extra
  lessons; `daysOff` cancel the day. Missing weekly lessons are **not** cancelled until a real answer shows whether every lesson is listed.
- Exams: only terms the student is registered for (`datumPrihlasenia` set, or `prihlaseny`), kind `final`, time and room in the note.
- Grades: a subject with 0 credits cannot weigh its letter and is counted in `leftOut`, carried to `AISSnapshot.leftOut` for the preview.
- The odd week: `.oddWeek(containing:term:)` keeps `AISRead.weekTerm` (AiS2: first date of the odd/even lessons; UIS: `periodId`);
  without either, a hash of the odd/even lessons' IDs; a timetable of another term throws `weekParityNeeded`, so the user is asked again. `.calendarWeeks(today:)` = odd ISO
  week: anchored on ISO week 1 of the current year (shortcut until `SchoolWeekCycle` can carry `isoWeekParity`; in a 53-week year
  weeks after New Year are wrong until the first refresh in January). Checklist A3/B4 asks which of the two a university means.
- Dates with a time and `Z` or an offset are converted to Europe/Bratislava; without a zone the date part is used.
- UIS dated read needs `blockLessons` (a root without it is refused, not "no changes"); `daysOff` entries are clamped to the range,
  each day once; more than 1,000 entries is refused.
- Pacing: the dated read has its own 15 minutes; a last read "in the future" (clock set back) limits nothing.
- `AiS2Session`, `AISRequest`, `AISAnswer`, `AISPerson` and `AISSnapshot` print, debug-print and dump no cookie, token, header value or student number.
