# SCHOOL_SYNC_BAKALARI: the public timetable of Czech schools on Bakaláři

Base and rules: `SCHOOL_SYNC.md` (§2 sync base, §5 privacy). Research: `school_timetable-research/cz-schools.md` (outside the repo).
State 2027-01-02: core (`TimetableCore/Bakalari/`) and the iPhone layer (§4a: transport, connect sheet, connection page, refresh),
Linux-tested with invented fixtures and built for iOS. **Nothing has run against a real school or on a phone**: the shapes come from
public pages saved on 2026-12-31 (web version 2.3). Android copies the core (§8); the Android screens are not built.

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
diacritics, every word must be there, names that start with the first word come first. Names are ordered numerically ("2.A" before "10.A"), and names equal that way ("1", "01") by plain `<` (`BakalariFinder.byName`, as Android's `byName`), so split keys, cycle weeks and lesson IDs never depend on a Set's order. The nameless town entry (16 schools on
2026-12-31) cannot be asked for and is left out: those schools can be typed by address. A school's address is checked when it is
used (`School.school()`), so one bad row never hides the others.

## 3. Into a SchoolSnapshot
- `source` "bakalari", `scope` = `host[:port]/folder/|classID:<class ID>` (`BakalariSchool.key` + "|classID:" + the class ID), never
  the class name: a class the school renames keeps its timetable, and another class ID is always another timetable, so two classes
  never share one (a name passed on to another class at a new school year would otherwise replace the first class's lessons). Derived IDs as in SCHOOL_SYNC §2. Lesson external ID = subject | groups | weekday | period or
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
- A page of another class than the selection is `classNotFound`. The app never switches the class by itself (§4a: it asks
  "Which class are you in now?").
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

## 4. API for the app layer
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

## 4a. The iPhone layer (built 2027-01-02, not yet run on a device)
**Transport** (`App/.../BakalariURLSessionWire.swift`, rules in `TimetableUI/.../BakalariClient.swift`, Linux-tested):
- The wire protocol takes only a `BakalariRequest` (no URL parameter); validate's S4 check allows exactly the URLSession wire and the
  DEBUG fixture. It sends a GET with the request's headers, ephemeral session, no cookie store, `httpShouldHandleCookies = false`, no
  URL cache, `User-Agent: Tabula` and nothing else identifying; the shared `.tabula` session as EduPage: a request stops after 15 s
  without data and after 30 s in all; a refresh is 3–4 requests (permanent, this week, next week, the class list when the class
  ID is gone), each after a lookup of at most 5 s; one request at a time (callers await each, the sync runs one operation at a time); receiving stops
  at `request.maxBytes` (2 MB finder, 4 MB page) and the client refuses a larger body again.
- No redirect is followed by the system. `BakalariClient` checks `owns` before every request, follows a 3xx only when `outcome` says
  `.redirect`, as the GET `BakalariRequest.following(_:)` builds, at most twice (a third is `unreadable`).
- TLS: the system's trust evaluation only. `serverCertificate*`, `clientCertificate*` and `secureConnectionFailed` are `.certificate`.
- Resolved addresses (§5a S2): before each request the host is resolved with getaddrinfo(3), at most 5 s. A lookup that fails,
  times out or finds nothing sends nothing (`unreachable`); Cancel and the time limit end the wait at once (a lookup still blocked
  in the system holds no operation). Any private, loopback, link-local,
  CGNAT, multicast or reserved IPv4 address, IPv6 loopback, link-local, site-local, unique-local or multicast address, or such an
  IPv4 inside IPv6 (mapped, compatible, NAT64 `64:ff9b::/96`) refuses the request as `invalidAddress` (`isPublicAddress`, tested).
  **Not covered**: URLSession resolves the name again itself, so a name that answers differently a moment later (DNS rebinding) is
  not caught; TLS still refuses such a server unless it has a valid certificate for that public name. A system proxy or VPN resolves
  on its own side. `URLSessionTaskTransactionMetrics.remoteAddress` would show the address after the fact, but Apple's docs do not
  say when its callback arrives relative to the answer, so it is not relied on.
- Nothing is logged; errors carry no data.

**Connect** (`BakalariConnecting`, sheet `BakalariConnectView`): town (finder list, search ignoring case and accents) → the town's
schools, or "Type the School's Address" → class list → groups (one picker per split, None allowed; skipped without splits) → the week
question only when the user's lessons alternate and this and next week do not say which week is which → preview (lessons, changes,
lessons per weekday, subjects, left out) → Add as New / Replace (backup first, as EduPage). Cancel on every page stops the running
request; Add or Replace itself cannot be stopped halfway (Cancel and swipe-down are off while it is written). Not published, sign-in needed, empty and too large get a page of their own with "Import a Photo or Calendar File"; other
errors are an alert on the page. A finder row with an http or unusable address says so and leaves the others.

**Connection** (`BakalariConnection`, file `Application Support/Bakalari/connection.json`, complete protection, no backup, no
Keychain: nothing secret): school, its finder name, the selection, the last applied snapshot and the shared `SchoolRefreshStatus`.
Refresh on opening the app, on activation and in the background task, with EduPage's rules (6 h; 1 h / 3 h after failures; paused
after three). Pausing problems: invalid address, not secure, moved, sign-in needed, not published, class not found, groups changed,
class changed, timetable deleted. **An empty week (holidays) is not a failure**: it is shown and tried again after 6 h, never pausing (else the
connection would stop for the rest of the holidays). A refresh reads the same three pages. **Tabula never switches the class by itself**: when the stored class ID
now shows another class name (a), or the ID is gone while the school still lists its classes (b), the refresh applies nothing and
pauses with "Which class are you in now?" (`classChanged`, recorded with the shared `asked`; `BakalariClassChanged`). It offers the
class the old ID now shows (a) and the class that now carries the old name when exactly one does, plus "Choose Another Class". Only
the user's answer changes the stored class: it opens the connect sheet at that class (groups, preview, Add), with the ordinary
apply rules. An answer with the **same class ID** (the school renamed or respelled the class, "2.A" → "3.A" or "1. A") keeps the
connection's timetable, the chosen groups, the notes and every derived ID by itself (the scope is the class ID; lesson IDs hold no
class name): only the stored name changes, no second timetable, no Replace. An answer with another ID is another class: another
scope, so the normal sheet's Add as New (or Replace, with its backup), as Change Class. While the question is open, a failed
refresh (also a manual one) never replaces it: the failure is told beside it, automatic refresh stays paused, and the question goes
only with the answer or a refresh that reads the stored class again.
**Change Class** (and that answer) leaves the old class's timetable as it is, as EduPage does: an ordinary timetable, no longer
connected and never updated again; Remove and its Delete reach only the current connection's lessons. A much smaller answer
asks Apply Anyway (the shared question).
One Bakaláři connection per device, as EduPage: with one, the import screen's Bakaláři row points to Settings. It lives beside an
EduPage, MAIS or AIS connection: each brings a timetable of its own (a Bakaláři class is never written into another connection's
timetable, so `connectedElsewhere`, which guards grades going into the user's own timetable, does not arise here).
Settings › School Connection › Bakaláři: school, class, groups, last update, the problem, Refresh Now (and pull), Choose Groups,
Change Class, Remove (Keep Lessons / Delete Lessons from Bakaláři). Entries: that section, Find Your University › Czechia ›
Connect Directly, and the import screen's School System section (beside EduPage).
Screenshot routes (DEBUG, `-TabulaSeed`, invented school of `BakalariFixtureWire`): `bakalari.town`, `.school`, `.address`,
`.class`, `.groups`, `.week`, `.preview`, `.not-published`, `.connected`, `.problem`, `.class-changed`. Device checklist: `BAKALARI_DEVICE.md`.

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
| S2 | `BakalariSchool.owns` (https, exactly the host and port, inside the folder, no user or fragment, no `.`/`..` segment and no segment with `%2e`, `%2f`, `%5c` or a backslash) and `BakalariFinder.owns` before every request and redirect; hosts must be public (no `localhost`, `.local`, `.lan`, `.internal`, `.home.arpa`, loopback, private or link-local IPv4, octets with a leading zero, no IPv6 literal, no punycode `xn--` label: international school names are not supported yet; a port whose digits do not parse is refused, never read as no port); `schoolAddresses`. The core cannot see what a DNS name resolves to: the iPhone transport resolves the host first (5 s limit), sends nothing after a failed or empty lookup, and refuses a private, loopback or link-local address (§4a; DNS rebinding is not covered) |
| S3 | the core follows nothing; `outcome` allows only redirects inside the school's folder or the finder; `statusAndRedirects` |
| S4 | only `BakalariRequest` builders (GET, fixed paths, escaped segments); `requestsAreGETsToTheAllowedHostsOnly`; the iPhone wire takes only a `BakalariRequest` and is in validate's wire check |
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
