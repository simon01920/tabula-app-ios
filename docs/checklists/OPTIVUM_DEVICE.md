# Optivum on the iPhone (manual; nothing below has run on a device yet)

Spec: `docs/specs/SCHOOL_SYNC_OPTIVUM.md` §4a. Part 1 is for the developer with the network-free debug routes; part 2 is for a
pupil volunteer at a Polish school that publishes its plan with Optivum (in Polish, nothing personal reported). The browser-only
test of the pages themselves is `OPTIVUM_VOLUNTEER_TEST.md`.

Debug routes (`-TabulaSeed secondary -TabulaScreen <route>`, the invented "Liceum Przykładowe" at `plan.example` of
`OptivumFixtureWire`; they never write live data): `optivum.address`, `optivum.class`, `optivum.groups`, `optivum.preview`,
`optivum.not-optivum`, `optivum.connected`, `optivum.groups-changed`. In a seed run the real sheet also reads only the invented plan.

## Part 1: developer (debug routes and a seed run)
### Entries
1. Settings › School Connection: an "Optivum" section below PS-Rozklad with "Connect to an Optivum Plan" and its footer; connected,
   the host and the class, opening the connection page.
2. Import Timetable › School System: EduPage, Bakaláři, PS-Rozklad and Optivum. Connected, Optivum shows "Already Connected to an
   Optivum Plan" › Open Settings. In onboarding the section is absent.
3. Find Your School › country Poland (Polska): "Connect Directly" with one row "Optivum" and "Public timetables of Polish schools,
   no sign-in" above the university guides; searching "plan lekcji", "vulcan" or "szkoła" finds it; other countries have no such
   row. With the phone in Polish and region Poland, Poland is preselected.

### Connect sheet, every page
4. Address (`optivum.address`): URL keyboard, no autocorrect or capitals, focus on open; Continue off while empty; the placeholder
   `school.example/plan` and the footer are not links. "How It Works" opens three lines (what is read, privacy, "not connected with
   VULCAN").
5. Typed values: `http://plan.example/plan/` → its own page "Not a Secure Address" with "Import a Photo or Calendar File";
   `192.168.1.10/plan` → alert, the page stays; `https://plan.example/plan/plany/o6.html` (a class page) and
   `plan.example/plan/index.html` both work (cut to the plan's folder). `https://demo-school.edupage.org/` → page "This School Uses
   EduPage" with "Connect EduPage" (the EduPage sheet opens after this one closes) and the import button; no request was sent.
   Flight mode → alert "did not answer", nothing else changes.
6. Not Optivum (`optivum.not-optivum`): "Not an Optivum Plan", the reason, "Import a Photo or Calendar File" opens the photo import
   after the sheet closes; "not connected with VULCAN" in the footer.
7. Class (`optivum.class`): 7 invented classes; typing "4ta" leaves "4A 4TA"; a search without match shows the system "No
   results". A tap shows a spinner; Cancel stops it and the list stays usable.
8. Groups (`optivum.groups`, class 2A): four sections, each headed by its subject: j.angielski (1/2, 2/2, None), religia (r, None),
   wf (1/2, 2/2, None), wf dz. (#w07, None). Nothing is ticked at first; the footer says to answer every subject; Continue stays off
   until all four have an answer; None counts as an answer.
9. Preview (`optivum.preview`): "2A" as heading, "From plan.example", "Groups: 1/2, 2/2, r", the plan's dates ("The plan says it is
   valid from 11 Jan 2027." and "The school made this plan on 8 Jan 2027."), "Attention": "2 lessons share a period …" (religion
   beside ethics on Tuesday), "Every Week" with Monday to Friday and their counts, the subjects, "not connected with VULCAN". "Add
   as New Timetable" at the bottom; Replace "<timetable>" when another timetable is active, with the backup question (the backup appears in
   Settings › Backups as "optivum").
10. Add: the sheet closes, the Timetable tab shows 2A's week every week from today (English group 1, PE group 2, religion and ethics
    both on Tuesday period 5, no "wf dz."); periods 8:00–14:25.

### Connection page
11. `optivum.connected`: School (host), Class, one row per chosen group (subject: group; "None" answers absent), the two plan dates,
    Last Updated; Refresh Now with a spinner; pull to refresh; Choose Groups opens the sheet at the class list and goes on to 2A's
    groups with the answers kept; Change Class opens the class list (another class makes a new timetable, the old one stays as an
    ordinary timetable); Remove › Keep Lessons / Delete Lessons from the Plan / Cancel. Footer: checks and "not connected with VULCAN".
12. `optivum.groups-changed`: the problem row "A group you chose is no longer in the school's plan …" with the warning sign, and a section "Choose Your Groups
    Again" with Choose Groups and Choose Another Class; footer "Nothing was changed; automatic updates wait for your choice". Refresh
    Now meanwhile keeps the question. Choose Groups › answer › Add: the question goes, the same timetable stays, notes stay.
13. New plan version: after a refresh that reads another "wygenerowano" date, "The school published a new version of the plan." shows
    until the next refresh (check with a real school in part 2, or a test build). A plan whose "valid from" is after today adds
    "This plan starts on <date>. Tabula shows it from now." on the preview and the connection page (the lessons are the new plan's
    from today); gone once that date is reached.
13a. A question survives: with `optivum.groups-changed` (or a class-not-found question) switch on flight mode, Refresh Now (the
    failure is told, the question stays), then kill the app from the app switcher and open it again: the question is still there,
    automatic refresh still paused, the lessons unchanged.
13b. Killed between the two saves: connect (or Refresh Now after a school change) and kill the app the moment the sheet closes, so
    the timetable may be saved while the connection file is not; open the app and Refresh Now (connect again if the connection is
    gone): no lesson twice, no second timetable, the notes on lessons still there.
14. A much smaller answer: the shared alert "Apply the new timetable from the school's plan?" with Not Now / Apply Anyway; nothing
    changes before Apply Anyway.

### Every screen: states
15. Empty: Settings › School Connection › Optivum without a connection shows the empty page with "Connect to an Optivum Plan".
16. Long text: a class name like "4A 4TA" and long subject names ("wiedza o społeczeństwie") wrap, nothing cut.
17. Dynamic Type at the largest accessibility size: no clipped text on any page; the group pickers wrap; the bottom buttons stay
    reachable; the preview's counts wrap under their labels.
18. Dark mode: text readable on every page (house colours: `Color.pencil` footnotes, `Color.correction` warning icon).
19. VoiceOver: the preview's class name and the problem page's title are headings; each group picker reads its subject and the
    selected mark; the plan-date lines read as sentences; the spinner is announced.
20. Languages: German (longest) on the groups footer and the question footer; Japanese and Chinese on the preview; Polish on every
    page (the point of the feature); Serbian Latin shows Latin; Czech and Slovak follow the glossary ("Prepojiť", "Vymazať").
21. Reduce Motion: pushes and sheets use the system's own reduced transitions; nothing of our own animates.

### Background and limits
22. Background refresh: leave the app for a day; Last Updated moves without opening it (iOS decides when).
23. Nothing in the device log names the school, the class or a teacher (Console app, filter "Tabula").

## Part 2: wolontariusz (po polsku)
Potrzebujesz iPhone'a z testową wersją Tabula i szkoły, która publikuje plan lekcji z programu Optivum (na dole strony planu jest
napis „wygenerowano … za pomocą programu Plan lekcji Optivum”). **Nie wysyłaj niczego osobistego:** ani nazwy szkoły, ani klasy,
ani nazwisk nauczycieli, ani zrzutów ekranu. Odpowiadaj tylko „tak/nie”, liczbą albo literą.

- [ ] P1 Ustawienia › Połączenie ze szkołą › Optivum › „Połącz z planem Optivum”. Wklej adres strony z planem swojej szkoły. Czy
      pojawiła się lista klas? tak/nie. Jeśli nie: jaki komunikat (pierwsze trzy słowa)?
- [ ] P2 Czy Twoja klasa jest na liście pod tą samą nazwą co na stronie? tak/nie.
- [ ] P3 Ile pytań o grupy się pojawiło? liczba. Czy nazwy grup (np. 1/2, r, #…) były zrozumiałe? tak/nie.
- [ ] P4 Czy przy dwóch przedmiotach z tym samym oznaczeniem (np. j.angielski 1/2 i informatyka 1/2) jesteś w tej samej grupie? tak/nie/nie wiem.
- [ ] P5 Podgląd: czy liczba lekcji w poniedziałek zgadza się z planem na stronie? tak/nie. Czy jest uwaga „… w tej samej godzinie
      lekcyjnej …”? tak/nie. Jeśli tak: czy Twoja szkoła ma tygodnie A/B (naprzemienne)? tak/nie.
- [ ] P6 Czy data „obowiązuje od” w podglądzie zgadza się z datą na stronie? tak/nie/brak daty.
- [ ] P6a Czy Twoja szkoła publikuje plan na następny okres wcześniej, zanim zacznie obowiązywać? tak/nie/nie wiem. Czy data
      „obowiązuje od” na stronie zwykle jest prawdziwa (zgadza się z dniem, od którego plan naprawdę obowiązuje)? tak/nie/nie wiem.
- [ ] P7 Stuknij „Dodaj jako nowy plan”. Czy lekcje tego tygodnia zgadzają się ze stroną (godzina, sala, nauczyciel)? tak/nie.
- [ ] P8 Po jednym dniu otwórz Ustawienia › Połączenie ze szkołą › Optivum. Czy zmieniła się godzina „Zaktualizowano”? tak/nie.
- [ ] P9 Gdy szkoła opublikuje nowy plan: czy pojawił się napis o nowej wersji planu albo pytanie o grupy lub klasę? tak/nie/jeszcze nie było.
- [ ] P10 Czy coś w polskich tekstach brzmi nienaturalnie albo niegrzecznie? Napisz tylko numer punktu i słowo do zmiany.
- [ ] P11 Włącz największy rozmiar tekstu (Ustawienia iPhone'a › Ekran i jasność › Wielkość tekstu). Czy wszystko jest widoczne? tak/nie.
