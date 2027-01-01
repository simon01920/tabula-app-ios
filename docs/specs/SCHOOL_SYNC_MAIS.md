# SCHOOL_SYNC_MAIS: MAIS universities (ITernal, version 26.1215.1)

Base and rules: SCHOOL_SYNC.md (§2 sync base, §5 privacy). Owner decisions 2026-12-31: timetables are wanted wherever a university uses that function; the
grades and exams can be tested with a real account at one university (whose timetable is not in MAIS). Facts: V = seen on public pages today, O = only the owner can check.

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
portal's `report.htm` (no query, no `%`, at most 3), and a run makes at most 12 requests.

## 2. Sign-in for grades, exam dates, subjects (pages seen at one university on 2027-01-01; structure in the research notes, no personal data)
- The student signs in on the university's own page in a web view (`…/student/login.mais`); Tabula never sees the password. Then the cookie
  (JSESSIONID, Path=/student, Secure, HttpOnly) goes to the Keychain and the app reads pages itself, one request at a time, no redirect
  followed by the transport (the flow decides).
- **Read only, fixed list** (`MAISStudentAccess.check`, before every request): GET `home.mais` (only with `site_preference=normal&lang=sk`
  or nothing), GET `mojeStudium.mais?smi=` and `termin/mojeTerminy.mais?smi=` with the `smi` of the home page's menu, GET
  `mojePredmetyStudia.mais` (the redirect target), POST `mojePredmetyStudia.mais` with one `oarksId` offered by the page's term picker (plus
  only the other controls of that form), POST `hodnoteniePredmetuStudia.mais` with exactly one numeric `id` taken from the grades page, POST
  `tlacKalendar.mais` with an empty body. Anything else is `notAllowed`, and so is every request whose address or form contains
  "prihlas", "odhlas", "terminId", "predmetId", "zapis", "uloz" or "logout" (folded), whatever the list says. Tested with a list of forbidden requests.
- **Layout and language:** the first request switches the session to the normal layout in Slovak; the readers also check the Slovak
  headers, so a page in another language or a changed page is `pageChanged`, never a wrong answer.
- **Owner:** `#loggedIn strong` must contain the connected student's name (confirmed when connecting, `MAISStudentReader.owner(fromPage:)`):
  whole words, either order, accents ignored, academic titles ignored (they change at graduation); else `notYourData`. A page
  without that element is `pageChanged` (or `maintenance` when it says "údržba"/"odstávka"). The grade detail may come without the bar;
  when it has one it must be the owner's. What the check cannot prove stays as before: the session binds the page to the student.
- **Refresh** (`MAISStudentFlow`, at most 40 requests): home → "Moje štúdium" (302) → grades of the current term → each other term of the
  picker (at most 3 terms, the most recent first: by the year and ZS/LS in the labels when every label has a year, else by their
  distance from the current term in the picker, either order; a term not read this run keeps its known grades and their subjects,
  so a picker of more than 3 terms deletes nothing; the year is the first 4-digit number, so a summer term labelled with its
  calendar year ranks after the next winter term: RISKS #147) → a detail for each final grade that is new or changed against `previous`
  (at most 24 per run; an unchanged grade is never asked for again; further new or changed grades wait for the next refresh with a
  notice `mais.notice.waiting`: the known grade stays until then, so `previous` itself says that their detail is still wanted) → "Moje termíny" (owner check, must offer the export) → iCal export.
- **Grades** (`table.basic_grid` with headers Predmet, Kr., CH): subject "(DEPT) Name (CODE)" → subject ID `code:CODE`, the same as in the
  public timetable's and the exam export's titles. CH "B (1.5)" → the final grade: A=1, B=1.5, C=2, D=2.5, E=3, FX=4 (M-1), weight =
  credits, title = the letter. An empty CH is no grade (its `title` "Neprospel" means nothing); a result without a letter (CH empty with
  the "Absolvoval úspešne" icon, or "Z") is left out and counted (`mais.notice.withoutLetter`). Detail: date of the attempt that gave the
  letter (the latest one; "00. 00. 0000" is none), partial grades with a letter (weight 0.01, so inside the subject its final grade decides;
  points are left out and counted). Credits weigh only inside a subject: the app's overall average is the plain mean of the subject
  means (`GradeAverage`, STUDENT_TOOLS §5), not the credit-weighted study average the university prints (open: M-3). Without a detail (none, no tables) the grade keeps its known date or gets today's.
  IDs: `code:CODE|term:<oarksId>|final`, `…|partial|<P.č. or date>`. `gradesPart.range` = the dates read, so other terms and years are
  never deleted; `nil` when no grade was read.
- **Exams:** the export (`ICSSchoolCalendar`, DURATION, floating times in Europe/Bratislava) holds only the dates the student is signed up
  for: every event is an exam (kind from CATEGORIES or SUMMARY, else final; "Termín hodnotenia" names no kind), never a lesson; notes =
  time, room, building. `examsPart.range` = today … +730 days, so past exams stay. An empty calendar is "no exams", accepted only
  because the exam page before it was the owner's. An export with an event that could not be read (no name, start or length, all
  day, over midnight) adds and updates the exams read but removes none (`examsComplete == false`, `examsPart.dates == []`): the
  unreadable event may be the exam that would go.
- **Errors, never a silent empty answer:** sign-in page, 401/403 or a redirect to login → `sessionExpired`; 503 or a maintenance page →
  `maintenance`; other person → `notYourData`; missing table, menu, export or a term switch the server ignored → `pageChanged`; another
  host or an unlisted redirect → `notAllowed`. One exception: another error status (404, 500) on one grade detail page only delays
  that grade (it waits like one over the cap, with `mais.notice.waiting`; a page broken for good keeps a new grade waiting, RISKS #145); a login, 401/403 or 503 there still ends the run. The flow, requests and responses print and dump without names, IDs, session IDs or pages
  (canary test).
- **For the app:** one `MAISStudentFlow(university:owner:previous:today:)` per refresh; `start()`, then `read` each answer until `.done`.
  Plan `result.snapshot(scope:name:)` with the stored snapshot as `previous` and store `snapshot.keepingUnread(from: previous)`.
- **Where the grades go:** at a university with no timetable in MAIS the student's own timetable, typed or from a photo:
  `applySchoolSync(previous:current:into: ownTimetable, matches:)` (SCHOOL_SYNC §2 "Into your own timetable"). MAIS subjects are
  `code:CODE`, so a subject the student named after its code ("Algebra (KX/ALG1)") or gave the code as short name is found even
  when the name differs. Keep `plan.subjectMatches` with the connection, show `plan.unmatchedSubjects` and put the student's choice
  into `matches`. Removing the connection with its data applies an empty snapshot (`subjects: []`, empty grades and exams) the same
  way, with `confirmed: true` (the student asked for it; without it the empty answer is a question): the school's grades and exams
  go, the student's subjects stay.
- **If the university later publishes its timetable in MAIS** (no code for it now): the public timetable is its own connection and
  its own timetable per term (§1), with subjects `code:CODE` under its scope. Nothing moves by itself: the grades and exams stay in the
  timetable the student chose, on the same subjects. When the student makes the published timetable their main one, the app offers
  "Move grades and exams there": it first moves the records to the new timetable's subjects (as "replace" does today, by subject
  name; the codes in both titles make that reliable), then points the grades' connection at it (`into:` the new timetable, `matches`
  emptied, so the moved items are recognised at once). Until that step is built, the two stay side by side.

## 3. Open for the owner
| # | Question | Built as |
|---|---|---|
| M-1 | Letter grades | numbers as above, letter in the title |
| M-2 | Session length, second semester, other universities | `docs/checklists/MAIS_OWNER_TEST.md` |
| M-3 | Should the overall average of a university weigh subjects by credits (the study average MAIS prints)? | plain mean of the subject means, as for every school; credits weigh only inside a subject |

## 4. The app (iOS, built 2027-01-01 on feature/mais-app; nothing has run on a device yet)
One page, Settings › School Connection › **MAIS**, with two independent parts; also reachable from "Find Your University", which
lists the MAIS universities under Slovakia ("Connect Directly", `CalendarLinkGuide.connectors`; AiS2/UIS add their lists there).
Each university says in one line what it offers (timetable without sign-in / grades and exam dates with sign-in / both).
| Layer | Where | What |
|---|---|---|
| Step logic, transport rules, file, refresh | `TimetableUI/SchoolSync/MAISClient.swift`, `MAISConnecting.swift`, `MAISConnection.swift` | `MAISClient` (host, cookies in memory, 250 ms pacing, no redirect followed), `MAISSignInPolicy` (web view, pure), `MAISTimetableConnecting`, `MAISStudentConnecting`, `MAISConnection` (file), `MAISRefresh`, `MAISProblem`. Linux-tested (`MAISAppTests`) |
| Made-up university | `TimetableUI/SchoolSync/MAISFixtureWire.swift` (DEBUG) | portal pickers, iCal export, signed-in pages of "Univerzita Vzorová v Demove" |
| Bytes, Keychain, screens | `App/Sources/SchoolSync/MAIS*.swift` | the EduPage wire (bytes only), `MAISStore` (= `SchoolConnectionStore`), `MAISSync`, `SchoolSignInWebView`, `MAISConnectionView`, `MAISSheets`, `MAISRoutes` |

- **A, timetable:** university → the portal's pickers as it asks them → portal groups → groups in the file (one or more per level)
  → preview → Add as New / Replace (backup first, label `mais`). After Back, a choice on an earlier page starts a new session with
  the values before it, so the server's page state always matches the screen. Scope `<university>|main|term:<id>`: the key is
  fixed ("main", not a random UUID), so a second phone derives the same IDs. Refresh: the saved choice walks the portal without
  asking (`choiceGone` / `groupNeeded` pause and say so); `MAISCalendar.snapshot(previous:database:)`, planner gets `plannerPrevious`,
  stored `snapshot.keepingUnread(from: plannerPrevious)`.
- **B, grades and exam dates (Beta):** the university's `login.mais` in a web view (S7: `WKWebsiteDataStore.nonPersistent()`, no
  script, no form reading, no challenge handler, inspection off, only https on the student host; another host is refused with
  `otherSignInSite`, as the core lists no single sign-on host) → after a student page loaded, the JSESSIONID of exactly that host
  (secure, student path, one value) is taken and the web view and its store go → one GET of `home.mais` (checked by
  `MAISStudentAccess.check`) proves the session and brings the name → "Is this you?" (No = new empty web view) → Stay Signed In
  (off by default) → where it goes (chosen once: the MAIS timetable when A is connected for the same university, else the active
  one; changing it = sign out and connect again) and what (Grades, Exam Dates; read only, said on the page) → **every** subject once:
  found ones and not found ones, each changeable (one of mine / Add as New / Skip; skipped subjects are kept in the file and left
  out) → preview with counts → Add. Scope `<university>|student|<person>`, the person a SHA-256 of university and folded name without titles (never the name), so two students on one phone never share an ID and a second phone of the same student derives the same ones. Settings › MAIS › Subjects shows the same list
  later; a change is applied at once from the last snapshot (no request).
- **Sign-in sheet (review fixes 2027-01-01):** a "#" link stays on the page; a tapped link to another site is not opened
  (`mais.signIn.elsewhere`), and only the sign-in itself going to another host says `otherSignInSite`. Cookies of a page that
  finished while a check ran are checked when it ends; a signed-in page without a name is `pageChanged`. Any problem shows its
  message and a fresh, empty web view. Cancel, swipe-down and the sheet going away stop every step; once applying began, Cancel
  is off. Sign In on a connection refreshes the grades part only; the new session is stored only after every page was the
  student's and the data went in. Both switches off: no request. Every page of the sheet is covered in the app switcher.
- **Matches (core round 3):** the subjects the student picked by hand go to the planner as `corrected` in that one run (at
  connect and after Settings › Subjects › Save); the returned `subjectMatches` are kept after every run. A pick stays in the
  connection file (`StudentPart.corrected`) until a run with it was applied, so a failed run right after it never undoes it. After `connectedElsewhere`
  or a deleted target, `SchoolSyncPlanner.connectedTimetable` names where the grades are, and Settings offers "Keep Syncing in
  “…”". Every change of the timetable part goes through one helper (`MAISSync.applyTimetable`), so the shared delete and
  connect-again fixes fit in one place.
- **Session:** Keychain (`WhenUnlockedThisDeviceOnly`, not synced, service `tabula.mais`) only with Stay Signed In, else memory
  only. An ended session (`sessionExpired`, or `notYourData`) deletes it and pauses B; Sign In is offered; A goes on.
- **Refresh:** both parts one after the other, one operation at a time (`MAISSync.exclusively`, the connect sheets too), when the
  app opens, becomes active and in the background task; 6 h / 1 h / 3 h / three failures as calendar links. Suspicious answers ask
  (`mais.suspicious.title`). Writes: database, then the file.
- **Leaving:** Remove (A) with Keep / Delete Lessons; Sign Out (B) with Keep / Delete Grades and Exam Dates (the emptied snapshot
  goes `into:` the same timetable; the student's own subjects are never changed). The session goes first, offline too.

### Security requirements for MAIS (research `privacy/SECURITY_REQUIREMENTS.md`)
| # | State | How (code; test) |
|---|---|---|
| S1 | met | the EduPage wire (`URLSessionConfiguration.tabula`, system trust); validate bans trust and web-view script code |
| S2 | met | `MAISClient.send` refuses another host, http, port, user, fragment before any byte (`theClientAsksOnlyItsHostAndFollowsNoRedirect`); the flows check every answer's host |
| S3 | met | the wire follows no redirect; the flows follow only `report.htm` and the listed student pages |
| S4 | met | only the core flows build requests (`MAISStudentAccess.check` before each signed-in one); validate: the only wires are the EduPage wire and the two DEBUG fixtures |
| S5 | met | one operation at a time, 250 ms pacing, the core's caps (12 / 40 requests); an ended session is never retried by itself |
| S6 | met | cookies per `MAISClient`, in memory; the web view's store is non-persistent and emptied when it goes |
| S7 | met (device check open) | `SchoolSignInWebView` + `MAISSignInPolicy` (`theWebViewStaysOnTheStudentHostAndTakesOnlyItsCookie`); the visible host line; no `evaluateJavaScript`/`WKScriptMessageHandler` (validate) |
| S8 | n/a | USOS |
| S9 | by code, device check open | `MAISStore`: `WhenUnlockedThisDeviceOnly`, not synchronised, no access group |
| S10 | met | no password exists; the session is stored only with Stay Signed In (off by default), else memory |
| S11 | met | no connection file at launch → the Keychain item goes |
| S12 | met | `EduPageSecret` for the session; `MAISRequest`/`MAISResponse`/flows print without bodies (core); `theConnectionFileHoldsNoSessionAndKeepsItsKeys` |
| S13 | by code, device check open | fixed keys tested; complete protection, excluded from backup |
| S14 | n/a | calendar links |
| S15 | met | only `SchoolSnapshot`; every signed-in page checked against the confirmed name (core); `notYourData` drops the session |
| S16 | met | nothing in the MAIS code logs |
| S17 | met | no dependency |
| S18 | met | no connection data in database, backups, exports |
| S19, S20 | n/a | Android, iCloud |
| S21 | met (device check open) | the sign-in page is covered when the scene is not active; no password field of ours |
| S22 | met | Sign Out and Remove cancel a running operation; the session goes at once, offline too |
| S23 | met | Keep or Delete; Delete clears texts (planner) and drops the snapshot with the part |
| S24, S25 | n/a | Tabula API |

Open: the web view and the session handover have never met a real MAIS (M-2); single sign-on hosts of other universities are
unknown (a university that sends its sign-in elsewhere says so); changing the target timetable later is not built (core refuses it).
