# Absences (missed lessons): on-device checklist

Spec: `docs/specs/ABSENCES.md` (core, A1) and the A2 brief (human decisions 2026-11-27). Build from `wip/absences-app`.
CI simulator screenshots exist for `settings.absences`, `absences.summary`, `absences.add-missed`,
`timetable.lesson-absent` and `onboarding.school-type-university` (`-TabulaSeed university`), but they are simulation:
nothing here is verified on a device yet. Every row: tick, or note what you saw.
Settings to switch: Larger Text up to AX5 (slider at the right end), Dark Mode, Increase Contrast, VoiceOver, per-app
language (Slovak, German for long strings, Japanese for CJK).

## A. Mark and unmark (lesson detail)
- [ ] A1 A lesson that started earlier today or on a past day: the detail has an "Absences" section with the switch
      "Mark Absent: <subject>, <date>". Switching on marks it; switching off removes the mark (no swipe needed).
- [ ] A2 A lesson later today or in the future: no switch (the course line may still show).
- [ ] A3 A cancelled lesson without a mark: no switch. Mark a lesson, then cancel it with Change for This Day: the switch
      stays on and the footer says the lesson was cancelled and the mark stays until you switch it off.
- [ ] A4 A one-off extra lesson: no switch.
- [ ] A5 Opened from Today, Grid, Week, Day, Tiles and (iPad) the inspector: the same section everywhere.
- [ ] A6 Per course: one line under the switch ("1 of 2 absences used · 1 remaining", "2 of 2 · allowance reached",
      "3 of 2 · 1 over", "2 absences" without an allowance) and "Period: <name>" in the footer; tapping the line opens
      the course page. Overall mode: "N missed lessons" instead, opening Settings › Absences.

## B. Indicator
- [ ] B1 A marked lesson shows the person-with-x symbol in the cell badge slot (Grid both layouts, Week, Day) and an
      "Absent" chip on Today rows, Tiles and the detail header. A cancelled lesson keeps its red cancelled symbol.
- [ ] B2 VoiceOver on a marked cell/row ends with "marked absent". The symbol is readable on light and dark subject colours.
- [ ] B3 Settings › Absences › Track missed lessons off: every symbol, chip and section disappears; on again: they return
      with the same records.

## C. Course page and Add Missed Lesson
- [ ] C1 Settings › Absences lists courses most urgent first (over, at the allowance, fewest remaining, no allowance).
      Over shows the octagon symbol, reached the gauge; the words say the state too.
- [ ] C2 A course page: the line, "Own allowance for this course" (switch + stepper), the missed dates (tap opens the
      lesson; swipe left → Remove; VoiceOver action "Remove") and "Add Missed Lesson".
- [ ] C3 Add Missed Lesson opens on the latest day with an unmarked lesson of that course; the date picker allows no
      future day; only that course's real lessons of the chosen day appear (no cancelled or not-yet-started ones);
      already marked ones say so; Add marks the selected ones and closes. A day without the course says so.
- [ ] C4 A refused mark (e.g. the lesson was deleted on another device meanwhile) shows an alert that says why.

## D. Settings › Absences
- [ ] D1 The Settings row "Absences" shows On/Off. Mode Per course / Overall; Period: Current term, School year, each
      term by name, Custom range (From / To pickers; From never after To).
- [ ] D2 Allowed per course: stepper down to "Not set", 0 allowed. "Lectures are mandatory" off → "Lectures aren't
      tracked." and lecture courses leave the list. "Different for lectures" → a second stepper.
- [ ] D3 The note says it is a personal tracking setting, not a school rule.
- [ ] D4 After any change here, switch School type (Settings › timetable) to secondary and back: the absence settings
      stay as you set them.

## E. Onboarding (fresh install or after deleting the last timetable)
- [ ] E1 University: below the school types, "Missed lessons": on, a stepper starting at 2, "Lectures are mandatory",
      "Different for lectures", and "Don't Track Absences" (switches it off; "Track Absences" turns it back on).
- [ ] E2 Elementary / secondary / other: one optional "Track missed lessons" switch, off by default.
- [ ] E3 Continue without touching anything works; a later school-type change then still follows the new type.

## F. Layout states (every screen above)
- [ ] F1 Empty: a course without absences shows "0 of 2 absences used · 2 remaining" and no list.
- [ ] F2 Long text: German and long subject names wrap; no word-internal breaks in buttons; nothing truncated.
- [ ] F3 Dynamic Type AX5: steppers, switches and rows stay usable (44 pt), the summary line wraps.
- [ ] F4 Dark mode and Increase Contrast: symbols and text readable.
- [ ] F5 CJK (Japanese, Chinese): lines fit; numbers stay monospaced.
- [ ] F6 VoiceOver: switch label names the lesson and date and reads on/off; steppers read their value ("Not set").
- [ ] F7 iPad: the course page and Settings use the readable column; the lesson inspector shows the section.
- [ ] F8 iPad, wide Timetable: open a lesson in the inspector, tap its course line to push the course page, then narrow
      the window (Split View / Stage Manager) until the inspector becomes a sheet, and widen it again. Note whether the
      course page stays open or the detail returns to the lesson (the pushed page is not part of the shared state); no
      crash, no blank page, and the mark switch still works afterwards.
- [ ] F9 A course whose subject was deleted (Settings › Subjects › delete, with absences recorded): its row and page
      still show the subject's name.
