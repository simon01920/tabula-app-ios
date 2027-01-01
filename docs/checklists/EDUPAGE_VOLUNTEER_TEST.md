# EduPage volunteer test (sign-in, marked Beta)

Spec: `docs/specs/SCHOOL_SYNC.md` §4 (open point SS-2). Tabula's EduPage sign-in, second factor, grades and homework were built from
other people's open-source code; nobody on the team has an EduPage account. This run tells us whether they work. Wanted: **one pupil**
(ideally one with a second factor turned on) and, separately, **one parent** with two children at the same school.

**Safe by design.** Everything happens on your own iPhone, between Tabula and your school's EduPage (`<school>.edupage.org`).
Your name, password, grades and homework are never sent to the developer or to any other server. Do **not** send screenshots that
show your name, grades, homework texts, a code or a password. Answer every row with a tick, a number, or yes/no only.

Use a Tabula build you got from the developer (TestFlight or a local install). If something looks wrong, stop and write which row.

## 0. Before you start
- [ ] 0.1 Your school's EduPage address (only write the part before `.edupage.org` if you agree; it is not needed for the test).
- [ ] 0.2 How do you usually sign in to EduPage: name + password / Google / Microsoft / other? (Google and Microsoft sign-in are not
      supported: if that is the only way, stop here and tell us — that is a useful answer too.)
- [ ] 0.3 Is a second factor (confirm in the EduPage app, or a code by e-mail) turned on for you? yes/no.

## A. Sign in
- [ ] A1 Settings › School Connection › Connect EduPage › "My School Needs Sign-In". Type the school name, your name and password.
      Leave **Stay Signed In off**. Tap Sign In. What happened: next page / "The password is not correct" / "EduPage does not know this
      name" / "EduPage wants an extra check" / another message (copy the message, not your data)?
- [ ] A2 With a second factor: did "Confirm the sign-in in the EduPage app on …" appear? After confirming in the EduPage app, did
      Tabula go on by itself within ~10 seconds? yes/no. Try once with "Send a Code by E-mail": did the code arrive, and did
      Confirm Code work? yes/no.
- [ ] A3 Did a page "Choose Account" appear? How many rows, and are they your schools / children (yes/no)?
- [ ] A4 "What to Get": all switches on. Continue. Did the class list (or your class's groups, or the preview) appear? yes/no.

## B. Preview (do not add yet)
- [ ] B1 Pick your class and groups. Numbers shown: lessons ___, changes ___, grades ___, homework ___, tests ___, left out ___.
- [ ] B2 Compare with the EduPage app or website, without writing any grade down:
      grades: does the **count** match this half-year? yes/no. Homework: same count as in EduPage for the last month and the next
      four months? yes/no. Tests: same? yes/no.
- [ ] B3 Do you have a grade that is a word or a symbol ("2-", "A", "splnil")? It should be counted under "left out". yes/no.
- [ ] B4 Do you have a points or percent grade? Did it arrive (count) in a subject that has no normal marks? yes/no.

## C. Add and use
- [ ] C1 Add as New. Is the timetable right for this week (rooms, a substitution, a cancelled lesson)? yes/no, and which kind was wrong.
- [ ] C2 Grades tab: are the averages the same as in EduPage (just yes/no per subject, no values)?
- [ ] C3 Tasks and Exams tabs: do the homework and tests have the right due dates? yes/no.
- [ ] C4 Next day: open Tabula. Settings › School Connection › EduPage shows "Last Updated" today? yes/no. Any problem row?
- [ ] C5 After how many days did Tabula say "You were signed out of EduPage. Sign in again."? ___ days (or "not yet after a week").
- [ ] C6 Settings › School Connection › EduPage › turn **Stay Signed In** on (it asks you to sign in once more). When EduPage signs you
      out the next time, did Tabula sign in again by itself? yes/no. (With a second factor it cannot and should ask you instead.)
      Then turn it **off** there: does the next sign-out ask you to sign in again (the saved password is gone)? yes/no.

## D. Parent account (only parents)
- [ ] D1 With a parent account Tabula gets only the timetable for now (grades and homework are switched off on purpose: it cannot
      yet check which child a page belongs to). Did "What to Get" say so, and are grades/homework off? yes/no.
- [ ] D2 Did "Choose Account" list each child, or only you? (number of rows only)

## E. Leave
- [ ] E1 EduPage screen › Sign Out › Delete Grades and Homework: are the grades, homework and tests from EduPage gone, and the
      timetable still there? yes/no.
- [ ] E2 Remove Connection… › Delete Data from EduPage: is the EduPage timetable gone and your own homework still there? yes/no.
- [ ] E3 Delete Tabula and install it again: School Connection shows "Connect EduPage" (you are signed out)? yes/no.

Note: grades, homework and tests imported from EduPage become ordinary Tabula data on your phone, so they are part of iCloud sync
(when it is on) and of Tabula's automatic backups, like the grades you enter yourself. Remove the connection with "Delete Data from
EduPage" to take them out again.

Send back only this list with ticks, numbers and yes/no. Thank you!
