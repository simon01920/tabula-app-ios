# SCHOOL_SYNC_ROZKLAD: public dated timetables of Ukrainian universities on ПС-Розклад (core)

Base and rules: `SCHOOL_SYNC.md` (§2 sync base, §5 privacy). Research: `school_timetable-research/ua.md` (outside the repo).
State 2027-01-02: core (`TimetableCore/Rozklad/`) and the iPhone layer (§4a), Linux-tested with invented fixtures (university
"Прикладний університет", host `dekanat.example`). Nothing here has run on a phone or against a real server: the shapes come from
public answers of 18 servers saved on 2026-12-31. Android copies the core (§8); its app layer is not built.

## 1. What is read, and from where
ПС-Розклад (ПП «Політек-СОФТ», "250+ colleges and universities" by its own account) has a documented public export on every server:
`https://<host>[:port]/cgi-bin/timetable_export.cgi`. No sign-in. GET only, `Accept: application/json`.

| Read | Query (built by the core, in this order) |
|---|---|
| Group list | `req_type=obj_list&req_mode=group&show_ID=yes&req_format=json&coding_mode=UTF8` |
| Lessons of one group | `req_type=rozklad&req_mode=group&OBJ_ID=<id>&ros_text=separated&begin_date=dd.mm.yyyy&end_date=dd.mm.yyyy&req_format=json&coding_mode=UTF8` |

- Everything is wrapped in `{"psrozklad_export": {…, "code": "…"}}`. Group list: `departments[] {name, objects[] {name, ID}}`.
  Lessons: `roz_items[]` with `object` (the group), `date`, `lesson_number`, `lesson_time` ("08:30-09:50"), `half` ("1 півпара"),
  `teacher`, `teachers_add`, `room`, `group` (subgroup, stream or elective text), `title`, `type` ("Л", "Лаб", "ПрС" …),
  `replacement`, `reservation`, `online`, `comment4link`, `link`.
- Never read: `comment`, `comment4link` (meeting IDs and passcodes), `online`, `lesson_name`. Teacher and room modes, free rooms,
  `dep_name` (whole faculty, one day) and `show_empty` are not used.
- **IDs are negative numbers at every server seen** ("-3722", 12 496 of 12 496 rows). `RozkladRequest.isGroupID` = an optional "-"
  and 1…12 digits (the brief said digits only; without the sign no group could be asked).
- **Codes** (from the vendor's own parameter page): 0 fine; -4 nothing found (for lessons: an empty answer, never "delete"; for the
  group list: `notPublished`); -1, -2, -3 not in the database / being prepared = `notReady`; -5, -7, -8, -100, -200 maintenance or
  overload = `busy`; -90 object not found = `groupNotFound`; -6, -60, -70, -80 and anything else = `unreadable` (our request or the
  server changed).
- **Encoding**: every saved JSON answer was UTF-8, the vendor's parameter page is windows-1251 and another Ukrainian system answered
  in windows-1251. Bytes that are valid UTF-8 are read as UTF-8 (a UTF-8 BOM is dropped), all others as windows-1251; no
  Content-Type header switches it (the core does not take one; checklist A5 asks what servers send). The table is written out in
  the core (Foundation's legacy encodings are not all on Linux). Raw control characters become
  spaces (a line break inside a title is invalid JSON). Numbers, Booleans and `null` where a string is expected are read as text.

## 2. Requests and ranges
- `RozkladUniversity(address:)`: what the user typed or copied ("dekanat.example", a link to the HTML timetable or to the export);
  only **host and port** are kept, the path is always the export's. https only (http = `notSecure`); host rules as Bakaláři
  (`BakalariSchool.isPublicHost`: no localhost, local-network names, private, loopback or link-local IPv4, leading-zero octets, IPv6
  literals); no user or password. A stored one is checked again and must read back unchanged.
- `RozkladRequest.groupList(_:)`, `RozkladRequest.lessons(_:groupID:range:)`: the only requests. A group ID that is not an ID is
  `groupNotFound`; dates come from `LocalDate`; a range over 42 days is cut to its first 42 (`RozkladRequest.range` is what was asked).
- `defaultRange(today:)` = today − 7 … today + 34 (last week and the next five, 42 days: one request). `today(at:)` is today in
  Europe/Kyiv (`RozkladRequest.timeZone`, "Europe/Kiev" on old zone data), whatever the phone's zone.
- `outcome(status:location:)`: 2xx answer; a redirect only to the same export on the same host and port **with the identical query**
  (the same parameters and values, in any order; `.redirect`, follow at most twice as a GET), so a redirect cannot change the group
  or the dates; to http = `notSecure`; anything else = `moved`; 401, 403, 404, 410 = `notPublished`; 408, 429, 5xx = `unreachable`.

## 3. Into a SchoolSnapshot
- `source` "psrozklad", `scope` = `host[:port]|group:<ID>`. The ID, not the name: a rename the user confirms keeps the timetable.
- **Dated lessons, not weekly repeats**: each row is one `SchoolLesson` with `validity` = its date … its date, `weekday` = the date's
  weekday, at its own times; `periods` empty (a free-form timetable), no week cycle, `timetable.range` = the range asked. No schema
  change was needed. The external ID is date | pair number (or times) | half | subject | kind | subgroup text, plus "#2"… for rows
  that differ only in teacher or room, **numbered by their place in the answer**, so a substitution on one of them never swaps the
  two; a substitution or a room change updates the lesson (the user's notes stay). Returned in the other order, two such rows swap
  teacher and room, and a note moves with its place (RISKS #177). A lesson moved to another pair or date gets a
  new ID; the shared rule "exactly one left and one came with the same subject, groups and type" takes its notes along.
- Fields: subject = `title`, else `reservation` ("Практика" comes without a title); kind = `type` mapped to lecture (Л, Лк), lab
  (Лаб, Лб), tutorial (Пр, Пз, ПрС), seminar (Сем), else a word the import knows, else **kept as the server's text**
  (`LessonType` is open: "Екз", "ІЗн"); teacher = `teacher` + `teachers_add`; subgroup text = `SchoolLesson.groups`.
- `replacement`: "…відмінено!" = cancelled: **the lesson stays**, with a `SchoolChange` `.cancel` on its date (as EduPage and
  Bakaláři show a cancelled lesson), so the user's notes stay and it shows as cancelled; taken back, the change goes. "Заміна! X
  замість: Y" = teacher X; "перенесено у іншу аудиторію R!" = room R. Other texts change nothing. `changes.range` = the asked dates.
  On a refresh, changes dated before today are dropped from both the answer and the stored snapshot before planning (the shared
  planner does not freeze the past for changes, and the answer still holds last week's): a past cancellation is neither added
  again nor removed, so one the user removed stays removed. A first connect writes them.
- **No time** (`00:00-00:00`, empty, end not after start): a whole-pair lesson takes the time that **the same date** gives its pair
  number in timed whole-pair lessons, when there is exactly one such time (ПС-Розклад sends no bell table); counted
  (`LeftOut.borrowedTimes`, notice `rozklad.notice.borrowedTimes`). Another date's time is never taken; half pairs neither give nor
  take; a row whose own times are no lesson ("23:00-01:00" across midnight, an end before the start) never takes one and is left
  out and counted. Otherwise the lesson is left out and counted
  (`LeftOut.noTime`, notice `rozklad.notice.noTime`): the snapshot has no all-day lesson. One saved server sent 00:00 for every
  lesson: the user sees no lesson and the notice.
- **Rows outside the asked dates** (a server that ignores `begin_date`/`end_date`): not read, counted in `LeftOut.outsideRange`, no
  notice. Rows without a subject or readable date: `LeftOut.unreadable`, notice `rozklad.notice.leftOut`.
- **Online link, stored since 2027-01-02** (owner's approval of `Lesson.link`): `RozkladLesson.link` keeps only what
  `OnlineLessonLink.validated` accepts (absolute https, printable ASCII, ≤ 500 bytes, a host, no user info; the server text is
  trimmed first), the snapshot carries it as `SchoolLesson.link`, and the shared planner writes it to `Lesson.link` (SCHOOL_SYNC §2),
  never into the student's notes. The core never opens or fetches it; the lesson detail shows its host and opens it on a tap. The
  meeting code in `comment4link` is still never read. Not part of the external ID (a new link is a changed lesson, not a new one).
- Subgroups and electives: `RozkladTimetable.groupTexts` lists the texts; `Selection.hiddenGroups` leaves the user's other ones out.
- **Weeks not asked for**: lessons of the stored snapshot from today on that lie outside `range` are copied into the new one, so a
  shorter request never deletes them; the planner's window rule deletes nothing outside `range` either.
- **The past is frozen by the shared planner**: the entry point hands it the stored snapshot as it is; lessons dated before today
  take no part in a refresh, and a past change already stored is never rewritten, removed or brought back (SCHOOL_SYNC §2), so
  yesterday's lessons never count as removed or pass their notes on, and a past cancellation the user removed stays removed. (Until
  2027-01-02 this connector filtered both sides by hand, `plannerPrevious`; removed, its tests are the proof.)
- **Group renamed or gone**: every answer names its group (`object`); another name (ignoring case) = `groupRenamed`, code -90 =
  `groupNotFound`. Nothing is written; the app asks (show the new name, or the group list) and never switches by itself. Rows
  naming two groups = `unreadable`.
- **Empty answer** (-4, or an empty list): a timetable without lessons inside `range`.
  - **Holidays**: when neither the stored snapshot (without its past) nor the answer has a lesson from today on, nothing is written
    and no question is asked: `Sync.noLessonsInPeriod`, status `rozklad.status.noLessons` ("No lessons in this period …"); automatic
    refresh goes on, and lessons that come back are written as usual. An answer with only last week's lessons is the same.
  - Otherwise the planner's shared rule stops: `suspiciousAnswer` when stored lessons from today on are gone (term time, or a holiday
    that starts within the asked weeks): the user sees
  `schoolSync.error.suspiciousAnswer` ("Less than half of what the school sent last time is still in its answer, so nothing was
  changed …") and the connector's "apply anyway" choice (the app layer adds a `rozklad.suspicious.*` title like the other
  connectors); nothing changes until the user applies (`confirmed: true`). Half of the lessons gone is the same question.
  - A first connect without lessons is `noLessons` ("… has no lessons. Check that you chose the right class, or apply it anyway."),
    the only time an empty answer asks without stored lessons.
- Time zone: dates and wall-clock times are stored as the server gives them; `CalendarContext(timeZone: Europe/Kyiv)` resolves them
  (tested: 08:30 is 06:30 UTC before and 05:30 UTC after the last Sunday of March; across the year end; a lesson at 03:30 on
  28 March 2027, a time that does not exist, starts at 04:30 summer time by the calendar's rule). Today is Kyiv's day: at 23:59
  Kyiv time a change to today's lesson is written, at 00:01 that lesson is past, whatever zone the phone is in.

## 4. API for the app layer
**The app layer uses only the entry point in step 2 to plan**; `RozkladTimetable.snapshot` is internal, and
`SchoolSyncPlanner.plan` is never called for this connector directly.
1. `RozkladUniversity(address:)` (typed) → `RozkladRequest.groupList` → `RozkladGroup.list(answer:)` → `RozkladGroup.search(_:text:)`
   → `RozkladTimetable.Selection(group)`.
2. `let request = RozkladRequest.lessons(university, groupID:, range: .defaultRange(today: .today(at: now)))` → `RozkladLessons(answer:
   RozkladAnswer(body:))` → `RozkladTimetable.groupTexts` (hide choice) →
   `RozkladTimetable.plan(stored:, answer:, request:, selection:, now:, database:, timetableID:, confirmed:)` → `Sync`: `plan` to
   apply, `snapshot` to store (with the `Selection` and the `RozkladUniversity`), `leftOut.texts` for the preview, `today`, and
   `noLessonsInPeriod` for the status. It counts today once, in Kyiv, for both the stored snapshot it hands the planner and the
   planner, and takes the dates from the request. Throws `RozkladError.groupRenamed` (ask), the planner's `SchoolSyncError`
   (`suspiciousAnswer`, `noLessons`: ask, then call again with `confirmed: true`), `unreadable` for a request without dates, or
   `Misuse.requestDoesNotMatch` (a programming error, nothing written) when the request was not built for `selection.groupID` and
   the stored snapshot's university and group. **`stored` must be the snapshot freshly loaded from the store right before the call**
   (the one saved after the last applied plan), never a copy kept in memory across refreshes or from before a failed save.
Every answer goes through `request.outcome(status:location:)`. A TLS failure is `.certificate` (system trust only). Transport
limits: one request at a time, 15 s, 4 MB (`RozkladAnswer.maxBytes`), at most a few refreshes a day (research: load on request,
cache), nothing logged. **The core cannot see what a DNS name resolves to: the transport must refuse a connection whose resolved
address is private, loopback or link-local.** `RozkladTimetable.notAffiliatedKey` is shown once.

## 4a. The iPhone layer (built 2027-01-02, not yet run on a device)
**Transport** (`App/.../RozkladURLSessionWire.swift` over the shared `App/.../PublicHTTPSGet.swift`; rules in
`TimetableUI/.../RozkladClient.swift`, Linux-tested):
- The wire protocol takes only a `RozkladRequest` (no URL parameter); validate's S4 check allows exactly the URLSession wire and the
  DEBUG fixture, and the shared GET (which takes a URL) may be called only by the Bakaláři and ПС-Розклад wires.
- GET with the request's headers, ephemeral session, no cookie store, no URL cache, `User-Agent: Tabula`, nothing else identifying;
  15 s without data, 30 s in all; receiving stops at `RozkladAnswer.maxBytes` (4 MB) and the client refuses a larger body again.
  One request at a time (callers await each; the sync runs one operation at a time, the connect sheet's steps included). Nothing
  logged; errors carry no data.
- No redirect is followed by the system. `RozkladClient` checks `owns` before every request and follows a 3xx only when `outcome`
  says `.redirect`, as the GET `RozkladRequest.following(_:)` builds (core; the same export, server and parameters), at most twice.
- TLS: the system's trust only; certificate and secure-connection failures are `.certificate`.
- Resolved addresses (shared with Bakaláři, `PublicAddress`, tested): before each request the host is resolved (getaddrinfo, at most
  5 s); a failed, empty or late lookup sends nothing (`unreachable`); any private, loopback, link-local, CGNAT, multicast, reserved
  or 192.0.0.0/24 IPv4, IPv6 loopback, link-local, site-local, unique-local, multicast or local-use NAT64 (64:ff9b:1::/48)
  address, or such an IPv4 inside IPv6 (mapped, compatible, NAT64 64:ff9b::/96) refuses the request as `invalidAddress`.
  **Not covered**: DNS rebinding between the lookup and URLSession's own lookup; a system proxy or VPN resolves on its side.

**Connect** (`RozkladConnecting`, sheet `RozkladConnectView`): the university's address, typed or pasted (help text: copy it from
the timetable page in Safari) → the group list (search ignoring case and accents, every word; at most 100 rows drawn, a footer
says only the first 100 are shown; 20 000 groups are never drawn at once) → subgroups, streams and electives to hide, one switch each, only when
the answer has any (the same group chosen again keeps what was hidden) → preview: lessons from today on per date, cancelled
lessons, the notices (`leftOut.texts`: no time, borrowed times, unreadable rows), "has no lessons" on a first connect (`noLessons`:
Add applies anyway), subjects → Add as New / Replace (backup first, `DatabaseMutation.connecting`, shared with Bakaláři). No
public export, http only and too large get a page of their own with "Import a Photo or Calendar File"; other errors are an alert.
Cancel stops a running request on every page; while Add or Replace is being written, Cancel and swipe-down are off (it
cannot be stopped halfway).

**Planning**: only through `RozkladTimetable.plan`. `DatabaseMutation.applyRozklad` plans inside the mutation step against the
database it is applied to (the shared `syncing` step does the rest: new timetable, Replace, active timetable); holidays write
nothing. The stored snapshot is read from the connection file right before every plan (`ConnectionFileStore.load()` reads the
file each time), never a copy kept in memory. A connect uses the file's snapshot for the same group, else the shared
`previousForConnecting`.

**Connection** (`RozkladConnection`, file `Application Support/Rozklad/connection.json`, complete protection, no backup, no
Keychain): university, selection (group ID and name, hidden texts), the last applied snapshot, the shared `SchoolRefreshStatus`,
`renamedTo` and `noLessonsInPeriod`. Refresh on opening the app, on activation and in the background task, with the shared rules
(6 h; 1 h / 3 h after failures; paused after three). Pausing problems: invalid address, not secure, moved, not published, group
not found, group renamed, timetable deleted. `RozkladRefresh.decide` (pure) maps an answer to apply / holidays / ask / renamed /
failed / misuse:
- **Holidays** (`noLessonsInPeriod`): nothing written, status "No lessons in this period …", counted as an answer (the next
  refresh in 6 h), never pausing.
- **Much smaller answer** (`suspiciousAnswer`): the shared question "Apply the new timetable from the university?"; Apply Anyway
  re-plans the same answer with `confirmed: true` against the file's snapshot of that moment; a newer answer withdraws it
  (`SchoolPendingAnswer`, shared with Bakaláři).
- **Group renamed**: nothing applied, automatic refresh waits; the connection page asks "Is This Still Your Group?" with "Use the
  New Name “…”" (same ID: same scope, same timetable, notes stay) or "Choose Another Group". A failed refresh never replaces the
  question. **Group not found**: a pausing problem; Choose Group.
- **Misuse** (`Misuse.requestDoesNotMatch`): a programming error; `assertionFailure` in debug builds, a generic failure text,
  nothing written or recorded.
One ПС-Розклад connection per device beside the others, each in its own timetable; Choose Group for another group leaves the old
group's timetable as an ordinary one (as Bakaláři's Change Class). Remove: Keep Lessons / Delete Lessons from PS-Rozklad.
Entries: Settings › School Connection, Find Your University › Ukraine (a connector row, no guides), the import screen's School
System section. The online lesson link shows as one "Online Lesson" row in the lesson detail (§3). Screenshot routes (DEBUG, `-TabulaSeed`, `RozkladFixtureWire`):
`rozklad.address`, `.group`, `.subgroups`, `.preview`, `.problem`, `.connected`, `.group-changed`. Device checklist:
`docs/checklists/ROZKLAD_DEVICE.md` (developer part and a Ukrainian part for a volunteer).

## 5. Errors and notices (catalog keys, 13 languages: English plus 12, needs_review)
| Key | When |
|---|---|
| `rozklad.error.invalidAddress`, `notSecure`, `certificate`, `unreachable`, `moved` | address and transport (§2) |
| `rozklad.error.notPublished` | 404, 401/403 (e.g. a Cloudflare challenge), no group; offers a photo or calendar-file import |
| `rozklad.error.notReady`, `busy` | codes -1…-3; -5, -7, -8, -100, -200: nothing changed, try later |
| `rozklad.error.unreadable`, `tooLarge` | a web page, a changed or cut answer, an unknown code; over a cap |
| `rozklad.error.groupNotFound`, `groupRenamed` | choose the group again; nothing changed |
| `rozklad.notice.noTime`, `rozklad.notice.borrowedTimes`, `rozklad.notice.leftOut` | plural: lessons without a time; lessons shown at the same date's time of their pair; rows without subject or readable date |
| `rozklad.status.noLessons` | holidays: no lesson from today on in the asked weeks; nothing changed |
| `rozklad.notAffiliated` | "Tabula is not affiliated with Politek-SOFT (PS-Rozklad)." |

## 5a. Security (SCHOOL_SYNC §5a)
| # | How (code; test) |
|---|---|
| S1 | TLS is the system's; an expired certificate is an error value (`RozkladError.certificate`) |
| S2 | `RozkladUniversity.owns`: https, exactly the host and port, exactly the export path, no user or fragment; public hosts only; `addressesKeepOnlyHostAndPort`, `storedServersAreCheckedAgain` |
| S3 | the core follows nothing; `outcome` allows only the same export with the identical query; `statusAndRedirects` |
| S4 | only `RozkladRequest` builders: fixed parameter names in a fixed order, values are digits, dates or fixed words (escaped anyway); `requestsAreBuiltFromTheAllowListOnly` (`&`, `#`, `%26`, newlines, 13 digits, other digits) |
| caps | 4 MB an answer, 20 000 groups, 2 000 lessons, names cut to 100 characters (`ShareLimits.maxNameLength`), links ≤ 500 bytes, nesting 64 (checked before decoding), pair numbers 0…20, years 2000…2100; `hostileAnswersStayWithinCaps` (100 000 items, deep nesting, 300 000-character strings, duplicate keys, NaN, cut at every 97th character) |
| input | stored `RozkladUniversity` and `Selection` re-checked (ID form, clean name, ≤ 500 hidden texts); an answer for another group is never applied |
| S15, S16 | only `SchoolSnapshot` fields reach the store (`onlyWhatTheSnapshotNamesIsKept`: the https link only, no meeting code or replacement text; `theOnlineLinkReachesItsLesson`); errors carry no data |
| S17 | no dependency |

## 6. АСУ МКР and Веб-Розклад (not built; research ua.md §2)
Both publish dated lessons of a group. How they would be added (no code for them yet, and no shared protocol while ПС-Розклад is
the only system): their own request builders and decoders that produce `RozkladGroup` and `RozkladLessons`; a `source` per system
and a server value in place of `RozkladUniversity` in `RozkladTimetable.snapshot` and `plan` (the one place to widen then); everything
after the decoders stays shared: the snapshot, the entry point, the caps and the `rozklad.*` texts (the texts name no system).
- **АСУ МКР**: a public server list (`mkr.org.ua/api/v2/university/list`: name, `api.url`, `needAuth`, status) gives the finder;
  `GET /list/structures`, then POST `/list/faculties`, `/list/courses`, `/list/groups`, `/time-table/call-schedule` (a real bell
  table), `/time-table/group` (date, `timeStart`, `timeEnd`, `classroom`, `teachersNameFull`, `typeStr`, `groups`, `notice`/`info`
  HTML with meeting links). `RozkladRequest` then needs a method and a JSON body (built by the core, fixed keys). **Never call
  `/list/students-by-group` (student names).** `needAuth` servers = not supported.
- **Веб-Розклад** (`vnz.osvita.net/WidgetSchedule.asmx`): `GetStudyGroups`, `GetScheduleDataX` with an `aVuzID` per university
  (no public list of IDs: typed, or a small list); rows carry `full_date`, `study_time_begin`/`_end`, `discipline`, `study_type`,
  `cabinet`, `employee`, `contingent`. Group keys are 12 letters and digits: their own `isGroupID`.

## 7. Open points
| # | Question | Built as |
|---|---|---|
| UA-1 | No saved answer was windows-1251 JSON or carried a bell table | both paths tested with invented bytes; a pair's time taken only from the same date |
| UA-2 | Does `object` always equal the group list's name? | compared ignoring case; a difference is a question, never a switch |
| UA-3 | Replacement wording beyond the three seen (cancelled, substitute, room) | other texts change nothing; volunteer checklist B |
| UA-4 | Servers that ignore `begin_date`/`end_date` (one call returned a whole semester) | rows outside the range are not read, counted in `outsideRange`, no notice (§3) |
| UA-5 | Are IDs stable between semesters? | scope by ID; a reused ID for another group is caught by the name check |
| UA-6 | Some servers are http only or behind a Cloudflare challenge | `notSecure`, `notPublished`; photo or calendar-file import |

## 8. What Android copies
The same rules in Kotlin: address parsing (host and port only, https, public host), the query and its order, `isGroupID` with the
sign, default range and Kyiv today, HTTP outcomes, the windows-1251 table and the UTF-8/1251 choice, the export codes, the lesson
decode (replacement texts, same-date no-time rule, https link), the external IDs and counters by place, cancellations as changes,
unread weeks, the one entry point (Kyiv today, filtered previous, holidays), the caps, and the same fixtures (`Tests/Fixtures/rozklad`).
