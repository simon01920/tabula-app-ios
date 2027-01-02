# Student tools: on-device checklist (STUDENT_TOOLS.md)

## Grades, revision plan, revision sessions (iOS)

Debug launch routes: `grades`, `grades.subject`, `grades.editor`, `exams.plan-revision`, `exams.detail`, with
`-TabulaSeed secondary` (grades 1-5) or `university` (percent).

### Grades
- [ ] Empty (`-TabulaSeed empty` or a fresh timetable): Exams tab shows "Grades" above the empty exam state; the page says
      "No Grades Yet" with "Add Grade".
- [ ] Normal: overall average, subjects with average and count; period picker only when there is more than one period.
- [ ] A period without grades says so and keeps the picker.
- [ ] Add: subject, grade "1,5" and "1.5" both accepted; "abc", "1.234" and weight 0 show the reason; Save disabled.
- [ ] Edit by tapping; swipe deletes; Delete in the editor asks first. Cancel with changes asks first.
- [ ] A finished exam: "Add Grade" pre-fills subject, title and date.
- [ ] Deleting a subject lists the grades in the confirmation.

### Revision
- [ ] Upcoming exam without sessions: section with the explanation and "Plan Revision"; an exam today has no section.
- [ ] Sheet: changing count, length, switches and "Finish by" updates the preview at once; swipe removes a session and the
      button count follows.
- [ ] More sessions than fit: the sheet says how many do not fit. No free time at all: says so, button disabled.
- [ ] "Add N Sessions": sessions appear in the exam detail and Tasks with a time range; tick and untick works and the
      reminder of a ticked session is gone (notification list / reminder health).
- [ ] "Change Plan" keeps finished sessions.
- [ ] Delete an exam with open sessions: the confirmation says so.
- [ ] Task editor of a session: no Type picker; "Starts" (read only) and "Ends"; save keeps it a session with its length.

### Every screen above
- [ ] Dynamic Type XXL and AX5: nothing clipped; rows stack; the sheet's bottom button still reachable.
- [ ] Dark mode: overdue session and ticks readable.
- [ ] German and Slovak: "Sessions hinzufügen"-length labels wrap.
- [ ] CJK (ja / zh-Hans) subject and topic names.
- [ ] VoiceOver: subject row reads name, average, count; grade row reads name, value, weight, date and offers Delete;
      session row reads topic, date, time, state and toggles with a double tap; preview row offers Remove.
- [ ] 44 pt: ticks, rows, buttons.
- [ ] iPad / wide: Grades opens in the detail column; its row stays highlighted; subject page has Back.

## School tools: on-device checklist

Spec: `docs/specs/STUDENT_TOOLS.md`. Simulator screenshots show layout only; nothing here is verified on a device yet.
Tick, or note what you saw. Settings to switch per screen: Larger Text up to AX5, Dark Mode, Increase Contrast, VoiceOver,
per-app language (Slovak; German for long strings; Japanese for CJK).

# Holidays, calendar import, quiet lessons, Add Homework

"TestFlight" = needs a build made by Xcode (`TABULA_APP_INTENTS`); the row does not exist on an xtool build.

## H. Find Holidays (Timetable settings › Terms & Holidays › Find Holidays for My Country; route `holidays.lookup`)
- [ ] H1 Country is your iPhone's region. The country list is in your language and order; search finds "Slo". The region row
      appears shortly after for Slovakia; for a country without regions (United Kingdom) it stays away.
- [ ] H2 Find Holidays: spinner, then public holidays ticked; with a region, its school holidays ticked too. Without a region,
      regional ones are listed unticked with "Not for all regions or schools".
- [ ] H3 Change the region afterwards: the ticks follow it, nothing is downloaded again (works in Airplane Mode).
- [ ] H4 Add N Holidays returns to the editor with the new holidays at the end; Save stores them; the grid shows the days off.
      Cancel in the editor instead: nothing was added.
- [ ] H5 Open the page again: added days say "Already in your timetable" and cannot be ticked.
- [ ] H6 Airplane Mode: "could not be loaded" notes in the page, no alert, no endless spinner; Find Holidays works again online.
- [ ] H7 Tap Find Holidays and go back at once, or open the country list while it loads: no crash, no wrong country's days.
- [ ] H8 Opened from Settings (pushed) and as a sheet: Back works, the tab bar stays hidden, the editor keeps its other edits.
- [ ] H9 Switzerland: the region list is long, communes are indented under cantons, search works.
- [ ] H10 AX5, German, Japanese: names wrap, the Add button stays reachable. VoiceOver reads name, dates, note and "selected".
- [ ] H11 About & Feedback › Acknowledgments: three links (OpenHolidays, ODbL, Nager.Date) open.

## C. Calendar import (every "Import from Photo, PDF or Calendar…" button; routes `import.calendar-link`, `-preview`)
- [ ] C1 The import screen has the section Calendar at all entries: onboarding, Timetable menu, timetables manager, Settings › Import.
- [ ] C2 Calendar File (.ics): Files shows .ics files as selectable (iCloud Drive, On My iPhone) and dims pictures; afterwards
      Choose File still offers pictures and PDFs, not calendars.
- [ ] C3 A real file from your university: subjects, number of lessons, "Before you import" notes; Add as New Timetable; compare
      two weeks with the university's own calendar (dates, times, rooms, odd and even weeks, holidays).
- [ ] C4 Calendar Link with a `webcal://` link: Paste fills the field, Open Calendar shows a spinner, then the same preview.
- [ ] C5 A web page's address: "This is not a calendar file…". Plain text: "This is not a web address…". A link with a password:
      refused. Airplane Mode: "couldn't be loaded". Each time the page stays and the text is kept.
- [ ] C6 Back or Cancel while a link loads: it stops, no alert comes later.
- [ ] C7 Replace asks first and leaves a copy in Settings › Backup.
- [ ] C8 Onboarding: importing a calendar finishes onboarding on the Timetable tab.
- [ ] C9 AX5, German, Japanese, VoiceOver ("Web Address" is read as the field's name), dark mode.

### One-time events in the preview (STUDENT_TOOLS.md §4.1; route `import.calendar-exams@university`, also `@sk`)
- [ ] E1 Route: the section "One-Time Events" is under the summary: the guest lecture (Single Lesson), "Zápočet – Programming",
      "Linear Algebra – Exam", "Physics" (Exam, from its category) and "Oral Exam Programming" (Exam, "All Day"). "Rector's Day"
      stays in "Before you import" as a left-out all-day event. The summary shows "4 exams".
- [ ] E2 Change a row's menu: the summary's lesson and exam counts follow; Leave Out adds "… will be left out." The all-day row offers
      only Exam and Leave Out. Choose for All has a group per suggestion and ticks each group's common choice; a group's choice
      leaves the other group alone; Single Lesson for the exam group keeps the exam day an exam. A weekly course named "Test …"
      (13 weeks) is listed as Single Lessons and the default import equals the old one.
- [ ] E3 Add as New Timetable with the suggestions: Exams tab lists the four with subject (Programming, Linear Algebra, Physics,
      Programming), date, time (none for the oral exam) and room; the guest lecture is a lesson on 19 Nov only; weekly lessons as before.
- [ ] E4 Leave out everything in a file that has only exams (make one with two exam events): the Add button is off and the
      "No lessons were found…" line shows; choosing one as Exam turns the button on and imports an empty timetable with the exam.
- [ ] E5 A file without one-time events (the `import.calendar-preview` route): no section, the preview is as before.
- [ ] E6 A real file with many one-time events (20+): the first 20 rows, then "Show All N"; scrolling stays smooth; bulk choice works.
- [ ] E7 Long names (German, a 100-character course name): the name wraps, the menu stays on the right; at AX3 and larger the menu
      moves under the name. Dark mode: secondary text readable. Japanese and Chinese: dates in the local format, no clipping.
- [ ] E8 VoiceOver: each row is one element, read as "name, date · time", value = the choice; swipe up/down changes it (the all-day
      row never becomes a lesson); the Actions rotor lists the three choices. "Choose for All" and "Show All" are buttons.
- [ ] E9 A calendar link with Keep Up to Date on: the connect page as before (the link keeps its own automatic exam rule); off: the
      section is shown like for a file.
- [ ] E10 A file with only one-time events, all kept as exams: the only button is "Add Exams to “<active timetable>”", the
      line says they go there; afterwards the Exams tab shows them with that timetable's subjects (Zápočet z fyziky → Fyzika),
      lessons and other exams unchanged. The same file again: "N exams are already there", nothing doubled. On Free at the
      timetable limit the button still works and no limit line shows. In onboarding (no timetable): Add as New as before. Leave out everything: the summary shows 0 lessons and 0 exams
      (not the old counts), the reason line shows, both buttons are off.
- [ ] E11 Switch Keep Up to Date on and off again (a calendar link): the choices made before are still there.
- [ ] E12 Slovak: the summary says "4 skúšky", the same word as the menu's "Skúška" (also cs "zkoušky", pl "egzaminy", uk "іспити").
- [ ] E13 AX3 and larger: Add as New Timetable and Replace are at the end of the list and scroll with it (also in the preview of a
      shared timetable); the rows above can be reached. Default size: the buttons stay pinned at the bottom.
- [ ] E14 A file with 1,000 one-time rows: changing a row does not freeze the screen; the buttons are off for a moment until the
      summary has caught up.

## W. Add Homework outside the app (route `widgets.gallery-lock`)
- [ ] W1 Lock Screen › Customize › widgets: "Add Homework" under Tabula, one round symbol. Tapping it (after unlocking) opens the
      new-task editor, also when Tabula was closed.
- [ ] W2 With an unsaved editor open in Tabula: the editor stays; the new task opens after you save or cancel.
- [ ] W3 Tinted Lock Screen, Always-On display, light and dark wallpaper: the symbol is readable. VoiceOver: "Add Homework".
- [ ] W4 (TestFlight) Control Centre › edit › Add a Control: "Add Homework" exists. Tapping it opens the new-task editor, with
      Tabula closed and open. **If nothing happens, note it: Apple documents this path for `OpenIntent`.**
- [ ] W5 (TestFlight) The same control on the Lock Screen (replaces torch or camera) and on the Action button (hint text is fine).

## Q. Quiet During Lessons (Settings › Reminders; route `settings.quiet`)
- [ ] Q1 The row in Reminders shows On/Off; the switch on the page changes it. Off by default.
- [ ] Q2 On, and a reminder set for the middle of a lesson that runs now or later today: it arrives when the lesson ends; with
      a second lesson right after it, when that one ends. In a cancelled lesson or on a holiday it arrives on time.
- [ ] Q3 A loud alarm in a lesson rings at its time.
- [ ] Q4 Follow the steps under Silence the Whole iPhone: the words match the Settings app in your language.
- [ ] Q5 xtool build: two steps, no Focus filter step. (TestFlight) three steps.
- [ ] Q6 (TestFlight) Settings › Focus › a Focus › Add Filter shows Tabula with "Allow Reminders" and three choices, translated.
- [ ] Q7 (TestFlight) With Tabula allowed in that Focus: "Exams Only" lets an exam reminder through and holds a homework reminder;
      "No Reminders" holds both; Focus off: both arrive. Force-quit Tabula first and repeat once.
- [ ] Q8 AX5, German, Japanese, VoiceOver (each step is read once, in order), dark mode.

## K. Credits (STUDENT_TOOLS §7; routes `grades@university`, `grades.subject@university`, `grades.subject-editor@university`)
- [ ] K1 Empty: the secondary seed (no credits) shows no card, no credit-weighted average, no credits on rows or the subject page.
- [ ] K2 Normal (university seed): "Credit-weighted average" under the average, footer "In the overall average every subject counts the same.", card "Credits earned 9 of 25" with a bar about a third
      full, footer "Subjects without credits are left out." (PS has none). Rows: "6 credits" and, for PROG and AP, a seal with "Earned".
- [ ] K3 Subject editor: the Credits section is after the defaults; "Earned" appears only once a number is typed; "7,5" and "7.5"
      both save; "61" shows the error footer and Save is disabled; emptying the field removes credits and the switch.
- [ ] K4 Subject page (PROG): the credits row opens the subject editor; a subject without credits has no row.
- [ ] K5 Delete all grades of the university timetable: the Grades page still shows the card.
- [ ] K6 Long text / German (ECTS-Punkte, "Nach ECTS gewichteter Schnitt") and Slovak/Czech/Polish plural forms (1, 2, 5 credits),
      Japanese (単位) and Chinese (学分): nothing clipped, the card value wraps under its label at AX5.
- [ ] K7 Dynamic Type XXL/AX5, dark mode: the bar and the seal stay readable; the meaning never rests on colour.
- [ ] K8 VoiceOver: the card is one element ("Credits earned, 9 of 25"); a row reads "…, 6 credits, Earned"; the credits row on the
      subject page reads its hint.
- [ ] K9 MAIS (needs a real account): after a refresh the student's own subjects have the university's credits; a course with "B" is
      earned, "FX" and no result are not, a passed course without a letter is earned. Change one number by hand, refresh: it stays.
- [ ] K10 Sign Out with Delete: the credits the sync wrote are gone, a typed one stays; connecting again fills them again.
