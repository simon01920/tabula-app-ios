# AIS volunteer test (AiS2 and UIS)

Spec: `docs/specs/SCHOOL_SYNC_AIS.md`. Tabula's AiS2 and UIS readers were written from other people's open-source code; nobody on the
team has seen a signed-in answer. These steps collect real answers so the readers can be checked. Wanted: **one AiS2 student**
(ideally one at Comenius University and one at another AiS2 university) and **one UIS student** (STU, SPU, TU Zvolen or Paneurópska).

Do everything on your own computer, in a desktop browser (Chrome, Edge, Firefox or Safari), signed in as yourself. Nothing here
changes anything in AIS: you only open pages you already use. Do **not** click "Prihlásiť", "Odhlásiť", "Zapísať" or any other
button that registers or signs you out of something while the developer tools are open.

Every row: tick it, or write what you saw in `notes.txt`.

## 0. Before you start
- [ ] 0.1 Sign in to AIS **first**, then open the developer tools (F12, or Safari › Develop › Show Web Inspector). If the tools are
      open while you type your password, the password can end up in what they record.
- [ ] 0.2 In the tools, open the **Network** tab and tick "Preserve log" (Firefox: "Persist Logs").
- [ ] 0.3 Never save or send a whole "HAR" file and never copy request or response **headers**: they hold your session.
      Copy only the **Response** of single requests, as described below.
- [ ] 0.4 Make a folder `ais-test` and a text file `notes.txt` in it.

## A. AiS2 (ais2.<university>.sk)
- [ ] A1 Write in `notes.txt`: university, faculty, year of study, which browser, and whether you signed in through a separate page
      (Comenius: idp.uniba.sk). Comenius: was there a second step (code, app, SMS)? Yes/no.
- [ ] A2 In the Network filter box type `rest`. Open **Môj rozvrh** (My timetable). Click the request whose address contains
      `apps/rozvrh/data`.
      - Headers tab: copy only the **Request URL** (including everything after `?`) and the **Request Method** into `notes.txt`.
      - Response tab: copy everything, paste into `ais2-rozvrh.json`.
- [ ] A3 Compare the file with the screen and write in `notes.txt`:
      - How many lessons the screen shows in a week, and whether the file has the same number.
      - Pick one lesson and write its day on screen (e.g. Monday) and the value of `den` (or `dayOfWeek`) for it in the file. This
        tells whether 1 means Monday or Sunday.
      - Lessons only in **odd or even weeks** (nepárny/párny týždeň): which ones, and what the file says for them (copy the
        field name and value, e.g. `"pravidelnost": "…"`).
      - Does the file list lessons that are **not yours** on screen (another group, a subject you dropped)? If yes, write which,
        and the **names** of the fields that differ for them (e.g. `skupina`, `stav`), not their values.
      - Is "odd week" counted by the **calendar week number** (week 41, 43 … of the year) or by the **week of the semester** (1st, 3rd
        … teaching week)? If the page or your faculty's calendar says, write which, and today's week number on both counts.
      - **Block teaching** or one-off lessons (only on certain dates): which ones, and their dates on screen.
      - A lesson in another building or a room that changed: which one.
      - Is there any **export, calendar or iCal** button in Môj rozvrh? Where?
- [ ] A4 If the timetable lets you pick a semester or academic year, switch it once and note whether a new `apps/rozvrh/data`
      request appears and how its address differs (only the part after `?`).
- [ ] A5 Open your study overview (**Štúdium**, the list of your studies and enrolment sheets). Save the Response of the request
      ending in `student-predmety/studia` as `ais2-studia.json`.
- [ ] A6 Open your grades (**Hodnotenie** / **Známky** for the current year). Save the Response of `student-predmety/znamky/<number>`
      as `ais2-znamky.json`. In `notes.txt`: does any subject show something other than A, B, C, D, E, FX (for example a passed
      credit, "absolvoval", "P", "Z")? Which text, and what the file says for it.
- [ ] A7 Open your exam dates (**Skúšky** / **Termíny hodnotenia**). Save the Response of `student-predmety/skusky/<number>/v2` (or
      without `/v2`, write which) as `ais2-skusky.json`. In `notes.txt`: which exam dates you are **registered** for on screen.
- [ ] A8 If the start page shows notices or term dates, save the Response of `student-predmety/upozornenia/<number>` as
      `ais2-upozornenia.json`.
- [ ] A9 Click the request `apps/get-access-token` (filter `token`). Write its **Request Method** (GET or POST) and the **Status**.
      Do not copy its headers.
- [ ] A9b Click the request `apps/rozvrh/data` again, open **Cookies** (Chrome: the Cookies tab of the request; Firefox: Cookies).
      Write only the **names** of the cookies sent (e.g. `JSESSIONID`, `XSRF-TOKEN`, `BIGipServer…`), **never their values**.
- [ ] A10 Open the **Sources** / **Debugger** tab, open `apps/student/sk/main.js`, search (Ctrl+F / Cmd+F) for
      `retrieveAccessToken`. Is it found? Copy about 200 characters around it into `notes.txt` (this file is public, it holds no
      personal data).
- [ ] A11 Session length: leave the AIS tab idle and reload Môj rozvrh after 15, 30, 60 and 120 minutes. When does it ask you to
      sign in again? Sign in on your phone in between: does the computer session end?
- [ ] A12 After AIS asks you to sign in again (or after you sign out), reload the `apps/rozvrh/data` address from A2 in the same
      tab and write its **Status** (for example 401 or 302) and, for a 302, the start of its **Location** (only the address, no
      values after `?`).
- [ ] A13 Comenius only: the next day, does idp.uniba.sk sign you in again without a password?

## B. UIS (is.stuba.sk, is.uniag.sk, is.tuzvo.sk, is.paneurouni.com)
- [ ] B1 Write in `notes.txt`: university, faculty, year, browser, and whether you use the second factor (SMS or app) and the
      "safe device (30 days)" box.
- [ ] B2 Open **Osobný rozvrh** (Personal timetable). The address contains `rozvrh_student=<number>` and `format=html`. Change
      `format=html` to `format=json` in the address bar and press Enter. Save the page (Ctrl+S / Cmd+S, "page source" or "raw")
      as `uis-rozvrh.json`.
- [ ] B3 Add `;typ_vypisu=konani;konani_od=1.12.2026;konani_do=31.12.2026` to the end of that address (keep `format=json`), press
      Enter and save as `uis-konani.json`. Pick a range that has a day off (rector's or dean's day) or block teaching if you know one,
      and write the range you used.
- [ ] B4 Compare with the normal timetable page and write in `notes.txt`:
      - Lessons in **odd or even weeks**: which ones, and the values of `week`, `periodicity` and `note` the file has for them.
      - Lessons whose type is not "Prednáška" or "Cvičenie" (lab, consultation, seminar): the `typeName` value.
      - Lessons in another campus: the `campus` and `isDefaultCampus` values.
      - Does `uis-konani.json` list **every** lesson in the range (also the weekly ones), or only the block and one-off ones?
        This decides whether Tabula may cancel a lesson that is missing there.
      - What `daysOff` holds when the range has a day off (copy that part only).
- [ ] B4b In the Network tab, click the `rozvrhy_view.pl` request, open **Cookies** and write only the cookie **names** (never values).
      Also: is "odd week" the calendar week number or the semester week (see A3)?
- [ ] B5 Open the UIS start page (`/auth/`) and search the page source (Ctrl+U, then Ctrl+F) for `rozvrh_student`. Found on the
      start page? If not, on which page (menu path) is the link to your personal timetable?
- [ ] B6 Repeat A11 and A12 for UIS (reload the address from B2). With the second factor and "safe device" ticked: what is asked
      the next day?

## C. Remove personal data (before sending anything)
Open each file in a plain text editor and use Find & Replace. Keep the structure, the **field names** and codes such as `RSP`,
`TYZ`, `A`–`FX`, dates, times, room codes and subject codes and names exactly as they are; they are what we need.
- [ ] C1 Replace every name of a person (yours, classmates, teachers) with `Person A`, `Person B`, …, the same person always with
      the same letter.
- [ ] C2 Replace your student number, login, `rozvrh_student` number, study and enrolment sheet numbers and any other personal ID
      with made-up numbers **of the same length** (e.g. `91984` → `12345`), the same number always with the same replacement.
- [ ] C3 Delete e-mail addresses, phone numbers, birth dates, birth numbers (rodné číslo), addresses, photo links, payment and
      bank data.
- [ ] C4 Make sure no file and no note contains `JSESSIONID`, `UISAuth`, `AISAuth`, `Cookie` or `Set-Cookie` with a value after it.
      If one does, delete that value.
- [ ] C5 Search every file once more for your surname, your login and your student number. Nothing found = done.

## D. What to send
Files: `notes.txt`, then whichever you have of `ais2-rozvrh.json`, `ais2-studia.json`, `ais2-znamky.json`, `ais2-skusky.json`,
`ais2-upozornenia.json`, `uis-rozvrh.json`, `uis-konani.json`. Send them privately to the Tabula team the way they asked you to.
Never post them in a public place (the project repository is public). Afterwards you may sign out of AIS and close the tools.

## E. For the team: what each file settles
| File | Checked against | Open question it answers |
|---|---|---|
| `ais2-rozvrh.json` | `AiS2.decodeTimetable` | real field names (only ais-euba's guesses so far), `pravidelnost` codes for odd/even weeks, date format, `typ` codes beyond RSP/RSC/RSS, request parameters |
| `ais2-studia.json` | `AiS2.decodeStudies` | `zapisneListy` shape, `akRok` format |
| `ais2-znamky.json` | `AiS2.decodeGrades` | grade codes beyond A–FX, `hodnotenieDatum` format, credits field name |
| `ais2-skusky.json` | `AiS2.decodeExams` | the v2 fields besides those ais2-exam-watcher uses; how a registration is marked |
| A9, A10, A12 notes | `AiS2.tokenHeader`, `AISAnswer` checks | token request method, main.js pattern, dead-session status |
| `uis-rozvrh.json` | `UIS.decodeTimetable` | meaning of `week` and `periodicity`; `note` wording |
| `uis-konani.json` | `UIS.decodeDated` | whether weekly lessons are listed (cancellations), `daysOff` shape |
| B5 note | `UIS.studentID(inPage:)` | which page holds the `rozvrh_student` link |
Run each file through the decoder in a scratch test (never commit the files, even cleaned). A refusal lists the unknown field
names: add them to the decoder with the volunteer's notes as the source, then turn the cleaned shape into a hand-written test.
