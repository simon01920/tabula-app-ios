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
