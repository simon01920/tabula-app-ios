# EduPage on the iPhone (manual; nothing below has run on a device yet)

Spec: docs/specs/SCHOOL_SYNC.md §3–§6. Security list: research `privacy/SECURITY_REQUIREMENTS.md`.
Use a school that publishes its timetable (see the research file `edupage.md`); never sign in with another person's account.
Every screen below also exists as a network-free DEBUG route on the made-up school `demo-school` (`-TabulaSeed secondary
-TabulaScreen <route>`): `edupage.school`, `.not-found`, `.offline`, `.private`, `.nothing`, `.classes`, `.groups`, `.week`,
`.preview`, `.sign-in`, `.wrong-password`, `.captcha`, `.second-factor`, `.accounts`, `.parts`, `.preview-signed-in`, `.connected`,
`.connected-public`, `.problem-session`, `.problem-groups`, `.problem-private`, `.problem-paused`, `.problem-parts`,
`.signed-in-private`. The routes only run with `-TabulaSeed` (they never write live data). In a seed run the real sheet
(Settings › School Connection › Connect EduPage) also talks only to `demo-school`, whatever is typed.

## Connect a published timetable (no sign-in)
1. Settings › School Connection: an "EduPage" section with Connect EduPage, above Calendar Link.
2. Import Timetable (Timetable ⋯ › Import, or Settings › Import): a "School System" section with EduPage. In onboarding it is
   absent (no timetable to write into yet).
3. School page: no country choice (every EduPage address is <school>.edupage.org); the footer says "For schools in Slovakia and
   Czechia. Other countries are in the works."; the field takes the EduPage name, the EduPage address or the school's website (no fixed
   ending); Continue is off while the field is empty; the keyboard has no autocorrect or capitals.
4. Type "nonsense!": "Enter the EduPage name of your school…". Type a name that does not exist: "No EduPage school has this
   name…". Flight mode: "Tabula could not reach the school…".
5. A published school: the class list with search ("b" finds the B classes; no match shows the system "No results").
6. A class with groups: one inline picker per split with "None"; Continue. A class without groups goes straight to the preview.
7. A class whose lessons alternate A/B: either straight on (the week was found) or "This Week Is" with A/B.
8. Preview: class name, From <host>, groups, lessons, changes in the next two weeks, the subjects; "left out" only when something was;
   "Also Get Grades and Homework" with the Beta badge.
9. Add as New: the sheet closes, the Timetable tab shows the class; Settings › School Connection shows the host and class.
10. Again with another timetable active › Replace “…”: the alert names the grades and absences that go; a
    `…-edupage.tabulabackup` appears in Settings › Backup.

## Private school, nothing published
11. A school that asks for sign-in: "Sign-In Needed" with Sign In (Beta) and Import a Photo Instead; the photo button opens the
    photo import (from Settings) or returns to the import choices (from Import).
12. A school without a visible timetable: "No Timetable Published", photo first, Sign In second.

## Refresh
13. Settings › School Connection › EduPage: pull down or Refresh Now; Last Updated moves; a change at school (substitution)
    appears in the Timetable within the next two weeks.
14. Edit a lesson's room in Tabula, refresh: your room stays. Mark an absence on a past lesson, refresh: it stays.
15. Close the app, wait over 6 hours, open it: a refresh runs by itself. Flight mode + Refresh Now three times: the problem row,
    then "Automatic updates are paused…".
16. Delete the EduPage timetable in Timetables, refresh: "The timetable of this school connection was deleted…".
17. (Only if it happens) the school changes its groups: "The groups of your class have changed…" and Choose Groups opens the
    groups page again.

24. With a connection, Import Timetable › EduPage: "Already Connected to EduPage" with Open Settings (no second connection).
25. Signed in, the grades page answers "signed out" (wait for a real expiry, or sign out on the EduPage website): the timetable is
    still updated; the problem row says grades, homework and tests are not; Sign In is offered; automatic updates go on.
26. Settings › EduPage › Stay Signed In off: the next expiry asks for the password again (the saved one is gone).
27. Change Class while signed in: each grade appears once (the old class's copies go, a grade you changed stays).
28. Back on the sign-in page: the password field is empty when you return. A new school name after Back starts at the class list.
29. Lock the phone and wait for a background refresh: nothing changes and no problem row appears; unlocked and opened, it refreshes.

30. A school with its own website: type "www.<school>.sk" (or paste it from the browser): "Your School on EduPage" shows
    <name>.edupage.org; tap it: the class list. The same with the EduPage name and the EduPage address. A website without EduPage:
    "EduPage Not Found" with the photo import. (Routes: `edupage.lookup-found`, `.lookup-choose`, `.lookup-none`.)

## Leave
18. Remove Connection… › Keep Lessons: lessons stay, the section offers Connect EduPage again. In flight mode too.
19. Connect again › Remove › Delete Data from EduPage: lessons, changes and subjects from EduPage go; a lesson or homework you
    added yourself stays; the backup made before Replace stays.
20. Delete the app, install again: School Connection is empty (Keychain items were removed at the first launch).

## Every screen (school, private, nothing, classes, groups, week, preview, sign-in, second factor, accounts, what to get,
## connected, Sign Out and Remove dialogs, the "much smaller answer" alert)
- States: empty (no connection), normal, long text (a long class name, many groups, a long host), each problem row.
- Dynamic Type XXL and the largest accessibility size: nothing cut off, the bottom buttons of the preview stay reachable.
- Dark mode: the Beta badge and the ".edupage.org" ending stay readable.
- German (longest strings) and Slovak/Czech: buttons wrap, no truncation (`edupage.photoInstead`, `edupage.preview.signIn`).
- Japanese and Chinese: line breaks in the footers.
- VoiceOver: the school field reads "School" (the ending is part of the explanation, not read twice); every toggle, picker and
  button has a name; the preview counts read as sentences; the Beta badge is read after the title.

## Sign-in (only with your own account; see EDUPAGE_VOLUNTEER_TEST.md for a full run)
21. The password field offers the password manager; Stay Signed In is off by default; the footer changes with the switch.
22. A wrong password: "The password is not correct." and the field is empty again; exactly one try was made.
23. App switcher while on the sign-in or second-factor page: the page is covered.
