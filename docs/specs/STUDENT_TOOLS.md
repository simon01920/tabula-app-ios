# STUDENT_TOOLS: holidays, quiet lessons, revision plan, calendar import, grades, quick controls

Human decisions 2026-12-28: build all six for iOS and Android; **schema additions approved** (grades, task `examID` +
`durationMinutes`, settings `quietDuringLessons`; all optional, `schemaVersion` stays 1, same pattern as ABSENCES.md);
holidays are **looked up online** only when the user asks (OpenHolidays + Nager.Date, sending country, region, language
and dates, nothing else); iOS screenshots come from CI on pushed work branches. Everything here is free (no Pro gate).

Rules for all: pure logic in `TimetableCore` (Linux-tested), presentation and drafts in `TimetableUI`, thin views in `App`.
Every collection/field added is **omitted from JSON while empty/nil**, so stores without it stay byte-identical. Texts
through the catalog. Android ports the finished Swift 1:1 (`android/docs/PORTING.md`).

## 1. Holidays by country — `TimetableCore/Holidays/HolidayLookup.swift`
- Pure part: request URLs, decoding, merging. Transport (URLSession / HttpURLConnection) lives in the app: HTTPS only,
  ephemeral, no cookies or cache, `User-Agent: Tabula`, 15 s timeout, 2 MB cap, no identifiers (iOS: `URLSessionConfiguration.tabula`).
- Sources. OpenHolidays (`https://openholidaysapi.org`: `/PublicHolidays`, `/SchoolHolidays`, `/Subdivisions`, parameters
  `countryIsoCode`, `languageIsoCode`, `validFrom`, `validTo`) for AD AL AT BE BG BR BY CH CZ DE EE ES FR HR HU IE IT LI LT
  LU LV MC MD MT MX NL PL PT RO RS SE SI SK SM VA ZA. Nager.Date (`https://date.nager.at/api/v3/PublicHolidays/{year}/{cc}`)
  for its other countries (204 codes, static list in core), public holidays only. It is also asked when OpenHolidays fails or
  has no public holidays (Spain had none for 2027 in December 2026).
- Window: today … today + 12 months (Nager: both calendar years, then cut). No hemisphere or school-year assumption.
- Country preselected from the device region. A region picker appears when `/Subdivisions` returns any (two levels; Belgium:
  `/Groups`, its communities). A holiday matches the chosen region when it is nationwide or one of its codes equals the region
  or is an ancestor (`code + "-"` prefix). Listed unticked: regional entries without a chosen region, entries for only a part of
  the region (Czech districts, Dutch municipalities), for some schools (`groups` such as "DE-MV-BBS", `comment`; both are
  added to the name) and half days. Entries of other regions are left out. Not days off, so skipped: types other than
  Public/School ("EndOfLessons", "BackToSchool", "Optional").
- Result `HolidayCandidate`: name, `LocalDateRange`, kind (`.holiday` public, `.vacation` school), `isRegional`,
  `isSelected`, `isAlreadyAdded` (a live break of this timetable or a global one has the same range). Entries that touch no
  enabled weekday of the timetable are left out (footer says so). Sorted by start, end, name. Names are cleaned and cut to the
  share limits. Malformed entries are skipped; a fully unreadable answer is an error.
- One source failing must not hide the other: show what arrived plus a notice. Empty school list: "No school holidays are
  available for <country>. Add them by hand."
- UI: Terms & Holidays editor, holiday section: button "Find Holidays for My Country" → pushed/sheet page: Country, Region,
  "Find Holidays", list with ticks in two groups (Public holidays / School holidays), "Add N Holidays". They are appended to
  the editor's draft (`TermsDraft.addBreaks`), saved with the editor's Save. Footer: check the dates with your school; what is
  sent; source names. Acknowledgments get both sources (ODbL-1.0 data, MIT).
- Lesson and pack-tonight reminders already skip breaks (add the regression test). Homework and exam reminders still come.

## 2. Quiet during lessons
- **Honest limit:** an iOS app cannot turn on Silent mode or a Focus. Never claim it does.
- Core: `AppSettings.quietDuringLessons: Bool?` (nil = off). When on, `ReminderPlanner` treats every non-cancelled lesson of
  the live timetables as a quiet window `[start, end)`: standard and time-sensitive reminders move to the lesson's end (chained
  windows as in `QuietHoursShift`). A task or exam reminder (follow-ups too) that would then be past its deadline is not lost:
  it comes at the **start** of the lesson block; when that has passed at planning time, or lies in quiet hours, at the time it
  would have without this setting. One delivered at the block's start does not come again during the block
  (`PlannerInput.deliveredEarly`). A lesson or pack-tonight reminder past its deadline is dropped (`quietHoursAfterDue`). Loud alarms ignore it, as they
  ignore global quiet hours. Works with rotations, overrides, breaks, DST. A lesson reminder that falls into the previous
  lesson comes at that lesson's end; when the next lesson starts right then it is dropped. Windows:
  `LessonIntervals.merged(resolvers:in:)` (Android uses the same for Do Not Disturb).
- iOS: `SetFocusFilterIntent` (`TABULA_APP_INTENTS` builds only, RISKS #19): parameter "Allow reminders": all / exams only /
  none; `FocusFilterAppContext(notificationFilterPredicate:)` over `UNNotificationContent.filterCriteria` = the reminder's
  target raw value (set on every request on all builds): `NotificationRequestSpec.filterCriteria`, carried in `userInfo`
  (`tabula.target`) so snoozes keep it; `study` for revision sessions.
- Settings › Notifications › "Quiet During Lessons": the switch, its footer (reminders wait until the lesson ends, loud alarms
  still ring), and on iOS a short "Silence the whole iPhone" section with the steps for a Focus schedule and the Tabula filter
  (the filter step only on builds that have it).
- Android: the same page has a second, device-only switch "Silence this phone": an app-owned `AutomaticZenRule` switched with
  exact alarms at lesson boundaries (merged when back to back), re-armed on data change, boot, time and zone change; needs Do Not
  Disturb access, asked in context; revoked access shows the state honestly. A user who ends it by hand is not overridden.
  Turning the switch off removes the rule. Never touch the global filter or other apps' rules.

## 3. Revision plan — `TimetableCore/Study/StudyPlanner.swift`
- `TaskKind.study` ("study"), `TaskItem.examID: Exam.ID?`, `TaskItem.durationMinutes: Int?` (5…600). A session is a task:
  `due = .dateTime(date, end)`, so it is overdue only after it ended; start = due − duration. Its reminder is a per-task
  override at the start (`minutesBefore(duration)`, standard tier); no homework/to-do rule applies to `.study`.
  Not offered in the kind picker of the task editor (`TaskKind.selectableValues`); editing a session keeps kind, link and
  length. Not in share links. Not counted in a lesson's task badge (it is beside the lessons, not for one).
- Options: number of sessions 1…20 (default: topics, else 5, never more than fit), minutes 25/45/60/90 (default 45), use free
  periods (on), after school (on), days off (off), latest end 20:00.
- Slots, today (from now) … the day before the exam: *free period* = a gap between two consecutive non-cancelled lessons of the
  day ≥ the session length, session at the gap's start; *after school* = 60 min after the last lesson, not before 15:00; *days
  off* (no lessons) = 10:00. Lessons of every live timetable count. Occupied time (other exams with times, 60 min without
  an end; other exams' sessions; finished sessions of this exam) is skipped: the session moves behind it if it still fits.
  Today starts at now, rounded up to 5 minutes. At most two sessions a day, one per slot (two gaps are two slots). Only the
  last 366 days before the exam are planned.
- Spreading: days chosen evenly over the available days, always including the last one; free periods win over after school; a
  second session on a day only when every available day has one. Deterministic. Returns the sessions and how many did not fit.
- Topics are dealt in order, round robin; a session without a topic revises the whole exam.
- `DatabaseMutation.setStudyPlan(examID, sessions)`: replaces the exam's open sessions, keeps finished ones. IDs derive from
  exam, date and start (`StudySession.taskID`), so equal plans of two devices merge into one. Deleting the exam
  (`DatabaseMutation.deleteExam`) deletes its open sessions (impact text says so); finished ones lose the link. Finishing
  the exam on its day or later deletes its open sessions too; finished earlier, they stay (also for reopening).
  `mergeRemote` applies both rules after a sync, and the app after loading and on a new day (`sessionCleanUp`).
  Planning a slot again keeps the open session's notes, subtasks, attachments, priority, subject, reminder choice and a title
  changed by hand; date, length and topic come from the plan.
- `DatabaseMutation.saveExam`: an exam moved to an earlier date loses its open sessions on or after the new date; the others
  follow a new title, subject and timetable where they had the exam's old one (hand-made changes and topics stay).
- The task editor offers one reminder choice for a session: at its start, or none.
- UI: exam detail, upcoming exams: section "Revision" with the sessions (tick, weekday/date, time range, topic) and "Plan
  Revision" / "Change Plan" → sheet with the options and a live preview; swipe removes a session; "Add N Sessions". Task
  rows, detail, Today and widgets show the time range instead of "due".

## 4. Calendar import (.ics) — `TimetableCore/Import/ICSImport.swift`
- RFC 5545 reader: folding, escapes, `DTSTART/DTEND/DURATION`, `TZID` (IANA, common Windows names, VTIMEZONE
  `X-LIC-LOCATION`; unknown → the timetable's zone + notice), UTC, floating, `RRULE` DAILY/WEEKLY (INTERVAL, BYDAY, UNTIL, COUNT,
  WKST), `RDATE`, `EXDATE`, `RECURRENCE-ID` replacements, `STATUS:CANCELLED`. Other frequencies: the first occurrence only + notice.
  All-day events are left out and counted (except one-day exam days, §4.1). Limits: 5 MB, 20 000 occurrences, 200 000 lines; over → typed error. Period: one year
  before today to two years after it (a rule without an end needs a last date); what lies outside is left out + notice. A cut-off
  or wrongly nested file is an error, never half a timetable. Hostile input never crashes or hangs.
- Times become wall-clock times of the timetable's zone. A `TZID` with another offset is converted + notice.
- Occurrences → `SharePayloadV1` (free-form times): group by subject, type, place, weekday, start, end. Lesson type words
  (existing `ImportVocabulary`) are taken out of the title. Weekly run → one lesson with a date range; strictly alternating ISO
  weeks (at least three dates) → week A/B, by ISO number or strictly every second week, whichever needs fewer lessons (they
  differ after a 53-week year); days on which every expected lesson is missing and no other takes place → a "No school" break
  (expected = a lesson present in more than two thirds of its weeks); other holes → split the range.
  **Invariant (property-tested): the imported timetable resolves to exactly the occurrences of the file in the period.** The
  description (teacher) is not read. An event over midnight
  is left out + counted. Colours from the classic palette.
- Then the existing `ShareImportPreview` (Add as New / Replace with backup), with the one-time events of §4.1. Nothing is saved before it.
- UI: `ImportCaptureChoices` gets a section "Calendar" with "Calendar File (.ics)" and "Calendar Link", so every import entry has
  it. Link sheet: paste field, `webcal://` and `http://` become `https://`, same transport rules as §1 with 5 MB; the link may be private: never
  logged. A link with a user name or password is refused. A one-time import does not keep the link; the preview's **Keep Up to Date** switch
  (off by default) keeps it in the Keychain and refreshes the timetable (CALENDAR_LINKS.md). Footer: says both.

### 4.1 One-time events: "Pick in the preview" (owner decision 2026-12-31) — `Import/ICSSingleEvents.swift`
Nothing from a calendar file is filed as an exam unless the student saw it in the preview and left it as Exam.
- **Single event** (`ICSImportResult.singles`): an occurrence (after repeats, exceptions and time zones, in the timetable's wall
  clock) whose slot — weekday, start, end, subject, type, room — has no other date in the file; or any occurrence whose event's
  SUMMARY or CATEGORIES suggests an exam (`ICSSchoolText.suggestedExamKind`), even when its slot has other dates (a weekly
  "Quiz" is offered date by date). Two events with the same occurrence are one (exam when any of them says so; the first such
  event's kind). Plus **exam days**: an all-day event that suggests an exam, lasts one day (no end, DTEND the next day or
  DURATION P1D), does not repeat (no RRULE, RDATE, EXRULE) and lies in the period; each (date, title, type, room) once. Every
  other all-day event stays left out and counted (`allDay`; exam days are not counted). A file with exam days but no timed event
  is no `noLessons` error: `payload` is a timetable without lessons (free-form, 45 minutes), `occurrences` is empty. Over midnight: left out and counted as
  before. Order: date, all-day first, start, end, title, type, room.
- **Suggestion**: Exam when `suggestedExamKind` names a kind **and its event has at most 2 dates** (its own expanded
  occurrences, not its slot's; or for an exam day), else Single Lesson: a weekly "Test Driven Development", "Clinical
  Examination" or "Kvíz" club is listed date by date but suggested as lessons, so the default result stays today's import; a
  one-off exam (by name or CATEGORIES) at a lesson's usual slot is an exam. `suggestedExamKind` = the link sync's own list
  (`examKind`), then extra words that only suggest: sk/cs zápočet, písemka; pl kolokwium, sprawdzian, zaliczenie, kartkówka; hu
  zárthelyi, dolgozat; de Klausur, Klassenarbeit; en examination; fr partiel, interro; ro colocviu; uk іспит, екзамен, залік,
  контрольна, тест; sr испит/ispit, колоквијум/kolokvijum, контролни/kontrolni; ja 試験, テスト, 小テスト, 中間試験; zh 考试/考試,
  测验, 小测, 期中考试, 期末. Whole words after `ImportText.fold`; the ja/zh ones as substrings. First kind in the order quiz,
  midterm, test, oral, written, final wins.
- **Choices** (`ICSSingleChoice`): Exam / Single Lesson / Leave Out; an exam day offers only Exam / Leave Out (the Exam model
  allows a date without a time: `start`/`end` `nil`). `payload(choices:)`: the lessons are built (`ICSTimetable`) from the
  occurrences that stay lessons, so the invariant holds for them; **all Single Lesson = `payload`, byte for byte** (pinned by a
  digest of 120 generated calendars recorded before this feature). No lesson left: a timetable without lessons (name and times
  of `payload`) when an exam was chosen, else `noLessons`. Exam → `ShareExam`: title = event title, kind = suggestion or
  Written, date, start, end, room; subject = the timetable subject whose folded words appear as consecutive words of the folded
  title; a name of 2 letters or fewer ("IT") only when it is the whole title; most words wins, a tie gives none — an exam never
  adds a subject and never guesses. Nothing found: word stems — equal, or after a common beginning of 4+ letters the subject
  word ends in one of "", a, o, e, y, ia, ie and the title word in one of a, e, i, o, u, y, ou, om, ej, ov, ie, ii, iu, ami, ach
  (folded; "fyziky" ~ "fyzika", not "Ekonomika" ~ "Ekonómia", "Physical" ~ "Physics") — and only when exactly one subject
  (over 2 letters) matches so. Over 1,000 exams → `tooLarge`.
- **Preview**: section "One-Time Events" under the summary, hidden when there are none: "Choose for All" (more than one event;
  one group per suggestion, "Suggested as Exams" / "Suggested as Single Lessons", and a bulk choice changes only its group),
  one row per event (title; date · time or "All Day"; a menu with the choice), the first 20 then "Show All N", a footer that
  explains it. The summary counts lessons and exams of the chosen result (exams with the menu's word, "4 skúšky") and "N … will
  be left out", also when the choices cannot be imported (`draft(choices:)`); then the reason shows and the buttons are off. The
  preview of each change is worked out off the main actor (`.task(id:)`); the buttons wait until it is current. **A result with
  exams and no lessons goes into the ACTIVE timetable** (coordinator decision 2027-01-02, reversible): one button "Add Exams to
  “…”", no Add as New, no Replace, no free-limit line (no timetable is made); a line says where they go. `ICSImportResult.exams(
  _:into:of:…)`: each exam gets that timetable's subject by `examSubject` over its live subjects' names (the payload's subject is
  ignored); one with the same title, date and start as a live exam of that timetable, or earlier in the file, is skipped and
  counted ("N already there"; all there → the button is off). Mutation `addCalendarExams` appends only exams (one step); a
  deleted or missing timetable → `MutationError.notFound`, a read-only store is refused by the model. No timetable at all:
  Add as New as before.
  Choices live in the import flow, so they survive Keep Up to Date on and off. At accessibility text sizes the buttons scroll
  at the end of the list instead of being pinned (also the shared-timetable preview). Each row is one VoiceOver element, the choice its value (adjustable, plus
  one action per choice). Free/Pro unchanged (exams are free; the import is gated as before).
- **Calendar link differs**: a refreshing link (CALENDAR_LINKS.md §4) keeps its automatic rule (`ICSEventInfo.standard`: an exam
  when SUMMARY or CATEGORIES has a word of `examKind`, no preview per event); the extra suggestion words and exam days are the
  one-time import's only.
- Debug: route `import.calendar-exams` (fixture `StudentToolsFixtures.examCalendar`). Tests: `ICSSingleEventsTests` (core),
  `CalendarSingleChoicesTests` (TimetableUI).

## 5. Grades (credits: §7) — `TimetableCore/Model/Grade.swift`, `Schedule/GradeAverage.swift`
- `Grade: SyncEntity` (`EntityType.grade`, root key `grades`): `timetableID`, `subjectID`, `title` (may be empty),
  `valueHundredths: Int` 0…100000, `weightHundredths: Int` 1…10000 (default 100), `date: LocalDate`, `examID: Exam.ID?`.
  Integers, so bytes and averages are equal on both platforms. Synced and in backups; never in share links or exports.
- Any numeric scale works (1–5, 1–6, 0–20, percent); no letters, no "best" direction, no colours for good or bad.
- `GradeAverage`: weighted mean per subject, rounded half up to 2 decimals; overall = plain mean of the unrounded subject means.
  Period: this term (default, and offered only, when a term contains today) / school year (1 Sep–31 Aug) / all; a view
  choice, not stored. Values out of range (damaged foreign data) are left out.
- Deleting a subject or timetable deletes its grades (impact text); deleting an exam clears `examID`. A grade added on one
  device while another deleted its subject or timetable is tombstoned after the sync (like orphaned absences).
- UI: first row of the Exams tab "Grades" with the overall average (also when there are no exams) → page: average, period,
  subjects (`SubjectOrder`) with average and count → subject page: grades by date, swipe to delete, tap to edit. "+" and, on a
  finished exam, "Add Grade" → editor: subject, name, grade, weight, date. Decimal comma and point both accepted.

## 6. Add homework from the system
- iOS (`TABULA_APP_INTENTS` builds): `ControlWidget` "Add Homework" (Control Centre, Lock Screen, Action button) running
  `AddHomeworkIntent`. All builds: Lock Screen widget (`accessoryCircular`) "Add Homework" opening the same screen by URL.
- Android: Quick Settings tile "Add homework" (`TileService`), unlocking first when locked.

## 7. Credits — `TimetableCore/Schedule/Credits.swift` (owner request 2027-01-01)
- `Subject.creditsHundredths: Int?` (0…6000 = 0…60 credits, 7.5 = 750) and `Subject.creditsEarned: Bool?` (`true` or absent), both
  optional and additive like `sortIndex` (DOMAIN_MODEL §3.3). Read and written through `Subject.credits` (`SubjectCredits`), which
  leaves damaged values out (validation error `creditsHundredths`). Synced field by field, in backups and undo; a duplicated
  timetable copies them. Share links carry the credits (`cr`, a course property), never whether they are earned.
- Totals (`CreditSummary.totals`): all live subjects of the timetable with credits, whatever the period: "Credits earned: 9 of 25".
- Credit-weighted average (`CreditSummary.weightedAverage`): Σ credits × unrounded subject mean / Σ credits over the subjects with
  credits and at least one grade in the chosen period, rounded half up like §5 (doubles, subjects in ID order, the same steps on
  Android). Subjects with grades but no (or 0) credits are left out, and the page says so in one line. The normal average is unchanged.
- UI: subject editor, own section after the defaults: "Credits" (decimal comma or point, empty = none) and, once a number is there,
  the switch "Credits earned"; footer "For university courses. Leave empty otherwise." Grades page: only when a subject of the
  timetable has credits (also without grades): the value "Credit-weighted average" under the average, a card "Credits earned 9 of 25"
  with a plain bar (hidden from VoiceOver, the text says it; one element), each subject row "6 credits" plus a seal and the word
  "Earned". Subject page: the credits row (only when the subject has credits), tap → subject editor.
- School sync fills them (SCHOOL_SYNC §2 "Into your own timetable", the credits exception): MAIS and AiS2 give every subject row its
  credits, also without a grade; earned = A…E or completed without a letter ("Absolvoval úspešne" icon, "Z"); FX or no result = not
  earned. A subject repeated in a later term is one Tabula subject: earned once a row earned it (with that row's credits), else the
  most recent row's. Into the own timetable an unmatched school subject with credits is made also without grades ("Add as New"; "Skip" leaves it out), so the total is right.
- Gating as Grades (no change of the Free/Pro split). Screenshot routes: `grades@university` (card, average, rows),
  `grades.subject@university` (credits row), `grades.subject-editor@university` (editor; the credits section is near the end).

## Screenshot routes
`holidays.lookup` (DEBUG fixture, no network), `settings.quiet`, `exams.plan-revision`, `exams.detail` (seed exam with a plan),
`import.capture`, `import.calendar-link`, `import.calendar-preview` (DEBUG fixture), `import.calendar-exams` (DEBUG fixture, §4.1), `grades`, `grades.subject`, `grades.editor`,
`widgets.gallery-lock` or the existing gallery for the Lock Screen widget. The secondary and university seeds get grades and one planned exam.

## Not built
Automatic refresh of a calendar link, opening .ics from other apps, letter grades, GPA scales, target grades, school-holiday data
for countries without a source, sessions drawn inside the timetable grid.
