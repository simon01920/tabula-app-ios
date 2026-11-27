# ABSENCES — missed-lesson tracking (core)

Human decisions 2026-11-27 (schema approved; university onboarding amendment the same day). Schema reference:
DOMAIN_MODEL Appendix C. Code: `TimetableCore/Model/Absence.swift`, `TimetableCore/Schedule/AbsenceCounter.swift`,
`TimetableUI/State/AbsenceMutations.swift`. Tests: `AbsenceTests.swift`, `AbsenceMergePropertyTests.swift` (Core),
`AbsenceMutationTests.swift` (UI).

## What it is
A record of **missed lessons**, not attendance. An unmarked lesson means "nothing recorded", never "attended". No
attendance percentages anywhere. Synced and in backups; never in share codes or exports.

## Identity
One `Absence` per missed occurrence of a recurring lesson, identified by (`lessonID`, scheduled `date`) — the pair the
resolver already uses (`OccurrenceID.lesson`). A one-day move to another time (`modifyLesson` with a slot), a substitute
or a room change keep the identity, so the mark stays. The ID is derived from the pair, so duplicates cannot arise: marking
twice is a no-op, two devices converge to one record in `SyncMerge`, and counting takes one record per occurrence even for
foreign data. One-off lessons (`addLesson`) have no lesson identity and cannot be marked (see RISKS #119).

## Recording rules (`AbsenceRecorder`, `DatabaseMutation.markAbsence/clearAbsence/toggleAbsence`)
- Only an occurrence whose start is not after "now" (the mutation's `now`, earlier today included) can be marked;
  otherwise `notStarted`. Not on that date → `notScheduled`; lesson or timetable gone → `lessonNotFound`.
- A cancelled occurrence (`cancelLesson`, `cancelDay`) cannot be newly marked (`cancelled`).
- A record whose occurrence is cancelled **later** stays, still counts, and is listed in
  `AbsenceSummary.cancelledRecordIDs` so the UI can ask the user; it is never deleted silently.
- Clearing tombstones the record (and any live record of the same occurrence with a foreign ID) and is always
  allowed; marking again restores it with a fresh snapshot.

## Grouping
Group = subject × lesson type; "no type" (nil or empty raw value) is its own group. While the lesson exists, its
**current** subject and type decide the group (a type or subject change moves the count; the records stay). When the lesson
is deleted, the snapshot taken when marking decides. Per-occurrence substitutions (`LessonPatch.subjectID`) do not move the
count: the recurring lesson's subject does.

## Allowances
Order for a group: the subject × type override (`Subject.absenceAllowances`), then "not tracked" for the type, then the
type default (`absenceTypeAllowances`), then the app-wide default, then unset. A subject override deliberately beats "not
tracked": "lectures are optional, except Anatomy, 3 allowed". `0` is a valid allowance; `nil` = unset. Changing an
allowance never touches records.

State per group (`AbsenceState`): `noAllowance` / `under(remaining)` / `reached` / `exceeded(by)`. Allowance 2: the second
absence reaches it, the third exceeds by 1. Never a negative remaining.

**Untracked types** (decision): an untracked group gets no comparison and is not listed in `AbsenceSummary.groups`. Its
records are kept and **count in the overall total** (`total`), because the total is "lessons I missed", and are also
reported as `untrackedTotal` so the overall view can say how many of them are optional lectures.

## Counting (`AbsenceCounter.summary`)
- Only live records of the timetable whose date lies in the period.
- `total` = number of records (missed lessons, not days or hours). Each record counts once in its group and once in
  the total (tracked groups' counts + `untrackedTotal` = `total`).
- `groups`: every tracked group of a live lesson that can occur in the period (count 0 included) plus every group with a
  record, ascending by (subject ID, type key). The UI sorts by `SubjectOrder`.

## Period
`currentTerm`: the timetable's term containing today (overlaps: earliest start, then ID); none → school year.
`schoolYear`: 1 September – 31 August containing today (northern-hemisphere assumption, RISKS #119).
`range`: custom. `term(id)`: that term; missing or deleted → `currentTerm`. Unknown kind → school year.

## Settings and profile defaults
Stored as optional `AppSettings` keys, absent = default. `AbsenceSettings.defaults(for:)`:
- **university** (also existing users after the update): on, per course, default allowance 2, current term. Type defaults
  are unset, so lectures, seminars, labs and "no type" all get 2 until onboarding asks.
- **elementary / secondary**: off; when switched on, overall mode, no allowance, school year.
- **other / unknown**: off, per course, no allowance, current term.
Writing any absence setting goes through `setAbsenceSettings(_:)`, which stores every value and sets
`absenceSettingsCustomized`; from then on the stored values apply and a profile change does not overwrite them. Type
defaults and untracked types are always the stored values (no profile default).

## Timetable edits
Rename, room, time, recurrence (another weekday), type or subject change: records stay (tested each). Lesson deletion and
subject deletion (TimetableUI mutations) keep the records, counted under the snapshot. **Timetable deletion tombstones
its absences** (decision): unlike tasks and exams, which stay as standalone items, absences mean nothing outside their
timetable and could never be shown again; tombstones keep the deletion synced. `DeletionImpact.absences` gives the count
for the confirmation text; share import "Replace" (same deletion) adds the sentence `share.preview.replace.absences`, and
removing the sample timetable deletes its absences too (counted as the user's own additions).
If one device marks while another deletes the timetable, the merged record is live under a tombstoned timetable:
validation warns (`referencesDeletedEntity`) and `DatabaseMutation.mergeRemote` tombstones it
(`AbsenceCounter.orphanedRecordIDs`), the only local write a sync merge makes.

## Validation
Errors: allowance outside 0…999, empty custom range, missing timetable, non-derived ID. Warnings: deleted timetable, a
lesson or snapshot subject missing from the database or in another timetable, a deleted `term` period (the count falls
back to the current term). A lesson whose subject changed after marking is not flagged (the count moves by design). A
malformed `absencePeriod` decodes as an unknown kind (info) instead of failing the store.

## Not built here
Reminders about allowances, attendance statistics (never). The UI is A2 (below).

## UI (A2, `App/Sources/Absences/`, `TimetableUI/Components/AbsencePresentation.swift`)
- **Lesson detail** (every timetable view, Today, the iPad inspector): section "Absences" with the switch
  "Mark Absent: <subject>, <date>" on a started, non-cancelled occurrence of a tracked type; an existing mark stays
  switchable everywhere (cancelled: footer note). Below it the course line (per course) or "N missed lessons"
  (overall, `total`, untracked types included) and "Period: <name>". A refused mark shows an alert with the reason.
  Lessons have no context menus, so none was added.
- **Indicator**: `LessonCellBadge.absent` in the one badge slot, priority cancelled > absent > exam > tasks > change
  (a mark exists only on past occurrences, where it is the fact the student recorded; cancelled stays the state of
  the cell). "Absent" chip on rows and tiles; VoiceOver appends "marked absent". Off hides everything.
- **Settings › Absences** (Timetable group of Settings): switch, courses sorted by urgency (over, reached, fewest
  remaining, no allowance; ties by `SubjectOrder`), mode, period, allowance per course, lectures mandatory, a separate
  lecture allowance, the personal-setting note. Writes only through `setAbsenceSettings(_:)`.
- **Course page**: count line, own allowance (`Subject.absenceAllowances`), missed dates (tap → lesson detail, swipe
  → Remove), "Add Missed Lesson" (a past date, then that day's real occurrences of the course).
- **Onboarding**: an optional card on the school-type step (university: steppers, lectures, "Don't Track Absences";
  others: one switch). Untouched = the profile defaults; touched = stored as user-set when onboarding finishes.
- Timetable deletion lists the absence records it deletes. Routes: `settings.absences`, `absences.summary`,
  `absences.add-missed`, `timetable.lesson-absent`, `onboarding.school-type-university`. Device checklist:
  `docs/checklists/ABSENCES_DEVICE.md`.
