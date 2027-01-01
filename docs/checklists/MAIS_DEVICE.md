# MAIS na iPhone (manuálne; nič z toho ešte nebežalo na zariadení)

## Pre vlastníka: známky a termíny z vašej univerzity (10 minút)
**Nikdy nestláčajte „Prihlás“ ani „Odhlás“** na stránke MAIS, ak sa vám v aplikácii zobrazí. Tabula sama nič také neposiela.

1. Tabula › Nastavenia › Prepojenie so školou › **MAIS** › Univerzita: **vaša univerzita**.
   Pod menom má byť: „Známky a termíny skúšok po prihlásení“. Sekcia Rozvrh hovorí: „Táto univerzita nezverejňuje rozvrh v MAIS.“
2. **Prihlásiť sa do MAIS**. Otvorí sa stránka univerzity; hore musí byť adresa vašej univerzity so zámkom.
   Prihláste sa ako zvyčajne (meno a heslo píšete priamo na stránku univerzity).
3. „Ste to vy?“ ukazuje vaše meno. Skontrolujte ho. Prepínač „Zapamätať prihlásenie“ nechajte **vypnutý** (prvý test).
   Klepnite **Áno, som to ja**.
4. „Kam sa to uloží“: vyberte svoj rozvrh (ten, ktorý ste si urobili sami alebo z fotky). Obe prepínače (Známky, Termíny skúšok) zapnuté.
   **Pokračovať** (trvá to asi 10 – 20 sekúnd).
5. „Predmety“: hore sú predmety nájdené vo vašom rozvrhu, dole tie, ktoré Tabula nenašla. Pri každom skontrolujte, kam pôjde
   (klepnutím zmeníte: váš predmet / Pridať ako nový / Preskočiť). **Zapíšte si, ak niečo priradila zle.**
6. Náhľad: počet známok a termínov. **Pridať**.
7. Porovnajte so stránkou MAIS v prehliadači: známky (písmeno, dátum), termíny, na ktoré ste prihlásení. Zapíšte si rozdiely
   (bez mien a známok, len „chýba 1 známka z LS“ a pod.).
8. Nastavenia › MAIS › **Predmety**: zmeňte jeden predmet na iný a **Pokračovať**: známky sa presunú.
9. Zatvorte Tabulu úplne (potiahnutím v prepínači aplikácií), otvorte ju znova a dajte **Obnoviť teraz**: má prísť
   „Prihlásenie do MAIS skončilo. Prihláste sa znova.“ a tlačidlo Prihlásiť sa (bez „Zapamätať prihlásenie“ sa prihlásenie nepamätá).
10. Prihláste sa znova cez to tlačidlo a teraz v Nastaveniach zapnite **Zapamätať prihlásenie**. Zatvorte a otvorte Tabulu: obnovenie
    funguje bez prihlásenia. Skúšajte ďalšie dni, kým MAIS prihlásenie neukončí, a zapíšte si, po akom čase (otázka M-2).
11. Na konci: **Odhlásiť sa** › „Ponechať známky a termíny skúšok“ alebo „Zmazať…“. Vaše predmety musia zostať.

Pošlite: čo sa líšilo od MAIS (bez údajov), kroky, ktoré boli nejasné, a po akom čase MAIS prihlásenie ukončil.

---

Spec: docs/specs/SCHOOL_SYNC_MAIS.md §4 (app). Security list: research `privacy/SECURITY_REQUIREMENTS.md` (S7 web view).
Every screen also exists as a network-free DEBUG route on the made-up "Univerzita Vzorová v Demove" and student "Alex Vzorový"
(`-TabulaSeed university -TabulaScreen <route>`): `mais.page`, `.page-sign-in-only`, `.faculty`, `.groups`, `.file-groups`, `.preview`,
`.offline`, `.sign-in` (made-up sign-in page, no web view), `.confirm`, `.target`, `.subjects`, `.student-preview`, `.connected`,
`.connected-student`, `.problem-session`, `.problem-paused`. In a seed run the real sheets also talk only to the made-up university.

## A: timetable without sign-in (a TUKE, Prešov, SZU, AOS, APZ student)
1. Settings › School Connection: a "MAIS" section (Connect MAIS) under EduPage.
2. MAIS page: University picker (a long list pushed as a page); each name has one line saying what it offers. Picking one shows
   Timetable (Connect Timetable, or "does not publish its timetable") and Grades and Exam Dates (Beta).
3. Connect Timetable: spinner, then Faculty, Term, Programme, Year as the portal asks (a single choice is taken without asking);
   a list longer than 12 has a search field. Back to Faculty and another faculty: the term list again (a new start, no wrong page).
4. Groups (portal): none, one or several; "None" = recommended study plan. Then the groups inside the file (1. skupina, …): Continue
   stays off until each list has one.
5. Preview: name (programme · term), From <university>, lessons, exams, subjects; Add as New; Replace asks first (backup in Settings ›
   Backup, label `mais`).
6. Refresh Now; pull to refresh; Last Updated moves. Flight mode + Refresh Now three times: the problem, then "paused".
7. Remove Connection… › Keep Lessons / Delete Lessons from MAIS.

## B: grades and exam dates (any MAIS university with a sign-in page)
8. The web view shows the university host with a lock at the top; a "#" link on the page works; a footer link to another site is
   not opened and says "Tabula opens only your university’s pages here"; only a sign-in that moves to another site says "signs in
   on another site" (single sign-on: report which university).
8b. On the university's sign-in page tap a link that leads to another site (the footer, the vendor's name): it does not open,
   one short line says so, the sign-in page stays. If the university signs in on another site (single sign-on, the address
   changes to another host after Sign In): "signs in on another site"; note the university and the host it went to.
8a. Sign in and tap Cancel while the spinner runs: nothing is added. "No, Sign In Again": an empty sign-in page. The app switcher
   on "Is this you?" and on the preview: covered.
9. After sign-in the web view is gone; "Is this you?" shows the name; "No, Sign In Again" shows an empty sign-in page (signed out).
10. App switcher while the sign-in page is open: covered (S21).
11. Where It Goes: default = the MAIS timetable when A is connected for the same university, else the active timetable. The
    connected page says "To use another timetable, sign out and connect again."
12. Subjects: all of them once; a wrong automatic match is visible (school name + code on the left, your subject on the right).
13. Settings: Signed In As, Into Timetable, Grades / Exam Dates switches, Stay Signed In, Subjects, Last Updated, Sign Out.
14. Stay Signed In off, app closed and opened: Refresh Now says the sign-in ended, Sign In is offered, the timetable (A) still
    refreshes, no further automatic attempts.
15. Delete the app and install again: MAIS page is empty (Keychain item removed at first launch).

## Every screen
- States: nothing connected, A only, B only, both, each problem row, notices ("left out", "more grades at the next refresh").
- Dynamic Type XXL and the largest accessibility size: nothing cut off; the bottom buttons stay reachable; the university picker rows wrap.
- Dark mode; German and Ukrainian (longest: Sign Out dialog buttons, "How It Works" texts); Slovak/Czech; Japanese/Chinese.
- VoiceOver: the address line reads host with lock; option rows say "selected"; the Beta badge is read with the section header.
- The disabled main button (Continue with no file group) is readable in light, dark and Increase Contrast.
