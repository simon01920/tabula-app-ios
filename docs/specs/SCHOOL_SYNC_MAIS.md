# SCHOOL_SYNC_MAIS: MAIS universities (ITernal, version 26.1215.1)

Base and rules: SCHOOL_SYNC.md (§2 sync base, §5 privacy). Owner decisions 2026-12-31: timetables are wanted wherever a university uses that function; the
owner can test grades and exams at Trnava University (whose timetable is not in MAIS). Facts: V = seen on public pages today, O = only the owner can check.

## 1. Timetable without sign-in (V: UNIPO, SZU, AOS, APZ, TUKE; BISLA page works, was empty)
| University | Portal |
|---|---|
| TUKE Košice | https://maisportal.tuke.sk/portal/ |
| University of Prešov | https://student.unipo.sk/maisportal/ |
| SZU Bratislava | https://www.szumais.sk/maisportal/ |
| AOS Liptovský Mikuláš | https://mais.aos.sk/maisportal/ |
| APZ Bratislava | https://mais.akademiapz.sk/maisportal/ |
| BISLA | https://mais.bisla.sk/maisportal/ |

Trnava University, DTI: timetable not public; VŠBM: unknown. They are listed with sign-in only.
1. `GET rozvrhy.mais` → cookie JSESSIONID, `<select>` options (faculty, term, programme, year, groups).
2. Fill the pickers: POST the form back with `akcia=zmen_fakultu`, `zmen_sps`, `zmen_rok_studia`; read the new options each time. Options are read, never guessed;
   term IDs change every term.
3. POST `akcia=vytlac_kalendar`, `searchRadio=S`, `typRadio=typ_tyzdenny`, `zvolenaFakultaId`, `zvoleneObdobieId`, `zvolenyStudijnyProgramStudiaId`, `zvolenyRokStudiaPoradie`
   (PRVY, DRUHY, …), `zvoleneSkupinyRozvrhovychJednotiekIds` → 302 `report.htm` → GET with the same cookie → iCalendar (sent as `application/plain`).
- Requests one after another, never parallel (the server keeps page state).
- **ICS → snapshot** is general code (`SchoolSync/`), because refreshing calendar links (Czech and other universities) will use it too: reuse `ICSImport`'s reader and grouping, then
  stable `externalID`s from content (subject, type, weekday, start, end, place, first date), never from the UID, which is new in every export. Times are floating: Europe/Bratislava.
  Built as `ICSSchoolCalendar` (SchoolSync/): a week without the lesson ends its date range (the snapshot has no breaks), A/B = every second
  week with at least three dates, week 1 = the week of the first lesson. A known window (`window:`) keeps what lies outside it; an empty
  calendar changes nothing; a file with only exams leaves the lessons alone. Exams also from CATEGORIES.
- UNIPO puts the group ("2. skupina") in DESCRIPTION, AOS in SUMMARY; TUKE has neither group nor teacher. When several groups are in the file, the user picks theirs.
- Exam-like events become exams only when the text says so; otherwise lessons.
- Changes: read again and compare (the base does it).

**Built (TimetableCore/MAIS/, no networking):** `MAISUniversity.all`, `MAISTimetableFlow` (start → read → ask/choose → send → calendar; a
saved `MAISChoice` walks the steps without asking, `choiceGone` when a value is no longer offered; a single option is chosen without asking;
a post the server ignores stops with `pageChanged`), `MAISCalendar` (title shapes `Name (code) - Type`, joint `Name (code), Name (code) - Type`,
AOS `Name[, topic] G1, G2 - C|P|PZ|V|Proj`; LOCATION `Street, name (room)`; a test topic → exam). Scope = university, faculty, **term**,
programme, year: each term is its own timetable, so the last term stays as it was (the spec had left the term open).
Home page at the timetable address (no form) = `noTimetable`; part of the form missing = `pageChanged`.
Review fixes: groups and type are read from the whole title (AOS lists ~40 groups, more than 100 characters; MAIS does not cut titles,
all 1,367 real ones end with their type). Two group levels (`MAISCalendar.groups`): study groups in SUMMARY, sub-groups in DESCRIPTION;
`MAISChoice.fileGroups` needs one or more per level (`groupNeeded`); when the portal already exported only the chosen groups, titles are
not filtered again. "Riadna dovolenka" is no lesson; "Príprava na test" stays a lesson. The export redirect is followed only to the
portal's `report.htm` (no query, no `%`, at most 3), and a run makes at most 12 requests. Owner pages are cleaned with `scripts/clean-mais-page.py`.

## 2. Sign-in for grades, exam dates, subjects (O)
- The student signs in on the university's own page in a web view (`…/student/login.mais?site_preference=mobile` at Trnava); Tabula never sees the password. Then the cookie
  (JSESSIONID, Path=/student, Secure, HttpOnly) goes to the Keychain and the app reads pages itself.
- **Read only.** Allowed addresses are a fixed list; "Prihlás" / "Odhlás" on exam pages change real registrations and are never requested.
- Page parsers are written after the owner has sent cleaned `index.html`, `terminy.html`, `predmety.html`. Until then: table reader with header-name matching, tested on hand-made pages,
  and a clear "not supported yet" answer. Nothing is guessed into the database.
- Built: `MAISStudentAccess` (GET of listed pages only; today only `home.mais`, the grade, exam and subject pages are `notSupportedYet`),
  sign-out detection (login page, `j_password`, 401/403, redirect to login), `MAISStudentReader.grades/exams(fromPage:owner:)`: columns by
  Slovak or English header names, the page must show the student's name (`owner`, two words or more, either order, confirmed when
  connecting) as page text (not the title, attributes or scripts), else `notYourData`. **What the check proves:** a page that shows nobody's
  name, or only somebody else's, is refused. **What it cannot prove:** that the name is the account holder's and not, say, a teacher's with
  the same name, or that a table on a page with the name belongs to that name. The signed-in session is what binds a page to the student. `gradesPart`/`examsPart` are `nil` when nothing was read and otherwise carry the dates read as `range`, so older
  grades stay. Requests, responses and the flow print and dump without URLs' session IDs, headers, forms or page text (canary test).
- Grades at universities are letters A–FX with credits: `Grade` holds numbers only. Built as: A=1, B=1.5, C=2, D=2.5, E=3, FX=4, weight = credits, letter kept in the title (Slovak ECTS
  usage; owner decision M-1).

## 3. Open for the owner
| # | Question | Built as |
|---|---|---|
| M-1 | Letter grades | numbers as above, letter in the title |
| M-2 | Cleaned pages from the Trnava account | list in `docs/checklists/MAIS_OWNER_TEST.md` |
