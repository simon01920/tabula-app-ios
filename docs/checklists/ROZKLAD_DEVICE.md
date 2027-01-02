# ПС-Розклад on the iPhone (manual; nothing below has run on a device yet)

Spec: `docs/specs/SCHOOL_SYNC_ROZKLAD.md` §4a. Part 1 is for the developer with the network-free debug routes; part 2 is for a
student volunteer at a Ukrainian university that uses ПС-Розклад (in Ukrainian, nothing personal reported). The browser-only test
of the export itself is `ROZKLAD_VOLUNTEER_TEST.md`.

Debug routes (`-TabulaSeed university -TabulaScreen <route>`, invented "Прикладний університет" at `dekanat.example` of
`RozkladFixtureWire`; they never write live data): `rozklad.address`, `rozklad.group`, `rozklad.subgroups`, `rozklad.preview`,
`rozklad.problem`, `rozklad.connected`, `rozklad.group-changed`. In a seed run the real sheet also talks only to the invented server.

## Part 1: developer (debug routes and a seed run)
### Entries
1. Settings › School Connection: a "PS-Rozklad" section (below Bakaláři) with "Connect to PS-Rozklad" and its footer; connected, the
   server name and the group, opening the connection page.
2. Import Timetable › School System: EduPage, Bakaláři and PS-Rozklad. Connected, PS-Rozklad shows "Already Connected to
   PS-Rozklad" › Open Settings. In onboarding the section is absent.
3. Find Your University › country Ukraine (Україна): "Connect Directly" with one row "ПС-Розклад" and "Public timetables of Ukrainian
   universities, no sign-in"; no guide list below; searching "rozklad" or "розклад" finds it; other countries have no such row.
   With the phone in Ukrainian and region Ukraine, Ukraine is preselected.

### Connect sheet, every page
4. Address (`rozklad.address`): URL keyboard, no autocorrect or capitals, focus on open; Continue off while empty; the placeholder
   and the footer example are not links. "How It Works" opens three lines (what is read, privacy, "not affiliated with
   Politek-SOFT").
5. Typed values: `http://dekanat.example` → its own page "Not a Secure Address" with "Import a Photo or Calendar File";
   `192.168.1.10` → alert "not the address of a timetable server", the page stays; a pasted link with a path
   (`https://dekanat.example/cgi-bin/timetable.cgi?n=700`) works. Flight mode → alert "did not answer", nothing else changes.
6. Groups (`rozklad.group`): the search field is always visible; 46 invented groups with their faculty under each; typing "ек"
   leaves 40, "кн 21" leaves КН-21 and КН-21з; a search without match shows the system "No results". A server with more than 100
   matches shows only 100 and the footer "Only the first 100 groups are shown …" (not reachable with the fixture: check with a real
   university in part 2). A tap shows a spinner; Cancel stops it and the list stays usable.
7. Subgroups (`rozklad.subgroups`): three switches, all on: "Збірна група КН-21, КН-22", "підгр. 1", "підгр. 2"; the route has
   "підгр. 2" off. Long texts wrap. Continue at the bottom. A group without subgroups skips this page.
8. Preview (`rozklad.preview`): group name as heading, "From dekanat.example", "Hidden: підгр. 2", "N lessons from today",
   "1 lesson cancelled by the university …"; "Attention" with "… have no time …" and "… shown at the time of the same pair …";
   "Coming Days" with Today, Tomorrow, dates and their counts (no past day); the subjects; "not affiliated". Add as New at the
   bottom; Replace "<timetable>" when another timetable is active, with the backup question (the backup file appears in Settings ›
   Backups as "psrozklad").
9. No lessons at all (seed run, server mode `.empty` via a test build): the preview says the timetable has no lessons; Add still works.
10. Problem (`rozklad.problem`): "No Public Timetable", the reason, "Import a Photo or Calendar File" opens the photo import after
    the sheet closes.
11. Add: the sheet closes, the Timetable tab shows the group's lessons on their dates (only in the six weeks read), cancelled
    philosophy marked cancelled, no lesson of "підгр. 2".

### Connection page
12. `rozklad.connected`: Server, Group, Hidden, Last Update; Refresh Now with a spinner; pull to refresh; Choose Group opens the sheet
    at the group list (the same group keeps its hidden subgroups; another group makes a new timetable and the old one stays as an
    ordinary timetable); Remove › Keep Lessons / Delete Lessons from PS-Rozklad / Cancel. "not affiliated" in the footer.
13. `rozklad.group-changed`: section "Is This Still Your Group?" with "Use the New Name “КН-21 (ПІ)”" and "Choose Another Group";
    the footer names old and new name; the problem row says the group has another name. "Use the New Name" → the question goes, the
    group row shows the new name, the same timetable stays (no second one), notes on lessons stay.
14. Holidays: a connection whose answers have no lesson from today on shows "No lessons in this period …" under Last Update, no
    warning sign; it refreshes again after 6 hours (check with a real university in a holiday week).
15. A much smaller answer (a real term with the server emptied): the shared alert "Apply the new timetable from the university?"
    with Not Now / Apply Anyway; nothing changes before Apply Anyway.

### Every screen: states
16. Dynamic Type at the largest accessibility size: no clipped text on any page; the group rows wrap; the bottom buttons stay
    reachable; the preview's counts wrap under their labels.
17. Dark mode: text readable on every page (house colours: `Color.pencil` footnotes, `Color.correction` warning icon).
18. VoiceOver: the preview's group name is read as a heading; subgroup switches read their text and on/off; the problem page's
    title is a heading; the rename buttons read the new name; the spinner is announced.
19. Languages: German (longest strings) on the subgroups footer and the rename footer; Japanese and Chinese on the preview; Ukrainian
    on every page (the point of the feature); Serbian Latin shows Latin.
20. Reduce Motion: pushes and sheets use the system's own reduced transitions; nothing of our own animates.

### Background and limits
21. Background refresh: leave the app for a day; the connection page's Last Update moves without opening it (iOS decides when).
22. Nothing in the device log names the university, the group or a teacher (Console app, filter "Tabula").
23. Online lesson (a group with an online lesson, or the DEBUG fixture university, whose Філософія carries the invented meet.example link): the lesson detail shows one "Online Lesson" row with the host only (no passcode visible); a tap opens the link in Safari or the meeting app, never by itself; VoiceOver reads "Online Lesson", the host, link; largest Dynamic Type keeps the row readable (a long host is cut at its start, the end of the domain stays). A lesson without a link shows no row.

## Part 2: волонтер (українською)
Вам потрібен iPhone із тестовою збіркою Tabula та університет, що публікує розклад у ПС-Розклад (адреса сторінки розкладу містить
`timetable.cgi`). **Нічого особистого не надсилайте:** ні назви університету, ні групи, ні імен викладачів, ні знімків екрана.
Відповідайте лише «так/ні», числом або буквою.

- [ ] B1 Параметри › Підключення до закладу › ПС-Розклад › «Підключитися до ПС-Розклад». Вставте адресу сторінки розкладу свого
      університету. Чи з'явився список груп? так/ні. Якщо ні: яке повідомлення (перші три слова)?
- [ ] B2 Скільки груп знайдено, коли поле пошуку порожнє: менше 100 / рівно 100 і підказка внизу / інше?
- [ ] B3 Знайдіть свою групу пошуком. Скільки літер довелося ввести? число.
- [ ] B4 Чи з'явилася сторінка «Підгрупи та потоки»? так/ні. Чи зрозумілі ці назви (ваші підгрупи, збірні групи, вибіркові)? так/ні.
- [ ] B5 Попередній перегляд: чи збігається кількість занять на завтра з розкладом на сайті? так/ні. Чи є примітка «не мають часу»
      або «показано в час тієї самої пари»? так/ні.
- [ ] B6 Натисніть «Додати як новий». Чи збігаються заняття цього тижня з сайтом (час, аудиторія, викладач)? так/ні.
- [ ] B7 Чи позначено скасовані заняття як скасовані? так/ні/не було.
- [ ] B8 Через день відкрийте Параметри › Підключення до закладу › ПС-Розклад. Чи змінився час «Оновлено»? так/ні.
- [ ] B9 Чи щось у текстах українською звучить неприродно або неввічливо? Напишіть лише номер пункту та слово, яке варто змінити.
- [ ] B10 Увімкніть найбільший розмір тексту (Параметри iPhone › Екран і яскравість › Розмір тексту). Чи все видно? так/ні.
