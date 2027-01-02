# SCHOOL_SYNC: timetable, grades and homework from school systems (first: EduPage)

Owner decisions 2026-12-31:
- **The school publishes its timetable →** no sign-in: school, class, groups, done.
- **The user also wants grades, homework, tests →** they may sign in; it is offered, never required.
- **The school does not publish its timetable →** sign-in is required for the timetable, and the app says why.
- Slovakia and Czechia. iOS first, then the same on Android. MAIS and AIS follow on the same base.

Facts below come from public answers of real schools (V) or from open-source clients (C); nothing signed in has been tried by us.
EduPage has no public official API: keep it in its own folder, so it can be repaired or removed alone. Tabula is not connected with
aSc / EduPage; the UI says so once. No code is copied from GPL projects (`edupage-api`); MIT ones may be ported with a notice.

## 1. Layers
| Layer | Where | What |
|---|---|---|
| Sync base, no school named | `TimetableCore/SchoolSync/` | `SchoolSnapshot`, `SchoolSyncPlanner`: snapshot + database → changes |
| EduPage format | `TimetableCore/EduPage/` | request values, decoding, → `SchoolSnapshot`. Pure, Linux-tested, no network |
| Bakaláři format (public timetable, Czech schools) | `TimetableCore/Bakalari/` | finder, pages, → `SchoolSnapshot`; `SCHOOL_SYNC_BAKALARI.md`. Core and iPhone screens (§4a there); not yet run on a device |
| ПС-Розклад format (public dated timetables, Ukrainian universities) | `TimetableCore/Rozklad/` | group list, dated lessons → one-day lessons of a `SchoolSnapshot`; `SCHOOL_SYNC_ROZKLAD.md`. Core only so far; the app plans only through `RozkladTimetable.plan` |
| Škola OnLine (Czech schools, signed in, **Beta**) | `TimetableCore/SkolaOnline/` | token sign-in and refresh (`SkolaOnlineSession`: one refresh, one automatic sign-in), user, dated timetable → one-day lessons of a `SchoolSnapshot`; `SCHOOL_SYNC_SKOLAONLINE.md`. Core only; built from the vendor's API description, never run against the server; the app plans only through `SkolaOnlineTimetable.plan` |
| Optivum format (public plan pages, Polish schools) | `TimetableCore/Optivum/` | plan address, class list, class page, → `SchoolSnapshot`; `SCHOOL_SYNC_OPTIVUM.md`. Core only so far. Address and HTML text rules shared with Bakaláři (`SchoolSync/SchoolAddress.swift`, `SchoolHTML.swift`) |
| Drafts and texts | `TimetableUI/SchoolSync/` | flow state, notices, `DatabaseMutation.applySchoolSync` |
| Step logic and transport rules | `TimetableUI/SchoolSync/` | `EduPageClient` (host, redirects, cookies, size, dead session), `EduPageConnecting` (which request follows which answer), `EduPageConnection` (file, policy), `EduPageRefresh`. Pure, Linux-tested with fake answers; `EduPageFixtureWire` = the made-up DEBUG school |
| Bytes, Keychain, screens | `App/Sources/SchoolSync/` | `EduPageURLSessionWire` (only sends), `EduPageStore`, `EduPageSync`, `EduPageConnectView`, `EduPageConnectionView`, `EduPageRoutes` |

## 2. Sync base
- `SchoolSnapshot` (Codable): `source` ("edupage"), `scope` (school + class or pupil, part of every ID), bell periods, subjects, base
  lessons, dated changes with the range they cover, grades, tasks, exams. A lesson (and a one-day change) is in a period (`periodID`,
  `span`) or at its own times (`start`, `end`), exactly one of the two; optional `validity` (date range), `lessonType`, `building`. No
  periods → a free-form timetable (no bell schedule), else a bell-schedule one. Every item has an `externalID`. `nil` for a part means "not asked or
  not allowed" and changes nothing (a `nil` timetable leaves the timetable entity, its days, cycle, time structure and bells as they are:
  an exams-only or grades-only refresh never turns a 90-minute free-form default into 45 or a bell schedule into free form); an empty
  list means "there are none". Numbers no count can be ("1e300", beyond 32 bits) leave their item out, counted; "nan", "inf" and
  hexadecimal are no numbers (`SchoolNumber`, the same as the Kotlin twin).
- **IDs are derived**: `DerivedUUID.make("tabula.school.v1|<source>|<scope>|<kind>|<externalID>")`. The same item gets the same ID on every
  device and every refresh. No schema change.
- `SchoolSyncPlanner.plan(previous:current:database:timetableID:)` is a three-way merge. `previous` is the last snapshot applied on this device,
  **stored as `current.keepingUnread(from: previous)`, never the bare answer**: a part not read (`nil`) stays as `previous` had it, and
  items of a read part dated on days it did not read stay too (with their subjects), so a deletion by the user stays and a withdrawal
  by the school is carried out at the next read that covers them. Every connector does this (calendar links in
  `CalendarLinkConnection.succeeded`; EduPage, MAIS, AIS and Bakaláři in their app layers; ПС-Розклад in its entry point). It also
  remembers the school's last version of items that left the answer (`departed`, bounded; see "An item that comes back" below).
  A snapshot saved by an older app version has none and loads unchanged.
  - A field is written only when it changed at the school (previous ≠ current) or the entity is new. A colour, name, note or reminder the
    user changed stays. A value that changed at the school is written also over an older edit of the user (a student needs the new room
    or time). Known limit (decided 2027-01-01): each device keeps its own `previous`, so when device A applied a school change, the user
    edited that field afterwards, and device B refreshes later with an older `previous`, B writes the school value over the edit once;
    afterwards B's `previous` is current and the edit stays when made again. Better than a device stuck on an old room for good.
  - **Online-lesson link** (`SchoolLesson.link` → `Lesson.link`, added 2027-01-02, owner-approved): the school's meeting link, a
    field of its own (the sync never writes into the student's `notes`). Written like room and teacher, but compared and written
    only as `OnlineLessonLink.validated` gives it (DOMAIN_MODEL §3.5; an invalid link from a connector counts as no link, so it
    never wipes one the student set). One exception: when the school takes its link away, the stored link is cleared only while it
    is still the school's last one, so a link the student set stays. The sync is where links are checked on the way in; a stored
    value is not stripped on load, merge or restore, and the lesson detail refuses one that fails. Not part of any derived ID. ПС-Розклад fills it from `RozkladLesson.link`; every other connector passes `nil` (so it never
    changes there). The returning-item rules below apply to it like to any field. Not in share links, widgets, the watch or
    notifications.
  - **An item that comes back is not new** (decision of 2027-01-02: keep the student's changes): a subject, lesson, change, grade, task
    or exam that is stored and live but missing from this device's `previous` answer keeps what the student changed, and a field the
    school changed follows the school.
    - *Remembered version* (the normal case): `keepingUnread` keeps the school's last version of every item that left the answer
      (`SchoolSnapshot.departed`, per part). When the item returns, the planner merges against that version as if it were in
      `previous`: a field is written exactly when the school changed it, so a room or teacher the school changed follows it, and a
      note, own room, weight, task notes or a lesson end the student set stays. A remembered record is only this baseline: it is never
      applied to the database, never counted, never counted towards a suspicious answer, never shown, and it brings nothing back (a
      tombstoned item follows the rules below as if no record existed). Bounds: a record whose own date (lesson end, change, grade,
      exam date, task due) lies more than 400 days before the lower median of the dates its part knows (answer and records) goes:
      the snapshot carries no clock, and the median moves by one rank at most for any single item, so one date in 2100 or 1970
      cannot make the other records go or keep itself. At most 2000 stay per part (the earliest departures go first); one back in
      the answer is no longer remembered; a part not read moves nothing into the records. A lesson that left a window feed and
      started before the window is remembered cut the way the planner cut it (to the day before the window), so when it returns
      with the school's dates unchanged the cut, being the sync's, is undone. The records live only in the device-local
      connection file, with the rest of the snapshot.
    - *No record at all* (another device wrote the item, or the snapshot was saved before 2027-01-02 and loads with
      `departed == nil`): the database tells per field only whether anybody wrote it since the sync made the entity
      (`EntityMeta.clock(for:) == createdAt`). Such a field follows the school; a field written since stays, and the item counts as
      `SchoolSyncCount.kept` (not shown yet). Remaining limit (RISKS #189): a field written since by an ordinary school change
      cannot be told from a student's edit, so it keeps the stored school value; a lesson's dates follow the school in this case.
    - The same rules apply to a subject the sync made in the student's own timetable (`ownSubjects`); the student's own subjects are
      never written (the subject-matching rules). Connecting writes everything.
  - An entity is deleted only when it was in `previous`, is gone from `current`, and its part of the snapshot was read. Entities the user made
    are never touched. **The user's deletion always stays:** a tombstoned item that is in this device's `previous` was deleted by the user
    (or by another device) and never comes back because it changed at the school. Only an item that is not in `previous` and is in the
    answer is new at the school and comes back (a lesson with "|again" where the past requires it): a lesson the school removed and
    returned comes back on the device that saw both answers, and through sync on the others. To get a deleted school lesson back the
    user undoes the deletion; otherwise adds it by hand, or deletes the timetable and connects again.
  - A feed of a window (`SchoolTimetable.range`, e.g. "today + 14 days", one term) never deletes lessons outside it; a lesson that left it
    and started earlier is shortened to the days before the window, and a lesson cut by the window start keeps its earlier start.
    `range == nil` = the answer is the whole timetable.
  - **The past is frozen, for every connector:** a refresh never removes or shortens anything before today, adds nothing there either,
    and notes, attendance and edits survive (property-tested over random refresh sequences with moving windows, whole-term feeds and
    plain files). The planner gets `today` (else a feed's window start) and: keeps the stored days before it when the school changes a
    lesson's dates; starts a lesson a refresh creates today at the earliest; ends a removed lesson yesterday; and when the school brings
    back a lesson it had ended, or dates that cannot join its past at the lesson's next turn (4–25 January, back from 15 February),
    makes a new generation of it (`…|again`) and ends the old one yesterday at the latest, instead of joining across the gap. A deleted
    lesson that comes back starts today.
    Calendar feeds build runs from today on during a refresh, keep the A/B cycle once found, and get `previous` so that a run that
    continues a lesson keeps its ID (`ICSSchoolCalendar.snapshot(…, previous:)`); IDs never depend on where a window starts.
  - **What a refresh does with the past** (the border is `today`, else the window start; connecting writes everything):
    - *Lessons:* a lesson whose dates end before the border takes no part, on either side of the merge. In `previous`, in `current`
      or in both, it is not added, rewritten, removed, counted, or counted towards a suspicious answer, and it gives its notes to no
      other lesson. Only when the school now gives it dates from the border on is it read again (as a lesson that changed; without a
      gap it stays one lesson). A lesson across the border keeps its days before it (above).
    - *Changes* (owner decision 2027-01-02: history stays complete, and is never rewritten): a change dated before the border that
      the database already has on that day (seen by this device or another, live or removed) is left exactly as it is: never
      rewritten, never brought back (a past cancellation the user removed stays removed, on every device), never removed (also when
      the school no longer lists it). One the database has never had there is added late. The one exception is the freed return
      below. A change the school moves from a past day to another day under the same ID is a new change (`<externalID>|again`, the
      next generation each time): the past day keeps its own, the new day gets the new one, and only that one follows the school
      from then on. One it moves from a coming day into the past moves there (added late on the past day, gone from the coming one);
      one moved off a past day and back leaves the past day as it is and removes the coming day's generation. The stored change is
      found by the date of the item in hand: the answer's for a write, the last answer's for a removal. "In the last answer" (so
      a tombstone is the user's) holds for a generation only when the last answer names that generation: one the sync removed
      when the school moved the change back comes again when the school moves it there again.
      A change on a lesson with several generations (`…|again`) goes to the generation that runs on the change's day (a late change
      of a past day to the old one, a coming one to the newest).
    - *Grades, tasks and exams* have no frozen past (they are dated in the past by nature): the rules below apply on both sides alike.
  - **What the user has on a lesson the school removes** (`plan(…, today:)`, the app always passes today): a lesson that already took place
    is not deleted but ends yesterday, so its past days, its absences and its notes stay where they were. When exactly one lesson with the
    same subject, groups (`SchoolLesson.groups`) and type left and one came, the new one also gets the old one's notes and bring list.
    Absences always stay (they count under their subject snapshot, ABSENCES.md). A lesson that had not started yet is deleted with the
    changes that refer to it.
  - Homework, tests and grades the user touched (ticked, notes, subtasks, attachments, topics, a reminder choice, another weight …: the
    stored item differs from what the school's last answer made of it) stay when the school removes them. Untouched ones are deleted with
    their text cleared.
  - `SchoolPart.dates` = the days inside `range` that were really read; a day without items keeps its earlier changes (holidays).
  - A subject that left the school is deleted only when nothing uses it after the plan (lessons, grades, tasks, exams, changes, absences).
  - A change the user made wins over the school's on that lesson and day while it exists: on a day from the border on the school's
    is removed (also when another device wrote it) and one not yet stored is not added; once the own change is removed, the school's
    comes in again (a school change tombstoned while the own one lived comes back; one the user deleted before or after stays
    deleted). On a past day nothing is removed: an own change and a school change already stored there both stay (the resolver
    replays them in order), and a late school change is not added while an own one is on its lesson and day; if the school moved
    it there from a coming day, the coming day's goes (the school no longer lists it there). The freed return also
    happens on a past day: an own change the user removed before the day passed, refreshed only after it, brings the school's
    change back (what a refresh on time would have done).
  - First sync (`previous == nil`) on a database that already has the entities (another device did it) updates nothing but missing ones.
    Known limit: when that device's answer is newer than the stored data, stored fields are not updated until the school changes them
    again (they cannot be told apart from the user's edits without a previous answer).
- **An empty or much smaller answer never wipes data:** for lessons, grades, tasks and exams alike, fewer than half of the previous items
  left or more than half of them gone (counted inside the range read) is `suspiciousAnswer` — for tasks and exams only from 5 items,
  for grades from 3 (small lists change a lot by themselves); a timetable without any lessons is `noLessons`. The user must confirm.
- **A second phone or a reinstall** (no saved snapshot, the timetable is already there through sync): EduPage keys come from content,
  so they match by themselves. Calendar feeds pass `database:` to `ICSSchoolCalendar.snapshot`, which recognises the stored lessons by
  hashing their candidate external IDs (slot, "ab", first date = the start or up to 8 turns before or after it, "#n", "|again"; only
  stored lessons in a slot of the file), so nothing is shown twice. The planner then gets `ICSSchoolCalendarResult.plannerPrevious`
  (the recognised lessons with the stored days and cycle) as `previous`, so the first sync of that phone is a refresh: runs the file now
  splits differently (the connect built them over the past too, the phone from today on) end yesterday or go instead of staying beside
  the new ones. EduPage passes its own last snapshot (`nil` on a new phone; its content keys match by themselves).
  A lesson whose room, building or time the user edited is not recognised; the feed's run is then added beside it. For this to work
  the scope must be the same on the other phone: **the calendar-link feature must derive its scope from the link itself** (e.g. SHA-256
  of the normalised address), not from a random value kept in the device-local connection file.
- Known behaviour, documented only: a lesson moved within its own day shows that day only at its new place; a subject the school renames
  becomes a new subject (the old one goes when nothing uses it); grades in a subject the user deleted stay deleted with it; two phones
  that apply the same removal on different days end the lesson at the later of the two dates.
- **External IDs come from content, never from a system's running numbers** when the system renumbers between versions (EduPage numbers
  classes, groups, lessons and cards anew in every timetable file: `*1`, `*2`, …): lesson = subject name, sorted group names, day, period,
  weeks, plus a counter for identical ones; subject = its name; scope = school + class name. The user's choice keeps names and is found
  again after every read. Checked 2026-12-31: the public viewer serves only the current version ("Timetable does not exists" for an older
  number), so two versions could not be compared; the `*N` IDs seen at the public schools show they are local to the file.
- Week cycles: `SchoolWeekCycle` counts on from a reference week, or follows the printed ISO week number (`isoWeekParityOffset`, policy
  strict: W53/2026 and W01/2027 are the same week). EduPage takes the week number when connecting across the year boundary shows it.
  On every refresh with the dated view it checks the week again; a school that turns out to be off keeps its cycle (past weeks never
  move) and gets `Selection.weekShift` (school week w = cycle week w − shift, checked over the real calendar with a three-week
  cycle across W53/2026): the lessons are placed in the shifted weeks from today on (the old ones end yesterday).
- EduPage groups are stored per division (key = the division's sorted group names; when another division of the class has the same
  names, plus "#" and the sorted subject names of its lessons, so the order in the answer never decides; divisions equal in both get
  "#2" by order: never asked again for good, but a school that swaps two such twins swaps the user's choice there, a known limit).
  Keys stored before 2027-01-01 for such divisions ("…#2") are not found again: the flow asks once. When a chosen group or its
  division is gone, the read fails with `groupsChanged` and the flow asks for the groups again.
- **Into your own timetable** (decided 2027-01-01): many universities publish no timetable in their system, so the student
  already has one in Tabula, typed or from a photo. Grades, homework and exams then go into that timetable, not into a second, empty
  one (`SchoolSyncPlanner.plan(…, into:matches:)`, `DatabaseMutation.applySchoolSync(…, into:matches:)`). For the student:
  - Only an answer without a timetable and without changes may go there (`ownTimetable` otherwise); the timetable, its lessons,
    days, cycle, time structure and bells are never written.
  - Each of the school's subjects goes to one of the student's subjects: the one chosen or matched before (kept by the app with the
    connection: `plan.subjectMatches`), else the one the already imported grades and exams are on (so a second phone or a reinstall
    finds the same one through the derived item IDs, and renaming a subject or adding another of the same name changes nothing), else
    a new subject of the sync's own from an earlier refresh, else the one subject whose short name or name is the school's code
    ("Chémia (KX/CHE)"), else the one subject of the same name (case, accents, a trailing "(…)" and the short name ignored). Two
    candidates are no match.
  - The student's subject keeps its name, colour, teacher and everything else; the sync never changes or deletes it, not when its
    last school grade leaves and not when the connection is removed with its data.
  - **The one exception: credits** (STUDENT_TOOLS §7, owner request 2027-01-01). `SchoolSubject.credits` (`nil` = not read or blank, changes nothing;
    `keepingUnread` keeps the last answer's when a term or cell was not read) goes onto the subject it matches, the
    student's too: filled while the subject has none, updated while it still holds what the sync wrote (the credits in this device's
    `previous`); a value the student typed is never changed. Without credits in `previous` (a second phone, a reinstall, the first
    run after the update) the same number counts as the sync's, so only "earned" follows the school; another number stays.
    School subjects that go to one subject add up (earned when all are). The last answer counts where it was written (the kept match;
    for a match the student corrected just now, where its items are), so a corrected match moves the credits: the new subject gets
    them, the old one is cleared while it still holds what the sync wrote (two phones with different maps settle the same way). Subjects the sync makes get them at once. Into the own
    timetable a school subject with credits counts as used: without a match it gets a subject of its own also without grades
    or exams (enrolled, or completed without a letter), listed like any unmatched one ("Add as New"; "Skip" leaves it out), kept
    while the answer lists it (a blank credits cell changes nothing), deleted with Sign
    Out with Delete when nothing of the student's uses it, and made again on connecting again. One the sync deleted after Skip
    comes back only when the student picks "Add as New" for it (the derived ID in `matches`, the school ID in `corrected`);
    one the student deleted and did not pick again stays deleted. Saving "Add as New" as the pick of a deleted own subject does the same: it brings back the subject the sync made. A subject without credits, grades, homework or exams is still not made. MAIS carries the credited subjects of terms
    it did not read (RISKS #157); with every term read, a missing one goes. Sign Out with
    Delete clears them only while they still are what `previous` says; connecting again (also after Delete) fills them again.
    Only the two fields are written (the upsert stamps only those), never name, colour or anything else. The same rule runs
    for a connection with its own timetable (`plan(…, timetableID:)`), which EduPage never feeds credits into.
  - Without a match the subject is added (derived ID) and listed in `plan.unmatchedSubjects`, so the app can ask "Which of your
    subjects is this?". The answer goes into the same map; at the next refresh the grades move there and the added subject goes when
    nothing uses it. A subject the student deleted stays deleted, with its grades, and is not asked about again (it is not in
    `unmatchedSubjects`); nothing is ever moved onto a deleted subject.
  - Connecting again after Sign Out with Delete brings the grades, exams and made subjects back (`TabulaDatabase.forConnecting`): when no
    item is left as the school has it, the deleted rows count as not there. Else (Keep, another phone) what was deleted by hand stays deleted.
  - The app keeps a pick in `corrected` until a plan with it was really applied: a failed run must not undo it silently.
  - A removal deletes a school grade also when the student moved it to another subject (where an item sits is no edit); a changed value,
    notes or own text keep it.
  - A corrected match (the student picks another subject for a school subject that already had one) moves the grades, homework and
    exams still on the old subject to the new one (`movesFrom`), so a second phone finds the new one through the items too. Items the
    student moved one by one stay where they are. The move happens only in the run right after the pick: the app passes that school
    subject in `corrected`. In every other run a kept match that differs from the student's subject most of the stored items are on
    gives way to it, and `subjectMatches` returns that one; so two phones with different maps settle after one refresh and write
    nothing more (no B, C, B, C). Items still on a subject the sync made move to the match in every run, as before.
  - "None of mine": the choice may be the derived ID of the school subject (`SchoolSyncPlanner.id("subject", externalID, source:,
    scope:)`). Then the school subject keeps a subject of its own, made when missing, and that choice is kept in `subjectMatches`.
  - One connection, one timetable: when live grades, exams or homework of this connection, or a subject it made that this run
    would use, are in another **live** timetable, the plan throws `connectedElsewhere` (no references across timetables).
    `SchoolSyncPlanner.connectedTimetable(previous:current:database:)` names the live timetable holding most of them (then the
    smallest ID), so the app offers "keep syncing there" (`into:` that one), or removing the connection with its data and
    connecting again (`schoolSync.error.connectedElsewhere`). It is also what a second phone uses when its stored timetable was
    deleted (`timetableDeleted`). A subject the sync made that nothing uses any more is deleted, in whichever live timetable it is
    (after an undo of a timetable deletion, say). A "move to another timetable" step is not built.
  - Rows left in a **deleted** timetable do not count. `TimetableManagement.deleteMutation` deletes its subjects and grades and
    leaves the homework and exams without a timetable (and without a subject that was the timetable's): connecting into another
    timetable makes the grades again under the same IDs, with the school's values (also for a grade the student had edited or
    deleted before the timetable went), and takes this connection's homework and exams over: they get the new timetable and the
    matched live subject, and keep the student's notes, topics, reminders and the rest. Items of the student's own without a
    timetable are not touched (only the connection's derived IDs are looked at).
  - Removing the connection with its data applies an empty snapshot (no subjects, grades, homework or exams) with
    `confirmed: true` (the student asked for it; without it the empty answer is a suspicious one and asks first). It is never
    refused with `connectedElsewhere`: the items go by ID in whichever live timetable they are, and so do the subjects the sync
    made there when nothing uses them. Where an item sits is not an edit then: an item counts as touched (and stays) only for its
    other fields, so a grade the student only moved to another subject goes too. Touched homework and exams stay, and still
    belong to the connection: connecting again into another timetable then throws `connectedElsewhere` until the student deletes
    them or keeps syncing where they are (RISKS #146).
  - Deleting, tombstones, touched items, `keepingUnread`, suspicious answers and a second phone work as for every other sync.
- Applying is one `DatabaseMutation` (one undo, validated). A backup is written before the first sync into an existing timetable.

## 3. EduPage without sign-in (V: three public schools, one of them a university faculty)
Host `https://<school>.edupage.org`. School input: "myschool", "myschool.edupage.org" or any address on that host → subdomain
`[a-z0-9-]{1,63}`; a school's own website is looked up (§3a); anything else is refused before a request. Not EduPage's own names
(`EduPageSchool.isServiceName`: `www`, `portal`, `help`, `login…`, `static…`, `cloud-…`, …).
1. `GET /timetable/` → cookie `PHPSESSID`. An unknown name answers 404 (wildcard DNS), a redirect elsewhere → `schoolNotFound`;
   a private school may redirect to `/login/` on its own host (followed; its list then says `asklogin`).
2. `POST /timetable/server/ttviewer.js?__func=getTTViewerData`, JSON `{"__args":[null,<school year>],"__gsh":"00000000"}` →
   `r.regular.timetables[]` (`tt_num`, `year`, `text`, `datefrom`, `hidden`), `r.regular.default_num`, `r.current.allow`, `r.asklogin`.
   **Private** = `asklogin == true` and no timetables. **Nothing published** = no visible timetable and no `asklogin`.
   Pick `default_num` when it is in the list, else the visible one with the latest `datefrom` ≤ today, else the next one.
3. `POST /timetable/server/regulartt.js?__func=regularttGetData`, args `[null,"<tt_num>"]` → `r.dbiAccessorRes.tables[]` with `data_rows`:
   `periods`, `days`, `weeks`, `terms`, `classes`, `groups`, `divisions`, `subjects`, `teachers`, `classrooms`, `lessons`, `cards`.
4. `POST /timetable/server/currenttt.js?__func=curentttGetData`, args `[null,{"year":Y,"datefrom":"…","dateto":"…","table":"classes","id":"<class>",
   "showColors":true,"showIgroupsInClasses":false,"showOrig":true}]`, only when `current.allow`. One call = one week of dated items
   (`date`, `uniperiod`, `starttime`, `endtime`, `subjectid`, `groupnames`, `teacherids`, `classroomids`, `changed`; other `type`s such as `event`).
Mapping: card = lesson at `period`, `days` mask ("01000" → Tuesday), `weeks` mask → cycle weeks, `durationperiods` → span. Period key =
order in `periods`, label = `name`. `studentids` are never decoded or stored. Teachers have only a short name here. Unplaced cards (empty `days` or
`period`) are left out and counted. More than one term → the half-year of the date (February–July = the second), the user may pick one.
- **Groups:** a class has divisions; for each division with more than one group the user picks a group or "None". Lessons for the whole class are always in.
- **Weeks A/B:** which date is A is found by comparing the dated week with the base; if that is not clear, ask as the photo import does.
- **Changes:** for today … +13 days, dated items of the class and chosen groups against the base lessons:
  same place in the day and another subject, teacher or room → `modifyLesson`; missing → `cancelLesson`; extra → `addLesson`. A day with no items at
  all is left alone (not published, or a holiday) unless an `event` item covers it. Overrides made by hand win on their lesson and day.

## 3a. Schools with their own website (owner feedback 2027-01-01)
Some schools run EduPage under their own domain: `https://<name>.edupage.org/` redirects to `https://www.<school>.sk/`, while
`/timetable/`, the RPC calls and `/login/` on the EduPage name answer as usual (checked read-only 2027-01-01 at one such school:
`/` → 302 to the school's site, `/timetable/` → 200, the list → 200 published, `/login/` → 200). Unknown names answer 404 (EduPage
has wildcard DNS). **No request of ours uses `/`**, so such a school connects and refreshes like any other.
- The field takes whatever the pupil knows: the EduPage name, the EduPage address, or the school's website with or without `www`
  and path (no fixed ".edupage.org" beside it). A website is looked up (`EduPageSiteLookup`, TimetableUI):
  1. the label before the top-level domain (generic `edu`, `gov`, `ac`, `co`, `com`, `org`, `net`, `sch`… skipped; at most two):
     GET `https://<label>.edupage.org/` without following; a redirect to the typed host (www ignored) confirms it;
  2. else one GET of the website's home page (at most 3 redirects, https, only within the typed domain with or without `www`; a
     redirect to `<name>.edupage.org` is not followed, it names the school), every `<name>.edupage.org` in it (EduPage's service
     names skipped: `EduPageSchool.isServiceName`; one linear pass, at most 200 hits and 10 names); each confirmed like 1, or
     taken when it is the only one, and then its row says "Found on the school's website; check that it is your school".
  One or several found: "Your School on EduPage" with the address(es); nothing goes there before the user's tap. None: ask the
  school for its EduPage name, or import a photo.
- **Safety (the one exception to S2/S4):** only on the user's tap; https; GET; no cookies, session or password; 15 s a request and
  30 s in all; 2 MB; at most 3 redirects, within the typed domain; no IP address, localhost, `.local`/`.lan`/`.internal`, port or user; the page is only searched for the name, nothing is
  kept. Session, password and every timetable request go only to `<name>.edupage.org`, as before. International (non-ASCII) host
  names are not looked up (shortcut, RISKS #138): the pupil is asked for the EduPage name.

## 4. EduPage with sign-in (C)
- `POST /login/mauth` (form: `m` name, `h` password, `edupage`, `fromEdupage`, `mobileLogin=1`, `ajheslo=1`, `hasujheslo=1`, `ajportal=1`, `ajportallogin=1`,
  `version=2020.0.18`, empty `plgc device_name device_id device_key os murl edid`) → `users[]`: `userid`, `edupage`, `esid`, `typ`, `firstname`,
  `lastname`, `need2fa`. No users → wrong name (`needEdupage`) or password. `esid` is the `PHPSESSID` for that school.
- Second factor: web login (`/login/?cmd=MainLogin&akcia=getToken`, then `akcia=login`, form field `rpcparams` = JSON), `GET /login/twofactor`
  (`var props = {…};` → `deviceNames`, `email`), then poll `?akcia=checkIfConfirmed` every 3 s (max 5 min) or `?akcia=sendEmail` + typed code, then
  `akcia=login` with `t2fasec`, `2fNoSave=y`, `2fform=1`. Answers may be `eqz:` + base64. A CAPTCHA request → "Sign in once at your school's EduPage
  page, then try again".
- Several schools or children: the user picks. A parent account selects the child with `GET /login/switchchild?studentid=` (answer starts with `OK`) before
  every read, and the answer's `studentid` is checked: another child's data is never stored.
  **Built (2027-01-01, SS-3):** where a parent account's child IDs come from is not known without a real account, so a parent account
  (`typ` "Rodic…") gets the timetable only; grades, homework and tests are switched off with a note, and `switchchild` is never sent.
  A pupil's own pages are not checked against a `studentid` (they may not carry one).
- **Private timetable:** the calls of §3 with the session cookie. If they still say `asklogin`, say so honestly.
- **Grades:** `GET /znamky/?barNoSkin=1&nadobdobie=P1` and `P2` → JSON argument of `znamkyStudentViewer(`: `vsetkyZnamky[]` (`znamkaid`, `data`, `datum`, `predmetid`,
  `udalostid`, `provider`) joined with `vsetkyUdalosti[provider][udalostid]` (`p_meno`, `p_typ_udalosti`, `p_vaha`, `p_vaha_body`, `PredmetID`). Weight = `p_vaha`/20.
  Type 1 = mark: plain numbers and decimals ("1", "1,5", also with a comment after a space); "2-", words and symbols count as "not a number".
  Types 2 and 3 = points or percent (libraries disagree which is which): value and maximum decide. Points with a maximum → percent, but only in subjects without marks, because one average cannot mix scales. What was left
  out is counted and shown.
- **Homework, tests, projects:** `GET /exam/?datefrom=&dateto=` → argument of `homeworklist(`: `homeworks[]` (`homeworkid`, `typ`, `name`, `details`, `dateto`, `datefrom`,
  `predmetid`, `predmet_meno`, `stav` "d" = deleted). `hw`, `etesthw` → homework; `pexam`, `projekt` → assignment; `exam`, `bexam`, `sexam`, `oexam`, `rexam`, `testing`, `test`,
  `etest`, `etestprint` → exam; the part after `|` decides first; lessons and unknown types are left out. No due date → task without one.
- Absences: later (only day totals are known, Tabula needs lessons).
- JSON in pages is cut out by balanced brackets outside strings, never by searching for `);`.
- A dead session: redirect to `/login/` or the body `notlogged`.

## 5. Privacy and safety
- The phone talks only to `https://<school>.edupage.org`, except the one-time lookup from a school's own website (§3a). Nothing goes
  to a server of ours. Redirects to another host are refused; one to
  the same host is followed as a GET without body, at most twice (`EduPageClient`). Cookies live per connection in memory; only the
  session goes to the Keychain. Live check 2027-01-01 (3 read-only requests to a public school): `/timetable/` answers 200 without a
  redirect and sets a host-only `PHPSESSID` (`secure; HttpOnly`); the list and a timetable (≈ 0.7 MB) answer 200 in the §3 shapes.
- Session and, with "Stay signed in" (**off by default**, visible; the password is stored only when the user turns it on), name and password
  in the Keychain, `kSecAttrAccessibleWhenUnlockedThisDeviceOnly`, not synced (a locked phone skips the refresh). Never in the database,
  backups, logs, screenshots or crash texts: in code they are `EduPageSecret` (not `Codable`, not `Hashable`, prints "•••"); `EduPageAccount`
  carries no session, and `EduPageRequest` prints without its body. Sign Out deletes them and the session, and asks whether to keep the
  imported data. "Delete" (Sign Out or Disconnect) also removes the saved snapshot; the backup written before "Replace" is the user's own timetable and stays (CALENDAR_LINKS §7); items the user
  made stay.
- Grades, homework and tests that a school removes are deleted with their text cleared (title, notes, topics), so the tombstone keeps no
  results text; no schema change. Lessons, subjects and changes keep their tombstone fields as every other delete does.
- The connection (school, class, groups, account name, last snapshot, last refresh) is a file on the device, excluded from backup. Another device
  shows the synced timetable without being connected.
- Requests one at a time, 15 s, 8 MB, at least 30 minutes between automatic refreshes. **Built:** as calendar links (CALENDAR_LINKS §3): when
  the app opens and the last success is over 6 hours old, Refresh Now and pull, and the existing `BGAppRefreshTask` (skipped while locked);
  1 h / 3 h after failures; after three failures in a row, or a problem only the user can fix (signed out, groups changed, school went
  private, nothing published, timetable deleted), automatic refresh stops and Settings says why.
- A dead session with "Stay signed in": at most one new sign-in with the saved name and password per ended session, never with a second
  factor; a refused password is deleted and no further automatic sign-in happens until the user signs in (S5). The same stop after a
  sign-in that brought no working session (a second factor, an unknown account, a fresh session dead on a page): the published
  timetable goes on with "sign in for grades", the password is not sent again by itself. A session whose Keychain item is gone
  (phone unlocked) is taken as an ended one.
- Sign Out with Keep: the grades, homework and tests that stay are the user's own from then on (the snapshot forgets them). Change
  Class retires only the parts the new connection reads; grades it does not read (not signed in, a parent account, a part off) stay.
- Remove Connection: the secrets go at once, offline too; the data (with Delete) next; the file last, so a refused delete can be tried again.
- **Delete (Remove or Sign Out with Delete; EduPage, calendar links, MAIS — `DatabaseMutation.deleteSchoolData`; decided
  2027-01-01, it follows the app's text "What you added yourself stays"):**
  - A school lesson nobody touched goes completely, its past weeks too, also lessons an older answer brought that `previous` no
    longer knows (a school's item is known by its derived ID, `SchoolSyncPlanner.id`, UUID version 8; the app's own are random).
  - A school lesson with something of the user's on it (a note, a bring list, the user's own change, move or cancellation on a day)
    follows the §2 rule for a lesson the school removes: it ends yesterday, so its past with the notes stays and nothing stays in
    the coming weeks; if it has not started yet, it goes. Its past (the school's past changes on it, the user's past changes)
    stays as it was; **the user's own changes on a future day of a lesson that ends go with it** (decided 2027-01-01, both apps).
    Homework, exams, absences, the user's own lessons and touched grades stay as specified.
  - The database must reach the disk: if it cannot be saved (full storage), the connection stays and "could not save the
    deletion" is shown, so Delete can be tried again.
  - **Connecting again** to the same source after Delete brings the lessons back (from today), also when touched, ended lessons are
    still there: **everything comes back only when no school lesson of this source is left that is untouched or still running**
    (decided 2027-01-01, both apps; `SchoolSnapshot.previousForConnecting`). What the user changed and kept (a grade with another
    weight, a subject) is taken as known and not written over. A second device attaching to a connected timetable, Remove with
    Keep and then connecting again, and every refresh never bring back a single lesson the user deleted; for calendar links the
    reader on a phone without the link counts the deleted lessons as there (`TabulaDatabase.forReader`).
- S5, whatever follows the one automatic sign-in travels with the error (`EduPageRefresh.FailedAfterSignIn`: fresh session,
  refused, stop) and is recorded also in the background: a fresh session is kept (a failed read after it costs no second login);
  a sign-in without an answer, a refusal (the password is deleted), a second factor or a fresh session the Keychain refuses stop
  the automatic sign-in until the user signs in by hand. `lastAttempt` is written to the file before the sign-in, so a process
  killed between the login and storing its session costs one login per 6 hours, not one per wake-up.
- Connect decisions (`EduPageConnection.connected`): a sign-in in the sheet without "Stay signed in" deletes an older saved name and
  password; a failed Add keeps the login and the choice for the next try; Change Class and Choose Groups (no new sign-in) keep the
  account, the saved login and the stop of the automatic sign-in, also when the session cannot be read (locked Keychain, missing item).
- The sign-in always goes to exactly the school the page shows: typing another school forgets the one opened before.
- Second factor: when EduPage asks to wait before it sends the e-mail code, the page keeps waiting for the confirmation in the EduPage app.
- Apply Anyway applies only the answer it was asked about; a newer answer's own question stays (same on Android).

## 6. Screens (HIG, Dynamic Type, VoiceOver, 12 languages)
1. Import Timetable gets a section "School system" with "EduPage" (every import entry; **not in onboarding**: the sync writes into an
   existing database, as calendar links do).
2. **School:** one field (EduPage name, address or the school's website; no fixed ending), one short line under it, the lookup
   result directly below (keyboard closes, VoiceOver announces it), Continue (takes the one found school; off while several wait for
   a tap or none was found). Errors: not found, offline. **No country picker** (owner feedback 2027-01-01: a choice must change
   something; EduPage addresses are the same in Slovakia and Czechia): the countries, where to find the address, what is opened and
   "not affiliated" are behind a "How It Works" row at the end. No example address is ever shown as a link (texts with one are
   rendered verbatim).
3. **Published:** class list with search → groups (only when there are any; week A question when needed) → preview with counts → Add as New or into the current
   timetable. **Built:** the preview itself offers "Also Get Grades and Homework" (Beta) before adding, instead of a question after it.
   **Private:** "Your school shows its timetable only to signed-in users." with Sign In and "Import a Photo Instead".
   **Nothing published:** the same without Sign In as the main choice.
4. **Sign in:** name or e-mail, password (`.username`, `.password`), Stay signed in, one line on where the data goes. Second factor page. School/child picker.
   What to get: Timetable, Changes, Grades, Homework, Tests and exams.
5. Settings › School Connection › EduPage: school, class, groups, account, what is synced (switches), last refresh, Refresh Now (and pull),
   Sign In / Sign Out (Keep or Delete grades and homework), Choose Groups, Change Class, Remove Connection (Keep or Delete the data).
6. A suspicious answer asks before applying (the calendar links' alert). **Not built:** a quiet notice in the timetable and a marker on
   lessons from the school: the timetable design has no place for them yet (no redesign in this step).
7. Everything behind the sign-in carries a "Beta" badge (SS-2). The sign-in and second-factor pages are covered in the app switcher (S21).

## 5a. Security requirements for EduPage (research `privacy/SECURITY_REQUIREMENTS.md`, state 2027-01-01)
| # | State | How (code; test) |
|---|---|---|
| S1 | met | `EduPageURLSessionWire`: system certificate checks, no trust code, no pinning; validate bans ATS/cleartext exceptions and trust or web-view script code |
| S2 | met, one exception | `EduPageSchool.owns` before every request and every redirect target (`EduPageClient`); `redirectsGoOnlyToTheSchoolsOwnHost`. Exception: the lookup from a school's own website (§3a) |
| S3 | met, limit | the system follows no redirect; the client follows only to the school's own host, as GET without body, at most twice (RISKS #135) |
| S4 | met, one exception | only `EduPageRequest` builders reach the wire, except the lookup's plain GETs (§3a); validate: only `EduPageURLSessionWire` and the DEBUG fixture implement `EduPageWire` |
| S5 | met | one operation at a time (`EduPageSync.exclusively`, the connect sheet too), 250 ms between requests, 15 s / 30 s, 8 MB; one automatic sign-in per ended session, none after a refusal or a sign-in without a working session; `deadSessionSignsInAtMostOnce`, `failedAutoSignInIsNotRepeated`, `wrongPasswordSendsOneRequestAndForgetsIt` |
| S6 | met | `URLSessionConfiguration.tabula`; cookies per `EduPageClient`, in memory; `cookiesStayWithTheirClientAndGoOnlyToTheSchool` |
| S7 | n/a | no web view for EduPage |
| S8 | n/a | USOS |
| S9 | met (device check open) | Keychain `WhenUnlockedThisDeviceOnly`, not synchronised, no access group (`EduPageStore`) |
| S10 | met | name and password only with "Stay signed in" (off by default; Settings can turn it off, which deletes them); without it the password goes right after the sign-in; `passwordGoesAfterUse`, `keptLogin` |
| S11 | met | no connection file at launch → every Keychain item of the service goes (`FileAtLaunch`) |
| S12 | met | `EduPageSecret`; `EduPageWireRequest` prints without query and body; canary tests |
| S13 | met (device check open) | fixed keys tested; complete protection, excluded from backup |
| S14 | n/a | calendar links |
| S15 | met | only `SchoolSnapshot`; `students`/`studentids` never decoded; parent accounts timetable only (SS-3) |
| S16 | met | nothing in the EduPage code logs; error texts carry no data |
| S17 | met | no dependency added |
| S18 | met | no connection data in database, backups, exports; IDs only derived. Imported grades are ordinary data: in iCloud sync and backups like the user's own |
| S19 | n/a | Android |
| S20 | n/a | iCloud |
| S21 | met (device check open) | secure field with `.password`; sign-in and second-factor pages covered when the scene is not active |
| S22 | met | Sign Out and Remove delete the secrets at once, offline too, and cancel a running operation |
| S23 | met | Keep or Delete; Delete clears grade and homework texts (planner) and removes the snapshot; the backup before Replace stays (CALENDAR_LINKS §7) |
| S24, S25 | n/a | Tabula API |

## 7. Tests
Fixtures from public answers are cut down and **anonymised** (no real teacher names, person IDs or school names; the repo is public); signed-in ones are written by hand from the shapes in §4.
Core: school input, every decoder on damaged, missing, wrong-type and hostile data, groups, weeks, spans, changes, planner (property: applying a snapshot twice
changes nothing; user edits survive; nothing the user made is deleted), grades, homework, bracket cutter. App: transport refuses other hosts.
Live check by hand only: `Tools/edupage-check` prints counts for a public school; never in CI.

## 8. Open for the owner
| # | Question | Built as |
|---|---|---|
| SS-1 | Points and marks in one subject | points are left out there and counted; a real solution needs a `scale` field in `Grade` |
| SS-3 | Parent accounts: where do the child IDs for `switchchild` come from? | timetable only for parents; needs one real parent answer (volunteer list part D) |
| SS-2 | No EduPage account to test sign-in | sign-in ships marked "Beta" until a volunteer pupil has run `docs/checklists/EDUPAGE_VOLUNTEER_TEST.md` |
