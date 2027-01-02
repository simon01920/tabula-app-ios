# CALENDAR_LINKS: calendar links that refresh by themselves (iOS first)

Base: SCHOOL_SYNC.md §2 (snapshot, planner, `applySchoolSync`), SCHOOL_SYNC_MAIS.md §1 (`ICSSchoolCalendar`), STUDENT_TOOLS.md §4 (the one-time
calendar link import). Security: research `privacy/SECURITY_REQUIREMENTS.md` S1, S5, S9, S14, S16, S22, S23. Owner order 2026-12-31: the user adds the
`.ics` address of their university once; Tabula keeps the timetable, and the exams found in it, up to date.

## 1. Layers
| Layer | Where | What |
|---|---|---|
| Feed → snapshot, window, refresh policy, connection state | `TimetableCore/SchoolSync/CalendarLink.swift` | pure, Linux-tested |
| "Find your university" | `TimetableUI/SchoolSync/CalendarLinkGuide.swift` | the list, its search and catalog keys; Linux-tested |
| Keychain, connection file, transport, refresh, screens | `App/Sources/SchoolSync/` | `CalendarLinkSync`, `CalendarLinkStore`, views |

## 2. Adding a link
1. Import Timetable › Calendar Link (also Settings › School Connection › Add Calendar Link, which opens the same page with the switch on).
   The page has "Find Your University" (§5).
2. After a successful read, the preview shows a switch **Keep Up to Date**, off by default. Off = the one-time import as before
   (`ShareImportPreview`, Add as New / Replace with backup). On = the connection preview:
   - a group picker when the calendar names groups ("All groups" first; events for everybody are always in);
   - what arrives (lessons, exams, subjects, notices), the host the link points to, and one line on where the link is kept;
   - Add as New Timetable, or Replace “…” (backup labelled `calendar-link` first) → `applySchoolSync(previous: nil, …)`.
   Then the link goes to the Keychain and the connection file is written. Not offered without a database (onboarding): the one-time import stays.
3. One link per device (shortcut; a second one replaces the first after its own Remove).

## 3. Refresh
- **When:** the app becomes active and the last success is over 6 hours ago; Settings › School Connection pull-down or Refresh Now; and inside
  the existing `BGAppRefreshTask` (the reminders' handler, after reminders and Live Activities). The UI never promises when the background runs.
- **Rules:** one request at a time; `If-None-Match` / `If-Modified-Since` from the last 200 (304 = success, nothing changes); `HTTPSFetch`
  with `URLSessionConfiguration.tabula` (15 s request, 30 s resource, 5 MB like the one-time import, ephemeral, no cookie store or cache,
  `User-Agent: Tabula`).
- **Redirects, exception to S3:** an https redirect is followed, also to another host (universities move feeds between hosts, and a
  calendar link request carries no password, cookie or token: the link is the only secret and the server already has it). http and other
  schemes are refused.
- **Back-off:** after a failure the next automatic try waits 1 h, after the second 3 h; after three failures in a row automatic refresh stops
  and Settings says why. A manual refresh always runs and a success resets the count. Without failures the last try also counts for the
  6 hours, so "Not Now" to a much smaller answer is asked again after 6 hours, not at every opening.
- Transport errors that are not the link's fault are not failures and change nothing: a cancelled request (background time ran out,
  Remove), and any transport error while the app is not in front (iOS suspends the app mid-request, which arrives as "connection lost"
  or a timeout). HTTP answers (404, 500, …) always count.
- **One operation at a time:** connect, refresh, Apply Anyway, Replace Link and Remove run one after another. A user's action waits for
  the running one (bounded by the 15 s / 30 s timeouts) and then runs; Remove cancels a running request instead of waiting. An automatic
  refresh never waits: it is skipped while something else runs. None of them ends without a result: Apply Anyway, Replace Link and Remove
  show the problem when they cannot do their work.
- **Order of writes:** the database is written to disk first, then the connection file names the new snapshot as `previous`; a crash in
  between repeats the refresh instead of planning against a snapshot the database never saw. A refresh re-reads the connection after its
  request.
- **Replace Link** loads and reads the new link first; the old one is replaced only when that worked, otherwise its real error is shown.
- **401, 403, 404, 410** → "The link no longer works": the data stays, automatic refresh stops, Settings offers Replace Link and Remove.
- Locked device in the background: the Keychain item and the protected file cannot be read; the refresh is skipped, not counted. In
  practice most background runs are skipped (RISKS #128).
- A newer answer (also "nothing new") withdraws an unanswered question about a much smaller one; Apply Anyway applies only the
  answer that was pending when it was tapped, else nothing. Same for EduPage.
- The question about a much smaller answer is a UIKit alert on the topmost screen (also above a sheet); a screen in transition is
  waited for; the Replace Link sheet holds the question until it has closed; otherwise it waits for the next activation.

## 4. What a refresh may change (the window)
The feed is read with `ICSSchoolCalendar` (group of the connection, `ICSEventInfo.standard`) in the **time zone saved in the connection
when it was made** (`timeZoneID`, the timetable's zone at that moment): floating times always mean the same wall clock, so travelling or
changing the device zone never moves the lessons. Many university feeds show only
a moving window (USOS: only the coming weeks; past lessons drop out), others the whole term (STAG, SIS). Tabula cannot tell them apart from the
file, so **every feed is treated as a window**, the safe choice:

`window = [max(first date in the file, today), max(last date in the file, that start)]`, dates of lessons and exams after the reader's own period cut.

- The past is frozen by the planner (`applySchoolSync(…, today:)`): on a refresh the runs are built from today on, a lesson that left the
  feed ends yesterday, and a week dropped from the past changes nothing; a one-time event of last week, still in the saved snapshot,
  is neither removed nor counted and keeps its notes (SCHOOL_SYNC §2, "What a refresh does with the past"). The window's start (never before today) also keeps past exams and
  the days before a feed that starts later.
- `ICSSchoolCalendar.snapshot(…, previous:, database:)`: the connection's last snapshot on every refresh, so a lesson keeps its ID; the
  database only when there is no saved snapshot (reinstall, second phone), so lessons already there are recognised, not doubled; the planner gets the result's `plannerPrevious`.
- After the last date in the file nothing is deleted either (a feed that ends early, holidays at the end).
- Inside the window the planner's normal three-way merge runs: what the university removed goes, what the user changed stays.
- Exams come by the automatic rule of `ICSEventInfo.standard` (an `examKind` word in SUMMARY or CATEGORIES); unlike the one-time
  import (STUDENT_TOOLS.md §4.1), where the student picks Exam / Single Lesson / Leave Out per one-time event, nothing is asked here.
- A feed without exams leaves the exams part `nil` (not read), so it never deletes exams or trips the suspicious check; the same for
  lessons in a file with only exams.
- An empty file, or one without any lesson or exam, changes nothing (the previous snapshot stays). Fewer than half of the last lessons:
  the existing question (`schoolSync.error.suspiciousAnswer`, also for `noLessons`) with Apply Anyway / Not Now; nothing changes until
  the user says so.
- Replace (into the current timetable) asks first with `schoolSyncReplaceImpact`: the grades and absences of subjects the calendar has no
  namesake for.
- The user's own lessons, homework, notes, attendance and past lessons survive (planner rules + the window). The timetable the user deleted is
  not brought back (`timetableDeleted` → Settings says so).

## 5. Find your university
The user picks the country (suggested from the device's region, else the app's language), then sees its universities by full name; a search
looks in every country (owner's wish, 2027-01-01). The guide behind a university (its system, the universities named in the research, menu path in that system's words, a help page only where the research
found one). Only what the research files document; nothing guessed. Other countries: "in the works".
| Country | System | Path (research file) | Help page |
|---|---|---|---|
| SK | Candle, Comenius FMFI | group calendar `candle.fmph.uniba.sk/kruzky/<group>.ics` (ais.md) | candle.fmph.uniba.sk/kruzky |
| CZ | IS/STAG (10 universities) | Portal › title page › Rozcestník › link to calendar (cz-unis.md) | is-stag.zcu.cz help |
| CZ | SIS (Charles University) | Rozvrh NG › Můj rozvrh › Export; exams: Harmonogram › Export do kalendáře (cz-unis.md) | wiki.matfyz.cz/SIS |
| CZ | IS MU family (11 universities) | Informační systém › Kalendář › Nastavení synchronizace (cz-unis.md) | none found |
| CZ | ČVUT FIT | timetable.fit.cvut.cz/new › calendar icon (cz-unis.md) | timetable.fit.cvut.cz/new |
| PL | USOS (USOSweb) | Mój USOSweb › Plan zajęć › eksportuj (pl-unis.md) | none found |
| PL | Plan zajęć UZ (University of Zielona Góra, group calendar) | plan.uz.zgora.pl › Plan grup › the group › Pobierz dane › Google (ICS), copy icon (pl-unis.md, saved pages) | plan.uz.zgora.pl |
| HU | Neptun | Naptár › Naptár kezelése › Feliratkozási link másolása; English: Calendar › Download calendar › Copy subscription link; old web: Oktatás › Órarend › Naptár Export (hu.md) | vendor docs |
MAIS (mais.md) and AIS (ais.md) have no subscribable link; they get their own connections in School Connection.
- Not in the guide (research 2027-01-02): file-only exports (VUT Studis, ČVUT KOS outside FIT, VŠCHT, MAIS public timetables: the normal calendar file import);
  WAT and ZUT (public group calendars only through third-party sites, no official menu path); Ukraine (ПС-Розклад `timetable_export.cgi`
  has an iCal format but no student menu path, and its iCal has traps: no UID, invented times); CEVRO (IS MU, no V mark); more Neptun
  universities (names not in the research).
- USOS: the steps are confirmed at PANS Chełm (its guide) and Vistula (usos-widget); the other USOS members are listed because they run
  USOSweb, and the note says the menu is "usually" the same.
- SIS and IS MU: a note says the system may refuse requests that do not come from a browser, and to import the file from Safari instead
  (RISKS #129).

## 6. Secrets and storage
- The link is a secret (S9, S14): Keychain, `kSecAttrAccessibleWhenUnlockedThisDeviceOnly`, `kSecAttrSynchronizable` false, no access group;
  service `tabula.calendar-link`, account = the connection's scope. Never in the database, backups, iCloud, logs, error texts or the
  clipboard; the UI shows the host only. A second device asks for the link again.
- **Scope** = hex SHA-256 of `tabula.calendar-link.v1|` + the normalised link (https, host in lower case, no default port, no fragment).
  The same link on a reinstall or a second phone gives the same scope, so the same derived timetable, lesson and subject IDs: the lessons
  are recognised, not doubled, and notes and attendance stay. Neither link nor hash is stored in the database, backups, iCloud records or
  logs: the hash enters only the input of `DerivedUUID` (one-way), and is kept in the connection file and as the Keychain account.
- **Replace Link** keeps the connection's scope (the old link's hash), so a new link of the same university changes nothing in the IDs and
  nothing is doubled. Consequence: after a reinstall or on a second phone, that *new* link hashes to another scope and creates a second
  timetable (RISKS #130); remove the old one there.
- The rest — scope, host, group, name, time zone, last success, last try,
  failures, problem, ETag / Last-Modified and the previous snapshot — is `Application Support/CalendarLink/connection.json`: written atomically with
  `completeFileProtection`, excluded from backup. Seed runs (`-TabulaSeed`) keep it in memory only.
- A Keychain item without a connection file (app deleted and installed again) is deleted at launch.

## 7. Removing
Settings › School Connection › Remove Connection asks: **Keep Lessons** (they stay as normal lessons, no longer updated) or **Delete Lessons and Exams**
(`DatabaseMutation.deleteSchoolData`, the rule of SCHOOL_SYNC §5: every lesson the link ever brought goes, past included, and its exams go too; one with
the user's note, bring list or own day change ends yesterday; what the user made stays). Connecting the link again afterwards brings
the lessons back. The Keychain item and the file with its snapshot go only after Delete Lessons and Exams was applied and saved (or the timetable
no longer exists); a refused change, or one that could not be saved, shows its error and forgets nothing. Works offline and at once (a running request is cancelled first). The dialog says the link keeps working at the university and
can be turned off there where the university allows it.
- **Backups (decision for S23):** the `calendar-link` copy written before Replace is the user's own timetable from before and is always kept.
  Other automatic copies made after connecting (pre-restore, pre-migration, pre-import) hold the database, never the link or the snapshot,
  and cannot be told apart safely from copies the user needs: they are kept and age out by the normal backup rules. The iOS app has no "Delete all data"
action today; when it gets one it must call `CalendarLinkSync.remove(deleteLessons: true)` (deleting the app removes the file; §6 removes the item).

## 8. Texts changed with this feature (G13)
`settings.about.privacy.online`, `import.calendar.link.footer`, the comment in `ICSLink.swift` and STUDENT_TOOLS §4 no longer promise that a link
is never saved: a one-time import does not keep it; Keep Up to Date keeps it in the Keychain.

## 9. Tests
Core: window (moving feed keeps the past, full-term feed, empty, exams only), policy (6 h, Not Now after 6 h, back-off, stop after three,
dead link, cancelled is no failure), status mapping, state after each apply outcome, Remove forgets only after it worked, connection file
holds its fixed fields and no link (canary in encoding and descriptions), Codable round trip. UI package: guide search, keys exist.
Device: `docs/checklists/CALENDAR_LINKS_DEVICE.md`.
