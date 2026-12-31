# MAIS owner test: Trnava University (grades, exam dates, subjects)

Why: Tabula can read MAIS grades and exam dates only after it has seen the real pages. Nobody on the team has seen them yet.
This list collects them once, from your own account, without your password ever being recorded. Spec: `docs/specs/SCHOOL_SYNC_MAIS.md` §2.

Time: about 45 minutes, plus four short checks spread over two hours (step 9).
You need: a computer with Chrome or Edge, your Trnava MAIS sign-in, a text editor.

**Never press "Prihlás" or "Odhlás"** on any exam page. They sign you on or off a real exam date. Do not press "Uložiť", "Zapísať"
or any other button that saves something. Looking, choosing filters and opening pages is fine.

## 1. Sign in first, then open the developer tools
1. Open `https://student.truni.sk/student/login.mais?site_preference=mobile`.
2. Sign in as usual.
3. Only now press F12 and open the **Network** tab. Tick **Preserve log**.
   (If developer tools are open while you sign in, the password ends up in the recording.)
4. Write down every menu item you see, in order, with its address (hover or open it).

## 2. Grades
1. Open the page with your grades (in the mobile version it is probably "Index"; in the normal version look for "Index", "Hodnotenie"
   or "Výsledky").
2. Write down: the address in the address bar, the column names exactly as written, and whether there is a term or year picker or an
   export button. Also write down where your name appears on the page (top bar, heading): Tabula reads a page only when it shows
   that the page is yours.
3. In Network, click the top `.mais` request of this page → **Response** → select all → copy into a new file `index.html`.
4. Also note the request method (GET or POST) and, for POST, the form field names under **Payload**.

## 3. Exam dates
1. Open **Termíny › Prihlásenie**. Choose "Všetky" and "Všetky termíny" so that every date is listed.
2. Write down the address and the column names. **Do not press Prihlás or Odhlás.**
3. Copy the response into `terminy.html` as in 2.3. Note method and form fields.

## 4. Enrolled subjects
1. Open the page that lists your subjects (try "Zápis" or "Štúdium"). Do not submit anything.
2. Write down address and column names; copy the response into `predmety.html`.

## 5. Timetable
1. If there is a "Rozvrh" item, open it. Look for "Export do iCal".
2. Write down whether it gives a file or a link, and what the file is called. Do not share the file yet.

## 6. Normal version
1. Switch to "Normálna verzia" (link at the bottom or top of the page).
2. Repeat 2 to 4 there. Save as `index-normal.html`, `terminy-normal.html`, `predmety-normal.html`.
3. Write down what only one of the two versions shows.

## 7. Session length
1. Leave one MAIS page open and do nothing. After 15, 30, 60 and 120 minutes, reload it (F5) once.
2. Write down the first time the sign-in page appears instead of your page.
3. Close the browser completely and open the page again: are you still signed in?
4. Sign in on your phone too, then reload the computer's page: is the computer still signed in?

## 8. Clean the files before sharing
Open each saved `.html` file in the text editor and replace (search and replace, all occurrences):
- your first name, last name and any other person's name → `Meno Priezvisko`
- your login / TUID, e-mail, address, phone number → `x`
- birth number, the 10-digit student number, variable symbols, IBAN → `0000000000`
- anything after `jsessionid=` up to the next `"` or `?` → `X`
- lines that start with `Cookie:` or `Set-Cookie:` → delete them

Keep tags, `id`, `name`, `class` attributes, column names and dates. You may change grades if you want.
Then search each file again for your surname and your login: there must be no hit.

## 9. End the session
Close the browser. Then remove the site's cookies: Settings › Privacy › Cookies and site data › See all site data › search
`truni.sk` › delete. (No button on a MAIS page is needed for this.)

## 10. What to send
- The cleaned files: `index.html`, `terminy.html`, `predmety.html` and the `-normal` versions.
- Your notes: menu items with addresses, column names per page, methods and form fields, the session times from step 7.
- For the timetable: which group page in the faculty PDF (`4z.pdf`) matches your week, and what you change by hand.
- Do not send a HAR file unless asked. If one is needed: record it after sign-in, export it with "Export HAR (sanitized)", and clean it
  as in step 8 (it still contains every page).

## Result (filled in by the team)
| Page | Address | Method | Columns | Parser written |
|---|---|---|---|---|
| Grades | | | | no |
| Exam dates | | | | no |
| Subjects | | | | no |
