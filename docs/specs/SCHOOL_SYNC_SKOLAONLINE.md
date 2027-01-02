# SCHOOL_SYNC_SKOLAONLINE: a pupil's timetable from Škola OnLine, signed in (core, **Beta**)

Base and rules: `SCHOOL_SYNC.md` (§2 sync base, §5 privacy, §5a security), the EduPage sign-in rules (`SCHOOL_SYNC.md` §4, §5) and
the dated-lesson design of `SCHOOL_SYNC_ROZKLAD.md`. Research: `school_timetable-research/cz-schools.md` §4 and the vendor's own
API description `cz-schools-pages/sol-swagger.json` (OpenAPI 3.0.4, "SOL API 1.0", 111 paths), both outside the repo.
State 2027-01-02: **core only** (`TimetableCore/SkolaOnline/`), Linux-tested with invented fixtures. No screens, no transport.
**Nothing here has run against the real server and no test account exists**: every answer shape comes from the API description.

Decision (owner, 2027-01-02): build it as **Beta**, although it needs the pupil's own sign-in and a client id known only from
third-party code. It may stop working whenever the vendor changes that. The app shows `skolaonline.beta.notice` wherever the
connection is offered or set up, and `skolaonline.notAffiliated` once.

## 1. What is read, and from where
One server for every school: `https://aplikace.skolaonline.cz`, API base `/solapi/` (the description's `servers`). Read-only, and
only the timetable in this step:

| Read | Request (built by the core) | Schema in the description |
|---|---|---|
| Sign-in | `POST /solapi/api/connect/token`, form `grant_type=password`, `username`, `password`, `client_id`, `scope` | OAuth 2 token answer (not in the description; from its `openid-configuration`, research §4) |
| Refresh | `POST /solapi/api/connect/token`, form `grant_type=refresh_token`, `refresh_token`, `client_id` | same |
| Who is signed in | `GET /solapi/api/v1/user` | `SOL.API.Models.UserInfoResponse` (`userType`, `personID`, `fullName`, `class`, `children[]`) |
| Timetable | `GET /solapi/api/v1/timeTable?StudentId=…&DateFrom=…T00:00:00&DateTo=…T23:59:59` | `SOL.API.Models.Timetable.TimetableResponse` → `days[]` (`Day`: `date`, `schedules[]`) → `ScheduledHour` (`beginTime`, `endTime`, `hourType`, `hourKind`, `subject`, `groups[]`, `rooms[]`, `teachers[]`, `title`) |

- Data requests carry only `Accept: application/json` and `Authorization: Bearer <access token>`: no cookies, no device, app or
  user identifiers, no `app-lang` header.
- The answer is **dated**: each `Day` has its date and each `ScheduledHour` its own begin and end. There is no separate weekly
  pattern (`cycle` is only a label), so this connector reuses ПС-Розклад's single-entry-point design, not Bakaláři's weeks.
- `SchoolYearId` is not sent (optional in the description; UNVERIFIED whether the server needs it, SOL-3).
- Range: last week and the next four (35 days, `SkolaOnlineRequest.defaultRange`), one request; a longer range is cut.
- Ignored in the same answer: supervision, duties, emergencies, teaching notes, evaluations (marks), colours, context menus,
  class-book flags, the bell list `lessons[]`, the server's own IDs.

## 2. Requests (`SkolaOnlineRequest`)
- The host is the constant `SkolaOnline.host`; no value of the user, an answer or a stored selection can change host or path.
  `SkolaOnline.owns` (https, exactly that host, no port, user, password or fragment, inside `/solapi/`, no dot or encoded-slash
  segments) guards every redirect target.
- The pupil ID must be 1…100 RFC 3986 unreserved characters (`isID`), else `wrongPupil`; every value is percent-escaped anyway.
- The client id is ONE constant, `SkolaOnline.clientID` (`test_client`), with a comment: known from third-party code, a public
  identifier of the vendor's app flow, may change. **No client secret exists** in this flow (the description and the token
  endpoint show none; had one been required, this connector would not have been built).
- `outcome(status:location:length:)`: 2xx answer; for a token request also 400/401 (the body says why); on a data request 401 =
  `unauthorized` (refresh once, then sign in again), 403 `forbidden`, 404/410 `notFound`, 413 or over `maxBytes` (256 KB sign-in
  and user, 4 MB timetable) `tooLarge`, 408/429/5xx `unreachable`, a redirect only to exactly the same address (path and query in
  any order) on the fixed host as a GET, at most twice; a token request is never redirected (its body would go along) = `moved`.
- Every request prints, mirrors and dumps as "METHOD host/path": no query, headers or body.

## 3. Sign-in and the password rules (the owner's, as for EduPage)
`SkolaOnlineSession` runs one refresh step by step without networking: the app sends each `.send(request)`, hands the reply to
`next(_:)` (`.http(status:location:body:)` or `.noAnswer`) and ends at `.answer(SkolaOnlineAnswer)` or `.stop(error)`. The one
automatic sign-in comes as its own step, `.recordAttemptThenSend(request)`: the app first writes `autoSignIn` (now `.attempting`)
to the connection file, durably, and only then sends. Afterwards it stores `tokens` when `tokensChanged` (also after a stop),
stores `autoSignIn` (`.allowed` or `.blocked`), and deletes the saved password when `passwordRefused`.

| Rule | How | Test |
|---|---|---|
| The password goes only to the fixed host shown to the user, only over https, only in the token request body | `SkolaOnlineRequest.signIn`; `skolaonline.signIn.where` names the host under the field | `tokenRequestsCarryThePasswordOnlyInTheirBody`, `dataRequestsGoOnlyToTheFixedHostWithABearerToken` |
| Password and tokens are secrets: never logged, printed, encoded or compared except through a canary test | `EduPageSecret` (not `Codable`, not `Hashable`, prints "•••"); `SkolaOnlineTokens`, `SkolaOnlineLogin`, `SkolaOnlineRequest` print without values; none is `Encodable`; tokens must be visible ASCII (no header break) | `theCanaryPasswordAppearsNowhereElse`, `tokenAnswers` |
| The core stores nothing | no file, no Keychain in the core; the app decides (Keychain, `WhenUnlockedThisDeviceOnly`, the password only with "Stay signed in", off by default) | — |
| A 401 gets one refresh; the refresh token is used once per refresh | `refreshed` per session; a refresh answer without a new refresh token keeps the old one | `anExpiredTokenIsRefreshedOnce` |
| A rejected refresh token = sign in again, never a loop | `invalid_grant` on refresh → the one automatic sign-in if allowed, else `.stop(.signInAgain)` | `aRefusedRefreshTokenMeansSignInAgain`, `oneAutomaticSignInAfterARefusedRefresh` |
| At most ONE automatic sign-in, whatever follows | one per session; none while `autoSignInBlocked`; a failed token request after it (refused, no answer, server error, unreadable, the app refused, redirected) or a fresh token refused at once sets the block until the user signs in by hand; a refused saved password sets `passwordRefused` | `whateverFollowsTheAutomaticSignInBlocksTheNext`, `neverASecondAutomaticSignInInOneSession`, `randomStoriesNeverLoop` (1 000 random stories with timeouts, refusals, `invalid_client`, 403, 429, pages, redirects, the user's own sign-in and timetable reads; per story ≤ 1 automatic sign-in, ≤ 1 refresh, ≤ 8 requests, none when blocked or attempting, blocked after a failed one, `tokensChanged` exactly when a token answer was accepted, `passwordRefused` only for `invalid_grant` on the automatic password grant) |
| A killed app never sends the password again | the automatic sign-in is the distinct step `.recordAttemptThenSend`; a stored `.attempting` (attempt without an outcome, e.g. iOS ended the background task) starts the next session as `.blocked` (as EduPage writes `lastAttempt` before its sign-in) | `aKilledAttemptIsNeverRepeated` |
| A token refused right after a refresh also blocks the automatic sign-in | **deliberate, stricter than needed**: no sign-in was tried, but one would only repeat it; the password is not sent, the user signs in once by hand | `whateverFollowsTheAutomaticSignInBlocksTheNext` ("fresh token refused"), `unauthorizedMidRefreshLeavesNothingHalfWritten` |
| The user's own sign-in lifts the block | `signIn(_:then:)`; its wrong password does not delete the saved one | `theUsersOwnSignIn` |
| Unauthorized in the middle of a refresh leaves nothing half-written | the session stops without an answer (nothing to plan); refreshed tokens are kept whole for the app; an unreadable token answer replaces nothing | `unauthorizedMidRefreshLeavesNothingHalfWritten` |

Token answers (`SkolaOnlineSignIn.tokens`): 200 with `access_token` (and `token_type` bearer or none); `invalid_grant` is
`wrongPassword` on sign-in and `signInAgain` on refresh; `invalid_client`, `unauthorized_client`, `unsupported_grant_type`,
`invalid_scope` are `clientRejected` (the vendor changed the flow: the Beta may have stopped working); anything else `unreadable`.
`expires_in` is kept for the app; the core refreshes only after a 401.

## 4. Into a SchoolSnapshot (`SkolaOnlineTimetable`)
- **The one entry point** `plan(stored:answer:selection:now:database:timetableID:confirmed:)` takes the session's
  `SkolaOnlineAnswer` as it is (body and request together; only the session makes one), decodes it, and counts today once in
  Europe/Prague (`SkolaOnline.today(at:)`), whatever the phone's zone; pupil and dates come from the answer's request. An answer
  for another pupil than the selection, or a stored snapshot of another pupil, is `Misuse.requestDoesNotMatch` (nothing written);
  the answer to another read is `unreadable` (`anAnswerIsPlannedOnlyForItsOwnRequest`).
- **Scope** = `aplikace.skolaonline.cz|person:<pupil ID>` (the fixed host and the person ID from `/user`: `personID` of a pupil's
  own account, a child's `id` for a parent; never a name). Timetable name: the class name, else "Škola OnLine", never the pupil.
- **Times:** a date-time without an offset is Prague wall-clock time; with `Z` or `±hh:mm` it is converted to Prague. A lesson's
  date is its own begin date when that is a real one (2000–2100), else the day's (a time on a placeholder date). No usable time
  (none, end not after start, across midnight) = left out and counted (`notice.noTime`). DST: tested across 28 March 2027.
- **Lessons:** each event is a one-day lesson (`validity` = that date), free-form times, no bell periods. Subject = `subject.name`
  (short name `abbrev`), else the event's `title` (a school event); neither = `notice.leftOut`. Teachers joined (`displayName`,
  else name + surname, else abbrev); rooms by `abbrev`, else name; groups of kind `g`/`s` sorted and joined (kind `c`, the whole
  class, is left out).
- **IDs** from content: date | times | subject (folded name) | groups; the server's order and its own IDs (`scheduledHourId`,
  UNVERIFIED whether stable) change nothing for rows that differ. Twins (identical rows, e.g. two whole-class lessons in one slot)
  get "#2", "#3" **by their place in the answer**, so a substitute on one twin never swaps the IDs (RISKS #193: a server that
  reorders twins does). A substitute teacher or another room is a change of the same lesson, so the user's notes stay.
- **Cancelled** (UNVERIFIED, SOL-1): the type or kind text contains "odpad", "zrus" or "cancel" (folded) **and no substitution
  word** → the lesson stays with a `.cancel` change on its date. **Substitution** ("supl", "substit") wins over a cancelled guess
  ("Suplování za zrušenou hodinu" is held): when in doubt the lesson is shown as held, the smaller mistake. The count of guessed
  cancellations is `LeftOut.cancelled`, with the notice `skolaonline.notice.cancelledGuessed` (Beta: recognised from the wording,
  may be wrong).
- **Unread ranges keep old lessons:** stored lessons from today on outside the asked range stay. **The past is left alone**
  (the shared planner rule, as ПС-Розклад; owner, 2027-01-02): a refresh never removes or rewrites lessons or changes before
  today, so a cancellation the user removed last week stays removed (`aPastCancellationTheUserRemovedStaysRemoved`); a **late**
  past change the phone has never seen (the school published it after the day, before the refresh) is **added**
  (`aLatePastChangeIsAdded`). The stored snapshot goes to the planner as it is (`previous: stored`).
- **Empty answer** (`"days": []`) in term time → the planner's much-smaller-answer rule (`suspiciousAnswer`), on a first connect
  `noLessons`; **holidays** (nothing stored or answered from today on) → nothing written, `status.noLessons`, refreshing goes on.
  An error object, `ProblemDetails`, a string or a web page is `unreadable`, never "no lessons".
- Caps: 4 MB, 400 days, 3 000 events, texts cut to `ShareLimits.maxNameLength`, JSON nesting ≤ 64 (`TabulaJSON.decodeUntrusted`),
  unknown fields ignored, a number where text is expected read as text (`Loose`, shared with ПС-Розклад).

## 5. What the app layer needs (not built)
1. A transport that sends only `SkolaOnlineRequest`s from `SkolaOnlineSession`, system TLS (no exceptions), no cookie storage, a
   15 s timeout, stops at `maxBytes`, follows nothing by itself.
2. Sign-in sheet: name, password, "Stay signed in" (off by default), `signIn.where` under the field, Beta notice; after `.user`:
   decode `SkolaOnlineUser`, a child picker for parents, store `Selection(pupil)`.
3. Keychain: tokens always, the password only with "Stay signed in"; the connection file: selection, last snapshot,
   `autoSignIn`. On refresh: `start(.timetable(pupilID:range: defaultRange(today:)))`, then the `.answer` straight into
   `plan(...)`; store tokens when `tokensChanged`, even after a stop. A user's own sign-in re-reads `/user` and checks
   `pupil(id)` (`wrongPupil`).
   - **`.recordAttemptThenSend`:** write `autoSignIn` (`.attempting`) to the connection file and make sure it reached the disk
     **before** the request goes out; if it cannot be written, do not send. A stored `.attempting` is passed back as it is; the
     session treats it as `.blocked`, and only the user's own sign-in allows the automatic one again.
   - **One token store per account, not per child:** a parent's two child connections sign in with one account and share its
     tokens. Keep one Keychain item (and one `autoSignIn`) per account and let both connections use it, one refresh at a time;
     two copies would each rotate the refresh token and make the other's stale (SOL-4).
4. Refresh cadence, failure back-off, "Delete" and "Connecting again" exactly as EduPage and calendar links (`SCHOOL_SYNC.md` §5).

## 6. Errors and notices (catalog keys, 13 languages: English plus 12, needs_review)
`skolaonline.error.` + `wrongPassword`, `signInAgain`, `clientRejected`, `forbidden`, `notFound`, `notPupil`, `wrongPupil`,
`moved`, `unreachable`, `unreadable`, `tooLarge`; `skolaonline.notice.noTime`, `skolaonline.notice.leftOut`,
`skolaonline.notice.cancelledGuessed` (plural);
`skolaonline.status.noLessons`; `skolaonline.beta.notice`; `skolaonline.notAffiliated` ("not affiliated with BAKALÁŘI software
s.r.o. or Škola OnLine"); `skolaonline.signIn.where`. `SkolaOnlineTimetable.allL10nKeys` lists all 18; a test checks the catalog.

## 7. Not read yet (what the API description would offer later)
Marks (`/students/{studentId}/marks/list`, `/bySubject`, `/final`; weight, points, percent), homework
(`/students/{studentId}/homeworks`), absences (`/absences/inPeriod`, `/inDay`, `/inSubject`), evaluations (tests) inside the
timetable days, half-years with dates (`/timeTable/codeLists` → `semester[]`, `schoolYear`: term ranges), the detail of one event
(`/timeTableDetail`), messages, behaviour records, payments, personal data. Everything that writes (apologies, signing marks,
messages, homework hand-in) stays out: Tabula is read-only.

## 8. The vendor's paid connector, and the terms
The vendor (BAKALÁŘI software s.r.o., the API description's contact and the store seller of the Škola OnLine app) offers third-party
apps a **paid data connector by contract** (research §6; its page describes it for Bakaláři, whether it covers Škola OnLine is
UNVERIFIED). The description also names `Basic` and `X-Api-Key` schemes and a `DataInterface` group (`/if/2/...`), probably that
partner access. **This connector is not that**: it signs in as the vendor's own mobile app does, with the pupil's own name and
password and the client id seen in third-party code. No terms for outside apps using this API were found; the vendor has not
agreed to it and may switch it off at any time (RISKS #190, #191; unverified shapes #192).

## 9. UNVERIFIED (volunteer checklist: `docs/checklists/SKOLAONLINE_VOLUNTEER_TEST.md`)
- SOL-1 The `hourType` / `hourKind` values for a cancelled lesson, a substitution, an event (the description lists none).
- SOL-2 Whether a date-time comes with an offset, as UTC, or as Prague time; the date form `DateFrom`/`DateTo` accept.
- SOL-3 Whether the timetable needs `SchoolYearId`; whether 35 days fit one request; what comes across the school-year change.
- SOL-4 Whether the token endpoint accepts `test_client` with this scope, the token lifetimes, whether refresh tokens rotate
  (the app keeps one token store per account either way, §5).
- SOL-5 What a second factor (the description mentions 2FA notifications) does to this sign-in; a locked account's answer.
- SOL-6 A parent with two children: `children[].id` works as `StudentId`; whether `personID` is stable across school years.
- SOL-7 Whether cancelled lessons appear at all, or simply drop out (then the planner's removal rule applies).

## 10. What Android copies
The same requests, session rules, decoders and entry point in Kotlin, with the same fixtures and the same 18 keys.
