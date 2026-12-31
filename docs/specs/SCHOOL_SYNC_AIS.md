# SCHOOL_SYNC_AIS: AiS2 (UPJŠ) and UIS (IS4U)

Base and rules: SCHOOL_SYNC.md. "AIS" means two unrelated products; the user picks the university, never the product. Everything needs a sign-in. Facts from open-source clients (C)
or public pages (V); **no signed-in answer has been seen by us**: every decoder is lenient, refuses what it does not recognise with `unexpectedAnswer`, and never writes a guess.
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
- Letter grades: as in SCHOOL_SYNC_MAIS.md §2 (A=1 … FX=4, weight = credits, letter in the title).
- First version: AiS2 and UIS timetable; AiS2 grades and exams. UIS grades/exams (HTML) later.

## 4. Needed from volunteers
One AiS2 student (ideally Comenius plus one other) and one UIS student: exact list in `docs/checklists/AIS_VOLUNTEER_TEST.md` (what to click, what to save, how to remove personal data and cookies).

## 5. Built in TimetableCore (2026-12-31, `TimetableCore/AIS/`)
- `AISUniversity.all`, `AISAllowList.check`, `AiS2`/`UIS` request builders, `AISPacing`, decoders → `AISRead`, `AISSnapshot.make`. Pure, Linux-tested.
- Every object key must be one some client shows; otherwise `unexpectedAnswer(fields:)` names it. So the first real AiS2 answer will
  most likely be refused until a volunteer's report adds its other field names: on purpose (only ais-euba's unconfirmed guesses exist).
- Signed in: AiS2 sets `JSESSIONID` before sign-in and votr saw `get-access-token` answer 200 without a session, so the proof is the
  studies read; UIS: `/auth/` not answered as a dead session. Dead session = 401/403, a redirect to a sign-in page, or a sign-in form.
- Token hand-over: POST (ais-euba, ais2-exam-watcher); votr uses GET. Volunteer list A9 settles it.
- Scope = host + AiS2 study ID or UIS student number (not the enrolment sheet, which is new every year).
- Odd/even weeks: AiS2 shows only `pravidelnost = "TYZ"` (weekly); other codes are refused, words ("nepárny týždeň") are read. UIS
  `week` words, or the same words in `note` followed by "týždeň"; `periodicity` 0/1, or 2 with words. A two-week cycle needs the
  user's answer to "which week is odd" (`weekParityNeeded`), like the photo import.
- UIS dated read: a dated lesson that is a weekly lesson on that date changes nothing or its room/building/teacher; others are extra
  lessons; `daysOff` cancel the day. Missing weekly lessons are **not** cancelled until a real answer shows whether every lesson is listed.
- Exams: only terms the student is registered for (`datumPrihlasenia` set, or `prihlaseny`), kind `final`, time and room in the note.
- Grades: a subject with 0 credits cannot weigh its letter and is counted in `leftOut`.
