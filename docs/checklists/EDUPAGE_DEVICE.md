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
3. School page: no country choice; under the field ONE line ("Name in EduPage, or your school's website; both work."), no
   example address anywhere is blue or tappable (also the placeholder "www.mojaskola.sk", which is not cut off); countries, where to
   find the address, what is opened and "not affiliated" are behind the "How It Works" row at the end; Continue is off while the
   field is empty; the keyboard has no autocorrect or capitals.
3a. The disabled main button ("Continue", "Sign In", "Add as New") is readable (grey label, grey capsule with a thin outline) in
   light, dark and Settings › Accessibility › Increase Contrast; enabled it is the blue prominent button.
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
31. The result appears directly under the field, the keyboard closes, VoiceOver reads "Your School on EduPage, <address>" (or
    "EduPage Not Found…"). One school found: Continue opens it (same as tapping the row). Several: Continue stays off until one
    is tapped. None: Continue is off; editing the address clears the result and turns Continue on again (no repeated search).
32. A name only on the website and not confirmed by EduPage: its row says "Found on the school's website; check that it is your
    school" (route `edupage.lookup-unconfirmed`). Slovak: "EduPage sa nenašiel" (masculine).
33. Signed in, the school still shows no timetable: title "Timetable Not Available" ("Rozvrh nie je dostupný"), not "Sign-In Needed"
    (route `edupage.signed-in-private`).
34. Preview › Add as New, then Cancel right away: no connection appears in Settings (if the change was already applied, it
    stays complete). A refresh running in Settings does not block swiping the sheet down.

35. Back from an opened school, type another one, tap "My School Needs Sign-In": the sign-in page shows the school field with what you
    typed (not the earlier school), and the sign-in goes there.
36. Sign in again with "Stay signed in" off: Settings shows Stay Signed In off (an older saved password is gone). Add fails once (e.g.
    storage full) and Add again: "Stay signed in" is still honoured.
37. Second factor: tap "Send a Code by E-mail" while EduPage still asks to wait: the wait message appears and confirming in the EduPage
    app still finishes the sign-in.
38. Change Class with the phone just unlocked and the session gone: you stay signed in (Settings still shows the account).

## Leave
18. Remove Connection… › Keep Lessons: lessons stay, the section offers Connect EduPage again. In flight mode too.
19. Connect again › Remove › Delete Data from EduPage: lessons, changes and subjects from EduPage go, last weeks too; a lesson or
    homework you added yourself stays; a school lesson with your note, bring list or own day change stays only in the past weeks
    (ends yesterday); the backup made before Replace stays.
19a. Connect the same class again: the lessons are back. With storage full, Delete shows "could not save the deletion" and the
    connection stays.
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
