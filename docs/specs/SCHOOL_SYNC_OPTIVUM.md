# SCHOOL_SYNC_OPTIVUM: the public plan pages of Polish schools made with Optivum

Base and rules: `SCHOOL_SYNC.md` (§2 sync base, §5 privacy). Research: `school_timetable-research/pl-schools.md` (outside the repo).
State 2027-01-02: core (`TimetableCore/Optivum/`) and the iPhone layer (§4a), Linux-tested with invented fixtures. Nothing here has
run on a device or against a real school: the shapes come from public pages of 8 schools saved on 2026-12-31. Android copies the
core (§8).

VULCAN's timetable program "Plan lekcji Optivum" exports plain HTML that the school puts on its own website (often `/plan/`). It is
public: no sign-in, no API, no vendor service. Tabula is not connected with VULCAN; the UI says so once (`optivum.notAffiliated`).

## 1. What is read, and from where
| Read | Request (GET only, `Accept: text/html`) | Where |
|---|---|---|
| Start page | `index.html`: a frameset whose list frame is `lista.html` | the plan's folder on the school's own host |
| Class list | `lista.html` | the same |
| One class | `plany/o<n>.html`, `n` taken from the list | the same |

- **The plan's folder** (`OptivumSchool`): what the user typed or copied, https only. A page address (`…/index.html`,
  `…/lista.html`, `…/plany/o6.html`, also with a trailing "/") is cut to its folder; `plany/` is dropped only above a class,
  teacher or room page (`plany/[ons]N.html`), so a bare `…/plany/` or `…/plany/index.html` stays the folder (a school's own
  folder may be called so; a pasted class-pages folder then gives `notPublished`). A stored address is checked again when read but
  never cut again. Host rules as Bakaláři (shared `SchoolSync/SchoolAddress.swift`): public
  DNS name or public IPv4, no user or password, no local or private address, port 1…65535, folder of unreserved characters only.
- **Recognising Optivum**: a `<meta name="description">` or `<meta name="generator">` in the page's head whose content names
  Optivum (every page the program writes: "… utworzony za pomocą programu Plan lekcji Optivum firmy VULCAN"). Any other page is
  `notOptivum`, also when it links to `plany/…` or has a `table.tabela`. Text outside the meta does not count.
- **Class list, three layouts**, read in one pass over the tags: links `<a href="plany/o1.html">1a</a>` in a plain list (seen on
  all saved pages) or in an expandable list (`<div>`s or a table opened by script), and a form `<select name="oddzialy">` whose
  options are `plany/o1.html` or a bare number. The two last layouts come from the reference parser's description
  (dzienniczkowy/timetable-parser-js, MIT, consulted from memory, no code copied): **no saved page shows them** (OPT-3). Only `o`
  pages are kept; teacher (`n`) and room (`s`) pages are not read. A name+number listed twice is one class.
- **Page paths** a list may give: exactly `plany/[ons][0-9]{1,5}.html` (no leading zero, no query, fragment, other folder, host,
  encoded character or case change). Anything else is refused. The request is built from the number alone
  (`OptivumRequest.classPage`), which must be 1…99999; a stored `Entry` is range-checked again when read.
- **Class page**: `span.tytulnapis` (else the `<title>` after " - ") = the class name; `table.tabela`: a header of `th` (Nr, Godz,
  then Polish day names), rows of `td.nr` (period label), `td.g` ("8:00- 8:45") and one `td.l` per day. A cell is empty (`&nbsp;`),
  one lesson, or several split by `<br>` (each usually in a `<span style="font-size:85%">`). A lesson: `span.p` = subject, `.n` =
  teacher (usually a code), `.s` = room, each as `<a>` or `<span>`. Group marks: "-1/2" inside the subject span, or "-2/4", "-r"
  right after it; `span.p` starting with "#" = a code of a group across classes. A cell with none of these spans is one plain-text
  lesson, kept as written. `colspan`/`rowspan` are honoured (at most 7 days, 60 rows); a missing `</td>` ends at the next cell.
  The header is the first row with a `th`; every cell of it must be "Nr", "Godz" or a day, so a lesson cell there is `unreadable`.
  **A later row with a `th`** (a period label written as `th`, a repeated heading) is read like any row when its `td.g` times can be
  read (start before end); if they cannot and the row has a lesson, the page is `unreadable`: nothing is written, never a plan with
  lessons silently missing (`lessonsInARowWithAHeadingCellAreRead`). A merged lesson reaching into such a row keeps the rows' own
  times when it goes on into a period, and is counted (`unplaced`) when it ends there (`aMergedLessonOverARepeatedHeaderRow`). The time cell is split at "-" as a Character: a "-" joined to a
  combining mark or after a prepend sign is not a split point (`aDashJoinedToAMarkDoesNotSplitTheTimes`).
- **Name order**: divisions, the groups of a division and the snapshot's subjects are sorted numerically ("2" before "10"), names
  equal that way ("wf 1"/"wf 01") by plain `<` (`BakalariFinder.byName`): a Set's order is random per process, and subject order
  gives a new subject its colour and place (`namesEqualAsNumbersKeepOneOrder`).
- **Dates**: "Obowiązuje od: 1.02.2027 r." / "3 lutego 2027" and "wygenerowano 29.01.2027" after the table, up to the next tag
  (`validFrom`, `validityText`, `generated`). "Obowiązuje od" can be years wrong (one school showed a date about twenty years before the
  plan was generated): **shown, never used to date lessons** (§3).
- **Encoding**: UTF-8 (all saved pages). A page that is not valid UTF-8 is read as ISO-8859-2 or Windows-1250 when the first 2 KB
  of the page name that charset, decoded by the core's own two 128-entry tables (`OptivumHTML.latin2`, `.windows1250`), equal to
  Android's byte for byte: Foundation's decoders differ between Linux and Darwin. The five bytes Windows-1250 leaves undefined
  (0x81, 0x83, 0x88, 0x90, 0x98) become U+0081 … U+0098, as Python's codecs and Android read them; no upper byte gives markup or an
  ASCII letter (`ownEncodingTablesMatchTheStandards`). Otherwise `unreadable` (never wrong letters).

## 2. Finding the school
Not built here. The research suggests the national school list (`api.dane.gov.pl` dataset 839, "Adres www") and the student pasting
the plan's link; an address on `edupage.org` goes to the EduPage import. The core does not guess paths on a school's homepage.

## 3. Into a SchoolSnapshot
- `source` "optivum", `scope` = `host[:port]/folder/|class:<class name>`. **The class is stored by name** (`Selection.className`) and
  looked up in the list on every refresh (`OptivumClassList.entry(named:)`, exact name with whitespace collapsed, as on the page heading): class numbers move between plan versions
  (seen: `o6` was one class in September and another in December). Gone, or the name listed twice → `classNotFound`: the app asks,
  nothing is written, never a silent switch. A page whose name is not the selection's → `classNotFound` too.
- **Lessons** are weekly (Optivum publishes one plan, no dated changes). External ID = subject | mark | weekday | period label (or
  "t<start>-<end>") + a counter for identical ones, in page order (a new room or teacher keeps the IDs; rows the school
  reorders can swap twins, RISKS 184): content only, never the page number and never a `#` code (the mark is "#"), so a moved
  class or a renamed code gives the same IDs and the student's notes stay. `validity` is `nil`: the planner starts new lessons today and freezes the past (SCHOOL_SYNC §2). A plan
  that starts in the future is not dated by the core (the app may wait until `validFrom`; OPT-4).
- **Periods**: rows with a label and valid times, in order, not overlapping, labels unique, at most 40. A lesson in a row that is not
  a period keeps the row's times; a lesson in a row without times is left out and counted. A merged cell over periods = `span`.
- **Groups** (`Division`, one per subject): the marks a subject has ("j.angielski": 1/2, 2/2; "religia": r; "wf dz.": #w07). A mark
  says which group, not which split: "1/2" of one subject need not be the same pupils as "1/2" of another, so the pupil chooses per
  subject (`Selection.groups[subject] = mark`, "" = none). A marked lesson is taken only when its subject's chosen mark is its
  own; unmarked lessons always. A lesson with only a `#` code is marked by the code: the pupil chooses it like any group, it is
  kept in the lesson's `groups`, not in its ID. A chosen mark or code that is gone, or a divided subject without an answer (a
  subject split in a new plan version) → `groupsChanged` (ask again, nothing written, never silently fewer lessons).
- **Two of the user's lessons in one period** (every row a lesson covers counts, so a two-period lesson meeting another in its
  second period too) are both kept and counted (`LeftOut.sharedPeriod`, notice
  `optivum.preview.sharedPeriod`): it may be alternating weeks, which no saved page marks (OPT-1).
- **An empty or unreadable page is never "no lessons"**: no lesson at all → `empty` (try later); a changed layout → `unreadable`;
  not Optivum → `notOptivum`; an Optivum page without classes → `notPublished`. A page much smaller than before is stopped by the
  planner (`suspiciousAnswer`).
- Stored values are checked again when read: `OptivumSchool` like a typed address, `Entry` (number 1…99999, name ≤ 400 bytes),
  `Selection` (name 1…400 bytes, at most 200 group choices).

## 4. API for the app layer
1. `OptivumSchool(address:)` from what the user typed.
2. `OptivumRequest.list(school)` → `OptivumClassList(answer:)` → `classes` (pick one). If the list is `notPublished` or 404, the app
   may try `OptivumRequest.index(school)` → `OptivumClassList(answer:)` (an export with the list on its start page).
3. `OptivumRequest.classPage(school, entry)` → `OptivumClassPage(answer:)` → `OptivumTimetable(page:)` → `divisions` (ask per
   subject), `page.validFrom`/`validityText`/`generated` (show).
4. `snapshot(school:selection:)` → `(SchoolSnapshot, LeftOut)` → `SchoolSyncPlanner.plan(…, today:)`; store
   `current.keepingUnread(from: previous)`. A refresh: list → `entry(named: selection.className)` → class page → the same.
Every answer goes through `request.outcome(status:location:)`: `.answer`, `.redirect(url)` (only inside the plan's folder, and for
a plan at the host root only to `index.html`, `lista.html` or `plany/[ons]N.html`; follow at most twice with
`request.following(url)`, which gives the GET or `nil`) or `.failure(error)`: another host or outside the folder = `moved`, 401/403 = `refused`, 404/410 =
`notPublished`, 408/429/5xx = `unreachable`. A TLS failure is `.certificate` (system trust only, never weakened; 2 of 3 http plan
hosts tried had no valid certificate). Transport limits as Bakaláři: one request at a time, 15 s, `request.maxBytes` (2 MB) a page, nothing logged.

## 4a. The iPhone layer (built 2027-01-02, not yet run on a device)
**Transport** (`App/.../OptivumURLSessionWire.swift` over the shared `App/.../PublicHTTPSGet.swift`; rules in
`TimetableUI/.../OptivumClient.swift`, Linux-tested): the wire protocol takes only an `OptivumRequest` (no URL parameter); validate's
S4 check allows exactly the URLSession wire and the DEBUG fixture, and the shared GET may be called only by the Bakaláři, ПС-Розклад
and Optivum wires (a planted caller fails the check). GET with the request's headers, ephemeral session, no cookie store or cache,
`User-Agent: Tabula`, nothing else identifying; 15 s without data, 30 s in all; receiving stops at `request.maxBytes` (2 MB) and the
client refuses a larger body again. `owns` before every request; a 3xx is followed only when `outcome` says `.redirect`, through
`following`, at most twice. System TLS only (TLS failures = `certificate`). The host is resolved first and any private, loopback,
link-local or otherwise non-public address refuses the request (`invalidAddress`, shared `PublicAddress`). One request at a time;
nothing logged. Not covered: DNS rebinding between the lookup and URLSession's own (RISKS 186).

**Connect** (`OptivumConnecting`, sheet `OptivumConnectView`): the plan's address, typed or pasted (help: open the school's timetable
page in Safari and copy its address) → an EduPage address (`*.edupage.org`, whatever the scheme, checked before the https rule)
goes, without a request, to a page "This School Uses EduPage" with Connect EduPage (the EduPage sheet opens next with that school
filled in) → the class list (`lista.html`; on 404 or no class the start page,
§4), searchable → one question per divided subject (its marks as written, or None = ""; Continue only when every subject has an
answer; answers still valid stay when the same class is chosen again) → preview: lessons per weekday, the plan's "valid from" and
generation date as information, the notices (`sharedPeriod`: alternating weeks are not known from the page, check those periods;
`leftOut`), subjects → Add as New / Replace (backup first, `DatabaseMutation.connecting`, then `applySchoolSync`). Not Optivum,
http only, no plan and too large get a page of their own with "Import a Photo or Calendar File"; other errors are an alert.

**Connection** (`OptivumConnection`, file `Application Support/Optivum/connection.json`, complete protection, no backup, no
Keychain; re-checked when read): the plan's folder, the selection (class name, a group answer per subject), the last applied
snapshot, the plan's dates (`Plan`), `isNewPlan` (the last applied plan had another "valid from" or generation date: shown on the
connection page) and the shared `SchoolRefreshStatus` (6 h; 1 h / 3 h after failures; paused after three; the plan changes rarely,
the shared rhythm is kept). Every refresh reads the list, looks the class up **by name** (`entry(named:)`), reads its page and plans
against the file's connection:
- `classNotFound` (gone, listed twice, or the page names another class) and `groupsChanged` (a newly divided subject, a vanished
  group, a changed `#` code) are **questions**: nothing written, automatic refresh paused, the connection page asks (Change Class;
  Choose Groups); a failed refresh never replaces a question, only another question does.
- `empty` (a plan between versions): shown, tried again in 6 h, never counted or pausing. Not Optivum, unreadable, too large,
  offline: a problem, nothing written. Pausing problems: invalid address, not secure, moved, refused (401/403), not published,
  class not found, groups changed, timetable deleted.
- A much smaller answer: the shared question "Apply the new timetable from the school's plan?" with Apply Anyway
  (`SchoolPendingAnswer`); a newer answer or a question withdraws it.
One Optivum connection per device beside the others, each in its own timetable; Change Class leaves the old class's timetable as
an ordinary one. Remove: Keep Lessons / Delete Lessons from the Plan. A plan whose "valid from" lies in the future is applied now
(OPT-4: the date can be wrong; the planner starts new lessons today, the days before keep the old plan), and the preview and the
connection page say so: "This plan starts on … Tabula shows it from now." (`Plan.startsLater(than:)`, only when `validFrom` is
after today). Entries: Settings › School Connection (below ПС-Розклад), Find
Your School › Poland (a connector row "Optivum"; Polish schools on EduPage keep the EduPage connection as their first choice, and an
EduPage address typed here is sent there), the import screen's School System section. Screenshot routes (DEBUG, `-TabulaSeed`,
`OptivumFixtureWire`): `optivum.address`, `.class`, `.groups`, `.preview`, `.not-optivum`, `.connected`, `.groups-changed`. Device
checklist: `docs/checklists/OPTIVUM_DEVICE.md` (developer part and a Polish part for a volunteer).

## 5. Errors and notices (catalog keys, 13 languages: English plus 12, needs_review)
| Key | When |
|---|---|
| `optivum.error.invalidAddress` | not a usable address (user, local or private address, odd characters) |
| `optivum.error.notSecure` | http, not https; offers asking the school, or a photo or calendar-file import |
| `optivum.error.certificate` | the TLS check failed |
| `optivum.error.unreachable` | offline, timeout, 5xx, 429 |
| `optivum.error.moved` | a redirect to another host or outside the plan's folder |
| `optivum.error.refused` | 401, 403 (a website that blocks apps or needs a password) |
| `optivum.error.notOptivum` | the page is not an Optivum plan |
| `optivum.error.notPublished` | 404, or an Optivum page without classes |
| `optivum.error.empty` | the class page has no lessons |
| `optivum.error.unreadable` | changed layout, unknown day names, no table or class name, more lesson cells than days, unknown encoding |
| `optivum.error.tooLarge` | over a cap (§5a) |
| `optivum.error.classNotFound`, `optivum.error.groupsChanged` | ask again; nothing changed |
| `optivum.notAffiliated` | "Tabula is not connected with VULCAN, the maker of Optivum." |
| `optivum.preview.leftOut`, `optivum.preview.sharedPeriod` | plurals: `LeftOut.unplaced`, `LeftOut.sharedPeriod` |
| `optivum.preview.validFrom`, `optivum.preview.generated` | the plan's own dates (`%@`, formatted by the app) |
Every error that ends the connection offers the photo or calendar-file import.

## 5a. Security (EduPage rules S2–S4, SCHOOL_SYNC §5a)
| # | How (code; test) |
|---|---|
| S1 | TLS is the system's; a failed check is an error value (`OptivumError.certificate`) |
| S2 | `OptivumSchool.owns` (shared `SchoolAddress.owns`: https, exactly the host and port, inside the folder, no user or fragment, no `.`/`..` segment and no segment with `%2e`, `%2f`, `%5c` or a backslash) before every request and redirect; public hosts only (`SchoolAddress.isPublicHost`). **The app's transport must refuse a connection whose resolved address is private, loopback or link-local** (as for Bakaláři); `addressFolderAndOwns` |
| S3 | the core follows nothing; `outcome` allows only redirects inside the plan's folder; `statusAndRedirects` |
| S4 | only `OptivumRequest` builders (GET, three fixed paths, the page path from a number 1…99999); `requestsAreGETsInsideThePlanFolder`, `pathSteeringIsRefused` |
| caps | 2 MB a page, 2 000 classes, 60 rows, 1 000 cells, 16 lessons a cell, 2 000 lessons, 40 periods, span depth 64 (deeper only counted, so closes stay paired), footer dates read from the first 64 kB after the table; one pass over the tags (no regular expression, no search per tag); `capsOnSizeRowsCellsAndLessons`, `hostilePagesEndAndStayWithinCaps` (10 000 cells, 100 000 nested spans, unclosed tags and comments, 50 000 nested tables, huge attributes: all end within the caps) |
| input | page paths `plany/[ons][0-9]{1,5}.html` only; class names found by exact name; stored values re-checked (§3) |
| S15, S16 | only `SchoolSnapshot` fields leave the decoder (`onlyWhatTheSnapshotNamesIsKept`: no teacher or room page, no `#` code the pupil did not choose, no address); nothing logged; errors carry no data |
| S17 | no dependency |

## 6. Not built (facts)
- Finding the school in a list (§2): the student pastes the plan's address.
- Teacher and room plans (`n`, `s` pages), substitutions (no common format: Excel-like HTML, WordPress posts, PDF).
- Grades, homework, exams, absences: not on these pages. Vulcan's e-register (eduVULCAN) forbids other software in its terms and
  is not built.

## 7. Open points
| # | Question | Built as |
|---|---|---|
| OPT-1 | How does an Optivum page mark alternating weeks (A/B)? No saved page has a week mark, and the manual's host did not resolve | not guessed: cells are read as written; two of the user's lessons in one period are both kept and counted (`sharedPeriod`, notice asks the user to check). Volunteer D |
| OPT-2 | Is "1/2" the same pupils across subjects? | unknown, so the choice is per subject (more questions, never a wrong group). Volunteer C2 |
| OPT-3 | The expandable and form list layouts were not seen live | read by the same link and option rules; invented fixtures. Volunteer A3 |
| OPT-4 | A plan published before it starts ("Obowiązuje od" in the future) | not dated by the core (the date can be wrong); the app may wait until `validFrom`. Volunteer E |
| OPT-5 | What a `#` code means exactly (a group across classes?) | a group mark the pupil chooses when the lesson has no other; kept in `groups`, never in the lesson ID. Volunteer C3 |
| OPT-6 | Older exports in ISO-8859-2 / Windows-1250 | read when the page says so (tests with invented ISO-8859-2 and Windows-1250 pages); none seen live. Volunteer B4 |

## 8. What Android copies
The same decoders and rules in Kotlin: address checks (shared with Bakaláři: public host, https, folder, page-address cut), the
three request paths, HTTP outcomes, Optivum recognition by meta, the one-pass tag scanner (comments skipped, attributes in any
quoting), the class list rules (links and the `oddzialy` form, the strict page-path pattern), the class page (header days, rows,
`colspan`/`rowspan`, lesson parts, group marks, `#` codes, plain-text cells), footer dates, the encoding rule, per-subject group
choices, lesson IDs, shared-period counting, the caps, and the same fixtures (`Tests/Fixtures/optivum`).
