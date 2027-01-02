# On-device checklist (phone and watch)

Everything here was built and tried on emulators only. Tick, or note what you saw. Best phones: one with Android 16, one with Android 12 or 13.

## A. First run and look
- [ ] A1 Install, open, finish onboarding. Start-up feels quick (about 1 s on an unloaded emulator), no "isn't responding".
- [ ] A2 Scroll Today, Tasks and Settings, open and close sheets: smooth, glass bars look right in light and dark.
- [ ] A3 Launch: icon screen, then our launch mark (a short dip between them is known).
- [ ] A4 Largest font size and display size: nothing cut off. Rotate with an open editor: the draft stays.
- [ ] A5 Android 12 or 13: the glass bars still look good (simpler glass there).

## B. Reminders (the most important part)
- [ ] B1 Add a task due tomorrow: the explainer appears, then Android's question. Allow it.
- [ ] B2 A reminder arrives on time with the app closed and the screen off for some hours. "Mark as Done" works from the notification.
- [ ] B3 Same after a restart (unlock once) and overnight on the charger and on battery. Samsung, Xiaomi and others may need "unrestricted" battery use.
- [ ] B4 Loud alarm: rings over the lock screen, with the phone on silent and in Do Not Disturb (alarms allowed). Snooze and Done work.
- [ ] B5 Android 14 or newer: Settings › Reminders asks once for full-screen alarms.

## C. Widgets and live updates
- [ ] C1 Place all four widgets, resize them, choose another timetable, tick off a homework.
- [ ] C2 At the end of a lesson the widget changes to the next one.
- [ ] C3 During a lesson the live update shows the minutes left (Android 16: also in the status bar).
- [ ] C4 Long-press the app icon: the shortcuts work.

## D. Import, sharing, attachments
- [ ] D1 Import › Take Photo: photograph a real timetable upright and sideways: the picture is shown upright; check the review screen carefully. Test pictures: 94 % right, handwriting worse.
- [ ] D2 Share a timetable as QR from an iPhone to Android and back. Links need the deployed share service.
- [ ] D3 Attach a photo, a PDF and a voice note; open each; reorder by dragging.
- [ ] D4 Export PDF, Excel, calendar; open them in other apps.
- [ ] D5 Make a backup on the iPhone and restore it on Android, and the other way round.

## G. Holidays, calendar import, quiet lessons
- [ ] G1 Terms & Holidays › Find Holidays for My Country: Slovakia and your region. Dates match your school; Add, then Save. No lessons on those days.
- [ ] G2 The same in flight mode: a clear message, nothing lost.
- [ ] G3 Import › Calendar File with a real file of your university, then Calendar Link. Compare one week with the original.
- [ ] G3a One-time events, with a real file that has exams: E1 to E14 of `docs/checklists/STUDENT_TOOLS_DEVICE.md` (TalkBack instead of VoiceOver). First: the exams in "One-Time Events" are
      really exams, subjects are right after the import, and weekly lessons are as before.
- [ ] G3b A file with only exams: "Add Exams to …" puts them in the open timetable and shows the Exams tab. Import the same file again: "already there", the button is off, nothing doubled.
- [ ] G3c A calendar link: change a row, switch Keep Up to Date on and off; the choice is still there.
- [ ] G3d TalkBack: a row is read once with its choice; double tap opens the menu, volume keys and the actions menu change it; an all-day exam never becomes a lesson.
- [ ] G4 Settings › Reminders › Quiet During Lessons › Do Not Disturb during lessons: allow the access; the phone is silent in the lesson and rings in the break, with the screen off and the app closed.
- [ ] G5 End Do Not Disturb by hand in a lesson: it stays off, and comes back with the next lesson.
- [ ] G6 A loud alarm rings during a lesson. Calls follow your own Do Not Disturb settings.
- [ ] G7 Restart the phone in a lesson: silent again after the first unlock. Samsung and Xiaomi: check G4 for a whole day.
- [ ] G8 Quick Settings: add the tile "Add Homework"; tap it unlocked and on the lock screen.

## H. Privacy
- [ ] H1 Settings › About & Feedback: Privacy Policy opens tabula.simondev.app/privacy/, Send Feedback writes to tabula@simondev.app. The privacy text mentions
  Android's backup, not Google Drive. It reads well in your language.
- [ ] H2 Settings › Backup: the text names grades and absences and says that the file is not encrypted. Export a backup and restore it.
- [ ] H3 Timetable › Export › Share to Gmail, then close Tabula at once: the attachment arrives complete. Export again and Save as File: it opens.
- [ ] H4 Phone with a screen lock, Android backup on: Android Settings › Backup › Back up now, delete Tabula, install it again: the timetable is back.
  The same phone or an old one **without** a screen lock: after installing again Tabula starts empty.
- [ ] H5 Set up a new phone by cable or Wi-Fi from the old one: timetable, tasks and attachments are there, reminders work.
- [ ] H6 A shared code says 7 days: on the Share page, on the page that explains the code, and after typing a code that does not exist (share service needed).
- [ ] H7 **Release build**: photo import, Take Photo and scanning a QR code with the camera work, also in flight mode. If your network logs or blocks
  addresses: no request to `firebaselogging.googleapis.com` while you do it (close other apps, they use it too).
- [ ] H8 Import › Take Photo and refuse the camera: the message leads to Settings; Choose Photo still works. Cancel in the camera app: back on the import page.

## I. School connection: calendar link
Use a calendar of your own (e.g. a shared calendar's secret iCal address), never a classmate's.
- [ ] I1 Import › Calendar Link: paste, Open Calendar. The preview has **Keep Up to Date**, off. Left off, it is a one-time import: Settings › School Connection stays empty.
- [ ] I2 The same with the switch on: source, lessons, exams and subjects are right; with groups, another group changes the counts. Add as New: the timetable is there,
  School Connection shows the source and "Last Updated".
- [ ] I3 Replace "…": the alert names the grades and absences that go; Settings › Backup has the automatic copy.
- [ ] I4 Change the calendar, then Refresh Now and pull down: the change arrives, a room you changed yourself stays, a past lesson that left the calendar stays.
- [ ] I5 Cut the calendar to less than half: the question appears, also above an open editor. Not Now changes nothing; Apply Anyway applies.
- [ ] I6 Flight mode, Refresh Now three times: "could not be loaded", then "paused". Online again: Refresh Now works.
- [ ] I7 Revoke the link at its source: "The link no longer works", lessons stay. Replace Link with a new one: updates again, nothing doubled.
- [ ] I8 Leave the app closed overnight, open it: "Last Updated" is new. With luck the phone refreshed in the background; Samsung and Xiaomi may never do it.
- [ ] I9 Refresh Now on a slow network and go to the home screen at once: no error afterwards.
- [ ] I10 Remove Connection, in flight mode too: Keep Lessons keeps them; Delete Lessons takes only what came from the link, your own homework and lessons stay.
- [ ] I11 Restart the phone, update the app: the connection still works. Move to a new phone: the timetable is there, the link is not; adding it again doubles nothing.
- [ ] I12 A student of Masaryk University (IS MU), Charles University (SIS) and a Neptun or USOS university: does their link load at all?
- [ ] I13 Find Your University: choose each country, search "lodzki", "palackeho", "xyz"; Help Page opens the browser.
- [ ] I14 TalkBack: the country, the switch and each step ("Step 1: …") are read; largest text and dark mode on every page.

## J. School connection: EduPage
Sign in only with your own account, never a classmate's. Every state also exists without a network in a debug build (`edupage.*`, PORTING.md).
- [ ] J1 Settings › School Connection › Connect EduPage: the keyboard is open, no capitals or corrections. Type your school's EduPage name, then its website: both lead to
  the classes. A website shows the school right under the field, the keyboard closes; Continue opens it.
- [ ] J2 A name that does not exist: "No EduPage school has this name". Flight mode: "could not reach the school". On a Wi-Fi without internet the answer may take longer
  than half a minute; Cancel works at once.
- [ ] J3 A published school needs no sign-in: class, groups (each split names its subjects), preview with lessons and changes, Add as New.
- [ ] J4 Compare a week with EduPage itself: lessons, rooms, A/B weeks, today's substitutions.
- [ ] J5 Replace "…": the alert names the grades and absences that go; Settings › Backup has the copy. Cancel right after Add: no connection, or a complete one.
- [ ] J6 A school that hides its timetable: "Sign-In Needed"; Import a Photo Instead opens the photo import.
- [ ] J7 Sign in: the password manager offers your password, the keyboard suggests no words. A wrong password: one message, an empty field. Two-step sign-in: confirm in
  the EduPage app, and once with the e-mail code.
- [ ] J8 Sign-in page: a screenshot is refused and the card in the recent apps is empty; on the class page a screenshot works again.
- [ ] J9 Grades, homework and tests are right; each mark appears once. Change Class: still once.
- [ ] J10 Stay Signed In is off until you turn it on. On: a day later the grades still update. Off in Settings: after EduPage signs you out the timetable goes on and the
  grades ask you to sign in.
- [ ] J11 Change a room yourself, add a note and an absence; Refresh Now and pull down: they stay. A lesson the school cancels shows it.
- [ ] J12 Leave the app closed overnight, open it: "Last Updated" is new. Flight mode, Refresh Now three times: the error, then "paused".
- [ ] J13 Sign Out in flight mode, Keep and Delete: the timetable stays connected; Delete takes grades and homework. Your own homework stays.
- [ ] J14 Remove Connection in flight mode: Keep, and after connecting again Delete: no lesson of EduPage is left, in past weeks either. Only a lesson you put a note on
  stays in the past weeks. Connect again: all lessons are back. With Keep, a lesson you deleted yourself stays deleted.
- [ ] J15 Import › EduPage with a connection: "Already Connected", Open Settings.
- [ ] J16 Restart the phone, update the app: still signed in. New phone: the timetable is there, the connection is not; connecting again doubles nothing.
- [ ] J17 TalkBack: the found school is announced, each switch, group and the Beta mark are read. Largest text and dark mode on every page; the disabled Continue is readable.

## K. School connection: MAIS
Never press "Prihlás" or "Odhlás" on a MAIS page. Sign in only with your own account. Steps and the expected texts: `docs/checklists/MAIS_DEVICE.md` (iPhone); the
same on Android, and in addition:
- [ ] K1 Sign-in page: the address of your university with a lock above it, the page is readable, can be zoomed, and the keyboard does not hide the button. **Never tried
  with a real MAIS server.**
- [ ] K2 The phone's password manager may offer to fill in the password: that is the phone, not Tabula. Filling in works.
- [ ] K3 A link in the footer: does not open, one line says so. Recent apps and screenshots: the sheet is hidden on every page.
- [ ] K4 Signed in, "Is this you?": press "No, Sign In Again": the page is empty and asks for the name again. Cancel while it works: nothing is added.
- [ ] K5 Close Tabula from recent apps while the sign-in page is open. Open it again: the sign-in page asks for the name again.
- [ ] K6 Stay Signed In on, restart the phone: still signed in. Off: after closing Tabula one clear message and Sign In; the timetable still updates.
- [ ] K7 Sign Out with Delete, then sign in again: all grades are back. A grade you changed yourself stays as you changed it.
- [ ] K8 TalkBack: the address line, each subject with its choice, the problem and then its way out are read in this order.

## L. School connection: AIS (AiS2, UIS)
Never tried with a real university. Sign in only with your own account. Steps, and what a volunteer sends back (nothing personal): `docs/checklists/AIS_DEVICE.md`
(iPhone); the same on Android, and in addition:
- [ ] L1 Sign-in page: the address line shows your university, or its listed sign-in host; the page looks complete and its button works (pictures and styles from
  other hosts load; if something is missing, note the university). Another host: one message, and nothing opens.
- [ ] L2 A wrong password: the university says so, Tabula asks nothing. Signed in: "Is this you?" with the last three digits.
- [ ] L3 Cancel during the spinner, close Tabula from recent apps on the sign-in page: the next time the page asks for the name again.
- [ ] L4 A message that the answer cannot be read: open the Report, read all of it, share it. It has only the university and field names.
- [ ] L5 Lessons, rooms, odd and even weeks, grades, exam dates and credits are as in AIS. Refresh twice within 15 minutes: no error, the timetable waits.
- [ ] L6 Stay Signed In on: restart the phone, still signed in. Off: after closing Tabula one clear message and Sign In.
- [ ] L7 Sign Out with Delete: lessons, grades, exam dates and the subjects that came with them are gone; your own stay. Sign in again: everything is back.
- [ ] L8 TalkBack: the problem is read first, then its button; each study, subject and switch has a name. Largest text and dark mode on every page.

## M. School connection: Bakaláři
No sign-in. Every state also exists without a network in a debug build (`bakalari.*`, PORTING.md). Steps and the expected texts: `docs/checklists/BAKALARI_DEVICE.md` (iPhone), its
part 2 is for a volunteer with a Czech school; the same on Android, and in addition:
- [ ] M1 Connect with a real school: town, school, class, groups, preview, Add as New. **Never tried with a real school or the real finder.**
- [ ] M2 A school with a port in its address ("…:4443/bakaweb/") and one typed by its address work too.
- [ ] M3 Flight mode and a Wi-Fi without internet: "did not answer" within seconds, then Try Again; Cancel works at once, also while the spinner turns.
- [ ] M4 A school whose certificate has expired: the text about the certificate, and no way to go on. A name that leads into your own network (a home router's name): "not a Bakaláři
  school address".
- [ ] M5 On mobile data (often IPv6 only), and with a VPN or private DNS on: the towns load. A VPN or proxy app with DNS answers of its own works when they are public or in
  198.18.0.0/15; with private ones (10.…, 192.168.…) the app says "not a Bakaláři school address".
- [ ] M6 Leave the app closed overnight, open it: "Last Updated" is new. In the holidays: "empty right now", the lessons stay, and after the holidays it goes on by itself.
- [ ] M7 `bakalari.class-changed`: 3.A (the same class ID under its new name) goes on in the same timetable, your notes stay; 2.A (another class ID, though with
  the old name) makes a new timetable and leaves the first as it is; Cancel changes nothing; Choose Groups is off until then.
- [ ] M8 Import › School System › Bakaláři with a connection: "Already Connected", Open Settings. Find Your University › Czechia › Bakaláři opens the page with Connect.
- [ ] M9 Remove in flight mode: Keep and Delete, as J14.
- [ ] M10 TalkBack: a town is read with its number of schools, groups say which one is chosen, the heading of "No Public Timetable" is a heading. Largest text and dark mode on every page.

## E. Watch (Wear OS)
- [ ] E1 Install the watch app on a watch paired with the phone. Open the phone app: the timetable appears on the watch within a minute. **Never tried: this needs a real pair.**
- [ ] E2 Change a lesson on the phone with the watch app closed: the complication and the tile follow.
- [ ] E3 Complication on your watch face, tile, dimmed screen, crown scrolling.

## F. Accessibility and languages
- [ ] F1 TalkBack: Today, the grid, a lesson, adding a task. Everything has a name and a sensible order.
- [ ] F2 Slovak: Android's own words (Do Not Disturb, Priority, Live updates) match your phone's Settings. Other languages need a native reader.

## Grades and revision
- [ ] G1 Exams tab › Grades: add a grade with a decimal comma and one with a point; the subject and overall averages change.
- [ ] G2 Edit a grade, delete one by swipe and one with "Delete Grade". Finished exam: "Add Grade" takes its name and date.
- [ ] G3 Upcoming exam › Plan Revision: change the number and length, swipe one session away, add. The sessions are in Tasks.
- [ ] G4 Tick a session, then "Change Plan": the ticked one stays, the others are replaced.
- [ ] G5 A session reminds at its start (real phone, app closed). "Remind me" off in the session editor: no reminder.
- [ ] G7 Mark an exam done before its day: its open sessions stay. Mark it done on or after the day: they go.
- [ ] G8 Change a planned exam's subject or move it earlier: the sessions follow; those on or after the new day go.
- [ ] G6 TalkBack on the Grades page and the revision rows: each row is one sentence; tick and delete work from its actions.
- [ ] C1 Credits, normal (university timetable): "Credit-weighted average" under the average, card "Credits earned 9 of 25" with its bar, rows with "6 credits" and, when
      earned, a seal with the word. Secondary timetable: nothing about credits anywhere.
- [ ] C2 Subject editor, Credits (after the defaults): "7,5" and "7.5" both save; "Credits earned" appears only with a number; "61" shows the error and Save is off;
      emptying the field removes the credits. The credits row on a subject's grade page opens this editor.
- [ ] C3 Delete every grade: the Grades page still shows the card. 200 % text, dark mode, German and Japanese: nothing is cut.
- [ ] C4 TalkBack: the card is one sentence ("Credits earned, 9 of 25"), a row ends with "6 credits, Earned", the credits row says what a tap does.
- [ ] C5 MAIS (real account): the university's credits are on your own subjects, earned after A to E or a completion. Change one by hand, refresh: it stays. Choose another
      subject for a school subject: its credits move along. Sign Out with Delete clears only what MAIS wrote.
