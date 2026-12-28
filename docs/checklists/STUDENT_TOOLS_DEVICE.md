# School tools: on-device checklist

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
