# SCHOOL_SYNC_BAKALARI: the public timetable of Czech schools on Bakaláři (core)

Base and rules: `SCHOOL_SYNC.md` (§2 sync base, §5 privacy). Research: `school_timetable-research/cz-schools.md` (outside the repo).
State 2027-01-02: **core only** (`TimetableCore/Bakalari/`), Linux-tested with invented fixtures. No screens, no transport, and
nothing here has run against a real school: the shapes come from public pages saved on 2026-12-31 (web version 2.3). Android copies
this core (§8).

## 1. What is read, and from where
| Read | Request (GET only) | Host |
|---|---|---|
| Towns | `/api/v1/municipality`, `Accept: application/json` → `[{name, schoolCount}]` | `sluzby.bakalari.cz` (the vendor's public finder) |
| Schools of a town | `/api/v1/municipality/<town>` → `{name, schools: [{id, name, schoolUrl}]}`; a town with a dot is asked by the part before the dot | the same |
| Class list | `<school>Timetable/Public` | the school's own server: `schoolUrl` kept whole (port, folder such as `/bakaweb/`) |
| A class's week | `<school>Timetable/Public/{Permanent,Actual,Next}/Class/<classID>` | the same |

Page requests ask for Czech (`Accept-Language: cs-CZ`), so day names do not depend on the phone's language.
From the page: `<select id="selectedClass">` (option value = class ID, text = "2.A", `selected` = the class shown), the
`name="options"` radios (the views the school offers), and `const timetableData = {…};`, cut by balanced brackets:
- `Hours[]`: `Caption` ("0", "1", even "-1"), `BeginTime`, `EndTime` ("8:00"; may be empty).
- `Days[]`: `DayAbbrev` (po … ne), `Date` ("4.1." in Actual and Next, empty in Permanent), `DayOff`, `DayOffName`
  ("vánoční prázdniny"), `Hours[].Atoms[]`.
- Atom fields read: `Type` ("atom", "removed"), `SubjectText`, `SubjectAbbrev`, `TeacherFullname`/`Teacher`, `Room`/`RoomFullName`,
  `GroupsNames`, `CycleAbbreviations`, `Begin`, `End` ("08:00:00"), `HasChanged`, `InfoChangeCode` (0 cancelled, 1 substitution,
  2 none, 3 added, 4 room changed, 5 removed: from the page's own script).
- Never read: `Notice`, `Theme`, `Homeworks`, absence fields, `IdentCode`, `TooltipDetails`, colours, layout. `TimetableDataAvailable`
  is `false` on full pages too and means nothing.

## 2. Finder
The app caches the towns and the schools of the towns it opened; `BakalariFinder.search` filters a cached list ignoring case and
diacritics, every word must be there, names that start with the first word come first. The nameless town entry (16 schools on
2026-12-31) cannot be asked for and is left out: those schools can be typed by address. A school's address is checked when it is
used (`School.school()`), so one bad row never hides the others.

## 3. Into a SchoolSnapshot
- `source` "bakalari", `scope` = `host[:port]/folder/|class:<class name>` (the class ID may change between school years; the name is
  what the connection is known by). Derived IDs as in SCHOOL_SYNC §2. Lesson external ID = subject | groups | weekday | period or
  times | cycle weeks (+ a counter for identical ones): the same every week and every refresh.
- **Periods**: the `Hours` with valid times, ascending; a period overlapping an earlier one (seen: 6 = 12:45–13:30, 7 = 13:10–13:55)
  is not a bell period; a period with an empty caption or a caption already taken is dropped; at most 40 (`ShareLimits`). A lesson is in a period when it starts at a period's start and ends at a period's end (span = periods
  covered), else at its own times.
- **Lessons** = atoms of the permanent week that are not cancelled, for the whole class or the user's groups. Teacher: full name,
  else the abbreviation; room: short name, else the full one. An atom without times or of an unknown type is left out and counted.
- **Groups**: the page names groups, not splits. Groups of single-group lessons taught at the same time are one split (`Division`,
  key = sorted names); the user picks one group per split or none, as in EduPage. Groups never at the same time as another are
  always in. A group the permanent week does not know is never the user's. Limit: two splits sharing a time slot become one choice.
- **Week cycles**: the `CycleAbbreviations` of the class, in name order, are cycle weeks 1…n ("L" = 1, "S" = 2). None, or all of
  them, = every week. n = 2…6 → `SchoolWeekCycle`. One label seen (the length is unknown) or 7 cycles (more than a cycle holds):
  those lessons are left out and counted (`LeftOut.unsupportedWeeks`); this week and next week still show them as `add` changes.
  Which week is which: `detectWeek` votes per dated week as EduPage does, and recognises odd/even calendar weeks across ISO week 53
  (2026/27); `refreshed` keeps the first anchor and records a later difference as `weekShift` (past weeks never move).
- **Changes**: the days of Actual and Next from today on, against the weekly lessons of that day and cycle week: the same time with
  another subject, teacher, room or length = `modify`; a missing lesson, or one the page marks cancelled or removed = `cancel`; an
  extra one = `add`; a moved lesson = `cancel` + `add`. A day without lessons that the school marks off (`DayOffName`, or `DayOff`
  without a name) = `cancelDay`, with the name as its note when there is one; a day without lessons and without either is not read.
  `range` = from `today` to the last dated day of the two pages (both inclusive): changes outside it are never touched; `dates` = the
  days inside it that were really read, so an unread day keeps its earlier changes (`keepingUnread`).
- **Dates**: "d.m." has no year: the date nearest to today (Actual) or to today + 7 (Next), at most 14 days away, and its day name
  must match; otherwise `unreadable`. A week across New Year (28.12. … 1.1.) works.
- **An empty permanent week is `empty`** (seen in the Christmas week at one of four schools): try later, never delete.
- A page of another class than the selection is `classNotFound`; the app then looks the class up by name (`classID(named:)`).
  A class page whose class list marks **no** option as selected is `unreadable`: a page that cannot be tied to the asked class is
  never used (a wrong class would replace the user's lessons).
- Class IDs (from the page and in a stored selection) are only `A-Z a-z 0-9 _ -`, 1…64 characters: an option with another value is
  dropped, and `BakalariRequest.timetable` refuses one (`classNotFound`), so no page or stored value can steer the request path.
- A stored `Selection` and `BakalariSchool` are checked again when read: the address like a typed one, a `weekShift` outside −6…6
  is dropped (found again at the next refresh); shift and calendar-week offset are taken modulo the cycle length, so no number traps.
- **`today`** is the app's current day in its calendar context (`AppModel.today`: the device's time zone, or the fixed one the user
  chose), as for EduPage. Safe near midnight abroad: east of Prague the user's day may already be the next one, so only a school day
  that is over at the school is skipped; west of it one finished school day more is read. Dates are placed within ±14 days, so the
  week found never depends on the zone.

## 4. API for the app layer (transport and screens are not built)
1. `BakalariRequest.towns` → `BakalariFinder.towns(answer:)`; `BakalariRequest.schools(inTown:)` → `BakalariFinder.schools(answer:)`;
   `BakalariFinder.search(_:in:text:)`; `School.school()` or `BakalariSchool(address:)` for a typed address.
2. `BakalariRequest.classList(school)` → `BakalariPage(answer:today:)` → `classes`, `offeredWeeks`.
3. `BakalariRequest.timetable(school, .permanent | .actual | .next, classID:)` (the views in `offeredWeeks`) →
   `BakalariPage(answer:kind:today:)`.
4. `BakalariTimetable(permanent:)` → `divisions`, `needsWeekCycle`, `detectWeek` → `BakalariTimetable.Selection`
   (`classID`, `className`, `groups`, `weekAnchor`).
5. `snapshot(school:selection:dated:today:)` → `(SchoolSnapshot, LeftOut)` → `SchoolSyncPlanner.plan(…, today:)`; store
   `current.keepingUnread(from: previous)`. A refresh reads the same three pages and calls `refreshed(_:dated:)` first.
Every answer goes through `request.outcome(status:location:)`: `.answer`, `.redirect(url)` (only inside the same school folder or
the finder; follow at most twice, as a GET) or `.failure(error)`. Redirects: a target whose host or path contains "login" =
`signInRequired`; another host, or the same host outside the web app's folder, = `moved` and is never followed. A TLS failure (expired or untrusted certificate) is `.certificate`:
system trust only, never weakened. Transport limits as EduPage: one request at a time, 15 s, 4 MB a page, 2 MB from the finder,
nothing logged.

## 5. Errors and notices (catalog keys, 13 languages: English plus 12, needs_review)
| Key | When |
|---|---|
| `bakalari.error.invalidAddress` | not a usable address (user, local or private address, odd characters) |
| `bakalari.error.notSecure` | http, not https |
| `bakalari.error.certificate` | the app's TLS check failed (school-run server) |
| `bakalari.error.unreachable` | offline, timeout, 5xx, 429 |
| `bakalari.error.moved` | a redirect to another server |
| `bakalari.error.signInRequired` | a sign-in page, a redirect to one, 401/403: "sign-in needed, not supported yet" |
| `bakalari.error.notPublished` | 404, or no public class list; offers a photo or calendar-file import |
| `bakalari.error.empty` | the permanent week has no lesson |
| `bakalari.error.unreadable` | unknown or changed structure: wrong types, no day list, unknown day names, dates of another week |
| `bakalari.error.tooLarge` | over a size or row cap; offers a photo or calendar-file import |
| `bakalari.error.classNotFound`, `bakalari.error.groupsChanged` | ask again |
| `bakalari.notAffiliated` | "Tabula is not connected with BAKALÁŘI software s.r.o." |
| `bakalari.preview.leftOut` | plural: lessons left out (`LeftOut.total`) |

## 5a. Security (EduPage rules S2–S4, SCHOOL_SYNC §5a)
| # | How (code; test) |
|---|---|
| S1 | TLS is the system's; an expired certificate is an error value, never an exception (`BakalariError.certificate`) |
| S2 | `BakalariSchool.owns` (https, exactly the host and port, inside the folder, no user or fragment, no `.`/`..` segment and no segment with `%2e`, `%2f`, `%5c` or a backslash) and `BakalariFinder.owns` before every request and redirect; hosts must be public (no `localhost`, `.local`, `.lan`, `.internal`, `.home.arpa`, loopback, private or link-local IPv4, octets with a leading zero, no IPv6 literal); `schoolAddresses`. **The core cannot see what a DNS name resolves to: the app's transport must refuse a connection whose resolved address is private, loopback or link-local** (requirement for the app layer) |
| S3 | the core follows nothing; `outcome` allows only redirects inside the school's folder or the finder; `statusAndRedirects` |
| S4 | only `BakalariRequest` builders (GET, fixed paths, escaped segments); `requestsAreGETsToTheAllowedHostsOnly`. The app's wire type must join validate's wire check when it is built |
| caps | 4 MB page, 2 MB finder, 20 000 finder rows, 2 000 classes, 2 000 lessons a week, 7 days, 200 hours read and 40 kept as periods (empty or repeated captions dropped), nesting 64; one pass over the page (no search per tag); `capsOnSizeRowsAndText`, `hostilePagesStayLinear` |
| input | class IDs `[A-Za-z0-9_-]{1,64}` at the decoder and the builder; sign-in page = `type=password` in any quoting, case and spacing; stored values re-checked (§3) |
| S15, S16 | only `SchoolSnapshot` fields leave the decoder (`onlyWhatTheSnapshotNamesIsKept`); nothing logged; errors carry no data |
| S17 | no dependency |

## 6. Not built (facts)
- Sign-in at the school's server, and with it grades, homework, absences and the timetable of schools that hide it
  (`signInRequired` says so).
- Škola OnLine (the same vendor's other system).
- The substitution page (`/next/zmeny.aspx`), events (`/next/akce.aspx`), teacher and room timetables.
- The vendor offers a paid official connector ("Datový konektor") to third-party apps under contract; the signed-in mobile API that
  community clients use is not documented by the vendor.

## 7. Open points
| # | Question | Built as |
|---|---|---|
| BK-1 | No live page with a change was seen (holiday weeks) | change codes and `Type` "removed" from the page's script; changes are found by comparing with the permanent week, so a different marking still gives the right lessons; volunteer checklist B |
| BK-2 | Cycle labels were not seen live | sorted labels = week order; which week is which comes from this and next week; one label = left out, counted |
| BK-3 | Two group splits at the same time merge into one choice | documented limit; volunteer C3 |
| BK-4 | The Actual view on a weekend (this week or the next) | dates are placed by the nearest week, so both work |
| BK-5 | 16 schools without a town in the finder | typed address |

## 8. What Android copies
The same decoders and rules in Kotlin: address checks (public host, folder kept, https), request paths and `Accept-Language`, HTTP
outcomes, finder decode and folded search, the page cutter (select options, radios, balanced brackets), the week decode (Czech day
names, "d.m." placed near today / today + 7, overlapping periods dropped, atom cancel rules), split inference, cycle labels and
the n = 1 / 7 rule, lesson IDs, changes and week detection, the caps, and the same fixtures (`Tests/Fixtures/bakalari`).
